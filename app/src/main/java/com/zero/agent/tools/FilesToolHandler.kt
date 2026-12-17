package com.zero.agent.tools

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class FilesToolHandler(private val context: Context) {

    private fun defaultBaseDir(): File {
        val ext = Environment.getExternalStorageDirectory()
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        return if (hasAllFiles && ext != null && ext.exists()) ext
        else (context.getExternalFilesDir(null) ?: context.filesDir)
    }

    private fun resolveFile(rawPath: String): File {
        var trimmed = rawPath.trim()
        if (trimmed.startsWith("~/")) {
            trimmed = "/sdcard/" + trimmed.removePrefix("~/")
        } else if (trimmed == "~") {
            trimmed = "/sdcard"
        }
        if (trimmed.isEmpty() || trimmed == ".") {
            return defaultBaseDir()
        }
        val f = File(trimmed)
        if (f.isAbsolute) return f
        return File(defaultBaseDir(), trimmed)
    }

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "list_files" -> {
                    val dir = resolveFile(args.optString("path", "."))
                    if (!dir.exists() || !dir.isDirectory) {
                        return@runCatching err("Directory not found: ${dir.absolutePath}")
                    }
                    val entries = dir.listFiles()?.sortedBy { it.name.lowercase() }?.take(150) ?: emptyList()
                    val arr = JSONArray()
                    entries.forEach { e ->
                        arr.put(JSONObject().apply {
                            put("name", e.name)
                            put("is_dir", e.isDirectory)
                            put("size_bytes", if (e.isFile) e.length() else 0L)
                            put("path", e.absolutePath)
                        })
                    }
                    ok().put("path", dir.absolutePath).put("count", arr.length()).put("files", arr)
                }

                "search_files" -> {
                    val query = args.optString("query").lowercase()
                    val rawPath = args.optString("path", "").trim()
                    val searchRoot = if (rawPath.isNotEmpty()) resolveFile(rawPath) else defaultBaseDir()
                    if (!searchRoot.exists()) return@runCatching err("Search path not found: ${searchRoot.absolutePath}")
                    val matches = JSONArray()
                    searchRoot.walkTopDown().maxDepth(5)
                        .filter { it.name.lowercase().contains(query) }
                        .take(80)
                        .forEach { matches.put(it.absolutePath) }
                    ok().put("root", searchRoot.absolutePath).put("matches", matches)
                }

                "file_info" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists()) return@runCatching err("File not found: ${f.absolutePath}")
                    ok().put("name", f.name)
                        .put("path", f.absolutePath)
                        .put("is_dir", f.isDirectory)
                        .put("readable", f.canRead())
                        .put("writable", f.canWrite())
                        .put("size_bytes", f.length())
                        .put("modified", Date(f.lastModified()).toString())
                }

                "read_file" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists() || !f.isFile) return@runCatching err("File not found: ${f.absolutePath}")
                    val maxBytes = args.optInt("max_bytes", 1_000_000).coerceIn(1024, 2_000_000)
                    val offset = args.optLong("offset", 0L).coerceAtLeast(0L)
                    if (offset == 0L && f.length() <= maxBytes) {
                        ok().put("path", f.absolutePath)
                            .put("size_bytes", f.length())
                            .put("content", f.readText(Charsets.UTF_8))
                    } else {
                        val content = FileInputStream(f).use { fis ->
                            if (offset > 0) fis.skip(offset)
                            val buf = ByteArray(maxBytes)
                            val read = fis.read(buf)
                            if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                        }
                        ok().put("path", f.absolutePath)
                            .put("size_bytes", f.length())
                            .put("offset", offset)
                            .put("truncated", offset + content.toByteArray().size < f.length())
                            .put("content", content)
                    }
                }

                "write_file" -> {
                    val f = resolveFile(args.optString("path"))
                    f.parentFile?.mkdirs()
                    f.writeText(args.optString("content"), Charsets.UTF_8)
                    ok().put("path", f.absolutePath).put("bytes", f.length())
                }

                "append_file" -> {
                    val f = resolveFile(args.optString("path"))
                    f.parentFile?.mkdirs()
                    f.appendText(args.optString("content"), Charsets.UTF_8)
                    ok().put("path", f.absolutePath).put("bytes", f.length())
                }

                "replace_in_file" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists() || !f.isFile) return@runCatching err("File not found: ${f.absolutePath}")
                    val oldText = args.optString("old_text")
                    val newText = args.optString("new_text")
                    val replaceAll = args.optBoolean("replace_all", false)
                    if (oldText.isEmpty()) return@runCatching err("old_text is required.")
                    val current = f.readText(Charsets.UTF_8)
                    if (!current.contains(oldText)) {
                        return@runCatching err("old_text not found in ${f.name}.")
                    }
                    val updated = if (replaceAll) current.replace(oldText, newText)
                    else current.replaceFirst(oldText, newText)
                    f.writeText(updated, Charsets.UTF_8)
                    ok().put("path", f.absolutePath).put("bytes", f.length()).put("replaced", true)
                }

                "create_folder" -> {
                    val dir = resolveFile(args.optString("path"))
                    val created = dir.mkdirs() || dir.exists()
                    ok().put("created", created).put("path", dir.absolutePath)
                }

                "copy_file" -> {
                    val src = resolveFile(args.optString("src"))
                    val dst = resolveFile(args.optString("dst"))
                    if (!src.exists()) return@runCatching err("Source not found: ${src.absolutePath}")
                    if (src.isDirectory) {
                        src.copyRecursively(dst, overwrite = true)
                    } else {
                        dst.parentFile?.mkdirs()
                        src.copyTo(dst, overwrite = true)
                    }
                    ok().put("copied_to", dst.absolutePath)
                }

                "move_file" -> {
                    val src = resolveFile(args.optString("src"))
                    val dst = resolveFile(args.optString("dst"))
                    if (!src.exists()) return@runCatching err("Source not found: ${src.absolutePath}")
                    dst.parentFile?.mkdirs()
                    val moved = src.renameTo(dst) || run {
                        if (src.isDirectory) {
                            src.copyRecursively(dst, overwrite = true) && src.deleteRecursively()
                        } else {
                            src.copyTo(dst, overwrite = true)
                            src.delete()
                        }
                    }
                    ok().put("moved", moved).put("path", dst.absolutePath)
                }

                "rename_file" -> {
                    val src = resolveFile(args.optString("path"))
                    val newName = args.optString("new_name")
                    if (!src.exists()) return@runCatching err("File not found: ${src.absolutePath}")
                    val dst = File(src.parentFile, newName)
                    val renamed = src.renameTo(dst)
                    ok().put("renamed", renamed).put("path", dst.absolutePath)
                }

                "delete_file" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists()) return@runCatching err("File not found: ${f.absolutePath}")
                    val deleted = if (f.isDirectory) f.deleteRecursively() else f.delete()
                    ok().put("deleted", deleted).put("path", f.absolutePath)
                }

                "zip_files" -> {
                    val arr = args.optJSONArray("paths") ?: return@runCatching err("paths array required")
                    val outZip = resolveFile(args.optString("out_zip"))
                    outZip.parentFile?.mkdirs()
                    var entryCount = 0
                    ZipOutputStream(FileOutputStream(outZip)).use { zos ->
                        for (i in 0 until arr.length()) {
                            val f = resolveFile(arr.getString(i))
                            if (!f.exists()) continue
                            if (f.isFile) {
                                zos.putNextEntry(ZipEntry(f.name))
                                FileInputStream(f).use { it.copyTo(zos) }
                                zos.closeEntry()
                                entryCount++
                            } else if (f.isDirectory) {
                                f.walkTopDown().filter { it.isFile }.forEach { child ->
                                    val rel = f.name + "/" + child.relativeTo(f).path
                                    zos.putNextEntry(ZipEntry(rel))
                                    FileInputStream(child).use { it.copyTo(zos) }
                                    zos.closeEntry()
                                    entryCount++
                                }
                            }
                        }
                    }
                    ok().put("zip_path", outZip.absolutePath)
                        .put("entries", entryCount)
                        .put("size_bytes", outZip.length())
                }

                "unzip" -> {
                    val zipFile = resolveFile(args.optString("zip_path"))
                    val outDir = resolveFile(args.optString("out_dir")).apply { mkdirs() }
                    if (!zipFile.exists()) return@runCatching err("Zip not found: ${zipFile.absolutePath}")
                    var count = 0
                    ZipInputStream(FileInputStream(zipFile)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val target = File(outDir, entry.name)
                            if (target.canonicalPath.startsWith(outDir.canonicalPath)) {
                                if (entry.isDirectory) {
                                    target.mkdirs()
                                } else {
                                    target.parentFile?.mkdirs()
                                    FileOutputStream(target).use { zis.copyTo(it) }
                                    count++
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                    ok().put("extracted_files", count).put("out_dir", outDir.absolutePath)
                }

                "read_pdf" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists()) return@runCatching err("PDF not found: ${f.absolutePath}")
                    val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    val pages = PdfRenderer(pfd).use { it.pageCount }
                    pfd.close()
                    ok().put("path", f.absolutePath)
                        .put("page_count", pages)
                        .put("note", "Android native PdfRenderer inspects page count only; full text extraction requires a PDF parser library.")
                }

                "create_pdf" -> {
                    val out = resolveFile(args.optString("path"))
                    val text = args.optString("text")
                    out.parentFile?.mkdirs()
                    val doc = PdfDocument()
                    val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
                    val page = doc.startPage(pageInfo)
                    val paint = Paint().apply { textSize = 14f }
                    var y = 60f
                    text.lines().forEach { line ->
                        if (y < 800f) {
                            page.canvas.drawText(line.take(90), 40f, y, paint)
                            y += 22f
                        }
                    }
                    doc.finishPage(page)
                    FileOutputStream(out).use { doc.writeTo(it) }
                    doc.close()
                    ok().put("pdf_path", out.absolutePath).put("size_bytes", out.length())
                }

                "send_file_to_chat" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists() || !f.isFile) return@runCatching err("File not found: ${f.absolutePath}")
                    val ext = f.extension.lowercase()
                    val mime = when (ext) {
                        "mp4", "mkv", "webm", "mov" -> "video/$ext"
                        "mp3" -> "audio/mpeg"
                        "wav" -> "audio/wav"
                        "ogg" -> "audio/ogg"
                        "m4a" -> "audio/mp4"
                        "png" -> "image/png"
                        "jpg", "jpeg" -> "image/jpeg"
                        "webp" -> "image/webp"
                        "gif" -> "image/gif"
                        "pdf" -> "application/pdf"
                        "zip" -> "application/zip"
                        "apk" -> "application/vnd.android.package-archive"
                        "txt", "md", "py", "json", "csv", "log", "sh" -> "text/plain"
                        "html" -> "text/html"
                        else -> "*/*"
                    }
                    ok().put("attach_file_path", f.absolutePath)
                        .put("attach_file_name", f.name)
                        .put("attach_mime_type", mime)
                        .put("attach_size_bytes", f.length())
                        .put("message", "Attached ${f.name} directly in Zero chat.")
                }

                "share_file" -> {
                    val f = resolveFile(args.optString("path"))
                    if (!f.exists()) return@runCatching err("File not found: ${f.absolutePath}")
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(intent, "Share file").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                    ok().put("shared", f.name)
                }

                "find_duplicates" -> {
                    val dir = resolveFile(args.optString("path", "."))
                    if (!dir.exists() || !dir.isDirectory) return@runCatching err("Directory not found.")
                    val byHash = mutableMapOf<String, MutableList<String>>()
                    dir.listFiles()?.filter { it.isFile && it.length() < 20_000_000 }?.forEach { f ->
                        val h = sha256(f)
                        byHash.getOrPut(h) { mutableListOf() }.add(f.absolutePath)
                    }
                    val dups = JSONArray()
                    byHash.values.filter { it.size > 1 }.forEach { dups.put(JSONArray(it)) }
                    ok().put("duplicate_groups", dups)
                }

                "storage_usage" -> {
                    val stat = StatFs(Environment.getDataDirectory().path)
                    val totalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
                    val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
                    val allFilesOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Environment.isExternalStorageManager()
                    } else true
                    ok().put("total_gb", String.format("%.2f", totalGb))
                        .put("free_gb", String.format("%.2f", freeGb))
                        .put("all_files_access", allFilesOk)
                }

                else -> err("Unknown file tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "File operation failed.") }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var r: Int
            while (input.read(buf).also { r = it } != -1) md.update(buf, 0, r)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
