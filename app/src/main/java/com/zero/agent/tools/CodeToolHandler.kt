package com.zero.agent.tools

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CodeToolHandler(context: Context) {

    private val workspaceRoot: File = File(context.filesDir, "zero_workspace").apply { mkdirs() }

    private fun resolveSafe(relPath: String): File? {
        val candidate = File(workspaceRoot, relPath.trim())
        return if (candidate.canonicalPath.startsWith(workspaceRoot.canonicalPath)) candidate else null
    }

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "list_project" -> {
                    val dir = resolveSafe(args.optString("path", ".")) ?: return@runCatching err("Invalid path.")
                    if (!dir.exists() || !dir.isDirectory) return@runCatching err("Directory not found in workspace.")
                    val arr = JSONArray()
                    dir.listFiles()?.sortedBy { it.name }?.take(100)?.forEach {
                        arr.put(JSONObject().put("name", it.name).put("is_dir", it.isDirectory))
                    }
                    ok().put("files", arr).put("root", workspaceRoot.absolutePath)
                }

                "read_code" -> {
                    val f = resolveSafe(args.optString("path")) ?: return@runCatching err("Invalid path.")
                    if (!f.exists() || !f.isFile) return@runCatching err("File not found.")
                    if (f.length() > 200_000) return@runCatching err("File exceeds 200 KB limit.")
                    ok().put("content", f.readText(Charsets.UTF_8))
                }

                "search_code" -> {
                    val q = args.optString("query")
                    val matches = JSONArray()
                    workspaceRoot.walkTopDown().filter { it.isFile && it.length() < 200_000 }.forEach { f ->
                        val lines = f.readLines()
                        lines.forEachIndexed { idx, line ->
                            if (line.contains(q, ignoreCase = true) && matches.length() < 40) {
                                matches.put("${f.relativeTo(workspaceRoot).path}:${idx + 1}: ${line.trim()}")
                            }
                        }
                    }
                    ok().put("matches", matches)
                }

                "edit_code" -> {
                    val f = resolveSafe(args.optString("path")) ?: return@runCatching err("Invalid path.")
                    if (!f.exists()) return@runCatching err("File not found.")
                    val find = args.optString("find")
                    val replace = args.optString("replace")
                    val original = f.readText(Charsets.UTF_8)
                    if (!original.contains(find)) return@runCatching err("Target text not found in file.")
                    f.writeText(original.replaceFirst(find, replace), Charsets.UTF_8)
                    ok().put("edited", f.name)
                }

                "write_code" -> {
                    val f = resolveSafe(args.optString("path")) ?: return@runCatching err("Invalid path.")
                    f.parentFile?.mkdirs()
                    f.writeText(args.optString("content"), Charsets.UTF_8)
                    ok().put("saved", f.relativeTo(workspaceRoot).path)
                }

                else -> JSONObject().apply {
                    put("ok", false)
                    put("server_required", true)
                    put("error", "Tool '$toolName' requires a remote execution/build server.")
                }
            }
        }.getOrElse { err(it.message ?: "Code tool failed.") }
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
