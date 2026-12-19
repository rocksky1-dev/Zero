package com.zero.agent.terminal

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

enum class InstallStep(val index: Int) {
    IDLE(0),
    DOWNLOAD(1),
    UNPACK(2),
    CONFIGURE(3),
    VERIFY(4),
    DONE(5)
}

data class LocalEnvInstallState(
    val isInstalling: Boolean = false,
    val isInstalled: Boolean = false,
    val isFullRootfs: Boolean = false,
    val activeStep: InstallStep = InstallStep.IDLE,
    val downloadProgress: Float = 0f,
    val unpackProgress: Float = 0f,
    val configProgress: Float = 0f,
    val overallProgress: Float = 0f,
    val speedText: String = "",
    val sizeText: String = "",
    val unpackText: String = "",
    val configText: String = "",
    val statusText: String = "",
    val logs: List<String> = emptyList(),
    val errorText: String? = null
)

/**
 * AntiGem-style 4-step standalone Linux RootFS installer (Download -> Unpack -> Configure -> Verify).
 * Works natively with targetSdk = 28 so Android 10-15 allows execve() on bash/git/python/gradle.
 */
object ZeroLocalEnv {

    private val isX86_64: Boolean
        get() = Build.SUPPORTED_ABIS.firstOrNull() == "x86_64"

    private val rootfsAsset: String
        get() = if (isX86_64) "bootrapz_x86_64_2026-11-20.zip" else "bootrapz_2026-11-19.zip"

    private val PRIMARY_ROOTFS_URL: String
        get() = "https://github.com/antigem/antigem/releases/download/rootfs-v2/$rootfsAsset"

    private const val MIRROR_ROOTFS_URL: String =
        "https://huggingface.co/datasets/santoshkurmi/rootfs-v2/resolve/main/bootrapz_2026-11-19.zip"

    private val _state = MutableStateFlow(LocalEnvInstallState())
    val state = _state.asStateFlow()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    fun getPrefixDir(context: Context): File = File(context.filesDir, "usr")
    fun getHomeDir(context: Context): File = File(context.filesDir, "home").apply { mkdirs() }
    fun getTmpDir(context: Context): File = File(getPrefixDir(context), "tmp").apply { mkdirs() }

    fun getShellBinary(context: Context): File {
        val prefix = getPrefixDir(context)
        val bash = File(prefix, "bin/bash")
        if (bash.exists()) return bash
        return File(prefix, "bin/sh")
    }


    /**
     * Converts zip-extracted symlink stub files (e.g. 18-byte "libreadline.so.8" containing
     * "libreadline.so.8.2") into real POSIX symlinks so Android linker64 can load shared libs.
     */
    fun repairBrokenSymlinks(context: Context): Int {
        val prefix = getPrefixDir(context)
        if (!prefix.exists()) return 0
        var fixed = 0
        val dirs = listOf(
            File(prefix, "lib"),
            File(prefix, "bin"),
            File(prefix, "libexec"),
            File(prefix, "sbin")
        )
        for (dir in dirs) {
            if (!dir.exists()) continue
            dir.walkTopDown().maxDepth(3).forEach { f ->
                if (!f.isFile) return@forEach
                val len = f.length()
                if (len !in 1..256L) return@forEach
                val isSymlink = runCatching {
                    OsConstants.S_ISLNK(Os.lstat(f.absolutePath).st_mode)
                }.getOrDefault(false)
                if (isSymlink) return@forEach
                val raw = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
                // Must be plain ASCII/UTF-8 single-line text without NUL bytes
                if (raw.any { it == 0.toByte() || (it < 32 && it != 10.toByte() && it != 13.toByte()) }) return@forEach
                val target = String(raw, Charsets.UTF_8).trim()
                if (target.isEmpty() || target.contains('\n') || target.contains('\r') || target.contains(' ')) return@forEach
                val relCandidate = File(f.parentFile, target)
                val absCandidate = File(target)
                val targetExists = if (target.startsWith("/")) absCandidate.exists() else relCandidate.exists()
                if (targetExists && target != f.name) {
                    runCatching {
                        val tmpName = f.absolutePath
                        f.delete()
                        Os.symlink(target, tmpName)
                        fixed++
                    }
                }
            }
        }
        if (fixed > 0) {
            appendLog("[repair] Restored $fixed broken POSIX symlinks")
        }
        return fixed
    }

    fun isInstalled(context: Context): Boolean {
        val shell = getShellBinary(context)
        return shell.exists() && shell.canExecute()
    }

    fun isFullRootfsInstalled(context: Context): Boolean {
        val prefix = getPrefixDir(context)
        if (!isInstalled(context)) return false
        val hasTools = File(prefix, "bin/python3").exists() ||
            File(prefix, "bin/git").exists() ||
            File(prefix, "bin/node").exists() ||
            File(prefix, "bin/java").exists() ||
            File(prefix, "opt").exists()
        val libCount = File(prefix, "lib").list()?.size ?: 0
        return hasTools || libCount > 80
    }

    fun refreshState(context: Context) {
        val ok = isInstalled(context)
        val full = isFullRootfsInstalled(context)
        _state.value = _state.value.copy(
            isInstalled = ok,
            isFullRootfs = full,
            activeStep = if (ok && full && !_state.value.isInstalling) InstallStep.DONE else _state.value.activeStep,
            statusText = when {
                ok && full -> "Zero-Terminal ready"
                ok -> "Upgrade available for full Linux tools"
                else -> "Not downloaded yet"
            }
        )
    }

    private fun appendLog(line: String) {
        val current = _state.value.logs
        val updated = if (current.size >= 140) current.drop(1) + line else current + line
        _state.value = _state.value.copy(logs = updated)
    }

    fun buildEnv(context: Context): Map<String, String> {
        val prefix = getPrefixDir(context).absolutePath
        val home = getHomeDir(context).absolutePath
        val tmp = getTmpDir(context).absolutePath
        val javaHome = File(prefix, "lib/jvm/java-17-openjdk").takeIf { it.exists() }?.absolutePath
        return buildMap {
            put("PREFIX", prefix)
            put("HOME", home)
            put("TMPDIR", tmp)
            put("PATH", if (javaHome != null) "$javaHome/bin:$prefix/bin:$prefix/bin/applets:/system/bin:/system/xbin" else "$prefix/bin:$prefix/bin/applets:/system/bin:/system/xbin")
            put("LD_LIBRARY_PATH", "$prefix/lib")
            put("LANG", "en_US.UTF-8")
            put("TERM", "xterm-256color")
            if (javaHome != null) put("JAVA_HOME", javaHome)
        }
    }

    suspend fun installFullRootfs(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val candidates = buildList {
            add("Primary" to PRIMARY_ROOTFS_URL)
            if (!isX86_64) {
                add("Mirror" to MIRROR_ROOTFS_URL)
            }
        }

        _state.value = LocalEnvInstallState(
            isInstalling = true,
            isInstalled = isInstalled(context),
            isFullRootfs = isFullRootfsInstalled(context),
            activeStep = InstallStep.DOWNLOAD,
            downloadProgress = 0.01f,
            unpackProgress = 0f,
            overallProgress = 0.02f,
            speedText = "0.0 MB/s",
            sizeText = "0.0 MB",
            statusText = "Downloading…",
            logs = listOf("[init] Starting Zero-Terminal 4-step installer…"),
            errorText = null
        )

        val tempZip = File(context.cacheDir, "zero_terminal_rootfs.zip")
        try {
            // STEP 1: DOWNLOAD
            var lastErr: Exception? = null
            var downloadedOk = false
            for ((label, url) in candidates) {
                try {
                    appendLog("[download] Connecting to $label mirror…")
                    downloadFile(url, tempZip)
                    val totalMb = String.format("%.1f", tempZip.length() / (1024f * 1024f))
                    if (tempZip.length() < 10 * 1024 * 1024L) {
                        error("Downloaded archive is too small ($totalMb MB).")
                    }
                    appendLog("[download] Complete ($totalMb MB)")
                    downloadedOk = true
                    break
                } catch (e: Exception) {
                    lastErr = e
                    appendLog("[warn] $label failed: ${e.message ?: "network error"}")
                    runCatching { if (tempZip.exists()) tempZip.delete() }
                }
            }
            if (!downloadedOk) throw lastErr ?: IllegalStateException("Download failed.")

            // STEP 2: UNPACK FILES
            _state.value = _state.value.copy(
                activeStep = InstallStep.UNPACK,
                downloadProgress = 1f,
                overallProgress = 0.56f,
                speedText = "",
                statusText = "Unpacking files…"
            )
            val symlinks = unpackArchive(context, tempZip)

            // STEP 3: CONFIGURE SHELL (AntiGem-style symlinks, chmod 0755, .bashrc, resolv.conf)
            _state.value = _state.value.copy(
                activeStep = InstallStep.CONFIGURE,
                unpackProgress = 1f,
                overallProgress = 0.84f,
                statusText = "Configuring shell…"
            )
            configureShell(context, symlinks)

            // STEP 4: VERIFY (Real shell execution test)
            _state.value = _state.value.copy(
                activeStep = InstallStep.VERIFY,
                overallProgress = 0.94f,
                statusText = "Verifying shell…"
            )
            verifyShell(context)

            val full = isFullRootfsInstalled(context)
            appendLog("[done] Zero-Terminal verified & ready!")
            _state.value = _state.value.copy(
                isInstalling = false,
                isInstalled = true,
                isFullRootfs = full,
                activeStep = InstallStep.DONE,
                overallProgress = 1f,
                speedText = "",
                statusText = "Zero-Terminal ready",
                errorText = null
            )
            Result.success(Unit)
        } catch (e: Exception) {
            val msg = e.message ?: "Installation failed."
            appendLog("[error] $msg")
            _state.value = _state.value.copy(
                isInstalling = false,
                isInstalled = isInstalled(context),
                isFullRootfs = isFullRootfsInstalled(context),
                speedText = "",
                errorText = msg,
                statusText = "Failed"
            )
            Result.failure(e)
        } finally {
            runCatching { if (tempZip.exists()) tempZip.delete() }
        }
    }

    private suspend fun downloadFile(url: String, outFile: File) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Empty response.")
            val total = body.contentLength()
            val totalMbText = if (total > 0) String.format("%.1f MB", total / (1024f * 1024f)) else ""
            if (total > 0) appendLog("[download] Archive size: $totalMbText")

            var downloaded = 0L
            val startMs = System.currentTimeMillis()
            var lastUiMs = 0L

            BufferedInputStream(body.byteStream(), 64 * 1024).use { inp ->
                BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = inp.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastUiMs >= 160L) {
                            lastUiMs = now
                            val elapsedSec = ((now - startMs) / 1000f).coerceAtLeast(0.1f)
                            val speedMbps = (downloaded / (1024f * 1024f)) / elapsedSec
                            val curMbText = String.format("%.1f MB", downloaded / (1024f * 1024f))
                            val sizeLine = if (total > 0) "$curMbText / $totalMbText" else curMbText
                            val p = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                            _state.value = _state.value.copy(
                                downloadProgress = p,
                                overallProgress = p * 0.55f,
                                speedText = String.format("%.1f MB/s", speedMbps),
                                sizeText = sizeLine
                            )
                        }
                    }
                    out.flush()
                }
            }
        }
    }

    private suspend fun unpackArchive(context: Context, zipFile: File): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val prefix = getPrefixDir(context)
            if (prefix.exists()) runCatching { prefix.deleteRecursively() }
            prefix.mkdirs()
            runCatching { Os.chmod(prefix.absolutePath, 493) } // 0755
            getHomeDir(context).mkdirs()
            val canonicalPrefix = prefix.canonicalPath

            val symlinks = mutableListOf<Pair<String, String>>()
            var entryCount = 0

            ZipInputStream(BufferedInputStream(zipFile.inputStream(), 64 * 1024)).use { zis ->
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zis.nextEntry ?: break
                    var name = entry.name.removePrefix("./")
                    if (name.startsWith("usr/")) name = name.removePrefix("usr/")
                    if (name.isBlank()) {
                        zis.closeEntry()
                        continue
                    }

                    if (name == "SYMLINKS.txt" || name.endsWith("/SYMLINKS.txt")) {
                        val text = zis.bufferedReader(Charsets.UTF_8).readText()
                        text.lineSequence().forEach { line ->
                            val parts = line.split("←")
                            if (parts.size == 2) {
                                symlinks.add(
                                    parts[0].trim() to parts[1].trim().removePrefix("./").removePrefix("usr/")
                                )
                            }
                        }
                        appendLog("[unpack] Found ${symlinks.size} symlinks")
                        zis.closeEntry()
                        continue
                    }

                    val target = File(prefix, name)
                    if (!target.canonicalPath.startsWith(canonicalPrefix)) {
                        zis.closeEntry()
                        continue
                    }

                    if (entry.isDirectory) {
                        target.mkdirs()
                        runCatching { Os.chmod(target.absolutePath, 493) }
                    } else {
                        target.parentFile?.let { parent ->
                            if (!parent.exists()) {
                                parent.mkdirs()
                                runCatching { Os.chmod(parent.absolutePath, 493) }
                            }
                        }
                        BufferedOutputStream(FileOutputStream(target), 32 * 1024).use { bos ->
                            zis.copyTo(bos)
                        }
                        val isExec = name.startsWith("bin/") ||
                            name.startsWith("libexec/") ||
                            name.contains("/bin/") ||
                            name.endsWith(".so") ||
                            name.contains(".so.") ||
                            name.endsWith(".sh")
                        runCatching {
                            target.setReadable(true, false)
                            target.setWritable(true, true)
                            Os.chmod(target.absolutePath, if (isExec) 493 else 420) // 0755 or 0644
                        }
                    }
                    zis.closeEntry()
                    entryCount++

                    if (entryCount == 1 || entryCount % 60 == 0) {
                        val up = (entryCount / 22500f).coerceIn(0f, 0.99f)
                        _state.value = _state.value.copy(
                            unpackProgress = up,
                            overallProgress = 0.56f + up * 0.26f,
                            unpackText = "usr/$name"
                        )
                        if (entryCount == 1 || entryCount % 500 == 0) {
                            appendLog("[unzip] usr/$name ($entryCount)")
                        }
                    }
                }
            }
            appendLog("[unpack] Extracted $entryCount files")
            symlinks
        }

    private suspend fun configureShell(context: Context, symlinks: List<Pair<String, String>>) =
        withContext(Dispatchers.IO) {
            val prefix = getPrefixDir(context)
            val home = getHomeDir(context)
            val etcDir = File(prefix, "etc").apply { mkdirs() }
            val tmpDir = getTmpDir(context)
            val canonicalPrefix = prefix.canonicalPath

            // 1. Apply SYMLINKS.txt safely
            appendLog("[config] Creating ${symlinks.size} symlinks…")
            var linked = 0
            for ((dest, linkName) in symlinks) {
                runCatching {
                    val linkFile = File(prefix, linkName)
                    if (!linkFile.canonicalPath.startsWith(canonicalPrefix)) return@runCatching
                    linkFile.parentFile?.mkdirs()
                    if (linkFile.exists()) linkFile.delete()
                    Os.symlink(dest, linkFile.absolutePath)
                    linked++
                }
            }
            appendLog("[config] Linked $linked binaries")
            repairBrokenSymlinks(context)

            // 2. Ensure core directories & permissions (0755)
            listOf(prefix, home, tmpDir, etcDir, File(prefix, "bin")).forEach { dir ->
                dir.mkdirs()
                runCatching { Os.chmod(dir.absolutePath, 493) }
            }
            File(prefix, "bin").listFiles()?.forEach { f ->
                runCatching { Os.chmod(f.absolutePath, 493) }
            }
            File(prefix, "libexec").walkTopDown().maxDepth(3).forEach { f ->
                if (f.isFile) runCatching { Os.chmod(f.absolutePath, 493) }
            }
            appendLog("[config] Permissions applied (chmod 0755)")

            // 3. Configure DNS resolv.conf for pkg / git / curl
            val resolv = File(etcDir, "resolv.conf")
            if (!resolv.exists() || resolv.length() == 0L) {
                resolv.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
                runCatching { Os.chmod(resolv.absolutePath, 420) }
                appendLog("[config] Wrote etc/resolv.conf")
            }

            // 3b. Adapt hardcoded com.termux / ai.antigem paths inside text scripts & configs to com.zero.agent
            val targetFilesPath = context.filesDir.absolutePath
            val oldPrefixes = listOf(
                "/data/data/com.termux/files",
                "/data/user/0/com.termux/files",
                "/data/data/ai.antigem/files",
                "/data/user/0/ai.antigem/files"
            )
            appendLog("[config] Adapting environment paths for ${context.packageName}…")
            var checked = 0
            var adapted = 0
            prefix.walkTopDown().forEach { f ->
                if (!f.isFile || f.length() == 0L || f.length() > 512 * 1024L) return@forEach
                val nm = f.name.lowercase()
                if (nm.endsWith(".so") || nm.endsWith(".png") || nm.endsWith(".jpg") || nm.endsWith(".gz") || nm.endsWith(".xz") || nm.endsWith(".zip") || nm.endsWith(".jar") || nm.endsWith(".pyc")) return@forEach
                checked++
                if (checked % 500 == 0) {
                    val cp = (checked / 22500f).coerceIn(0.1f, 0.88f)
                    _state.value = _state.value.copy(
                        configProgress = cp,
                        configText = "Adapting files for ${context.packageName} ($checked checked)…"
                    )
                }
                runCatching {
                    val bytes = f.readBytes()
                    // Skip ELF binaries
                    if (bytes.size >= 4 && bytes[0] == 0x7f.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()) return@runCatching
                    val txt = String(bytes, Charsets.UTF_8)
                    var updated = txt
                    for (oldP in oldPrefixes) {
                        if (updated.contains(oldP)) {
                            updated = updated.replace(oldP, targetFilesPath)
                        }
                    }
                    if (updated != txt) {
                        f.writeText(updated, Charsets.UTF_8)
                        adapted++
                    }
                }
            }
            appendLog("[config] ✓ Adapted $adapted files ($checked files checked)")
            _state.value = _state.value.copy(
                configProgress = 0.92f,
                configText = "Configuring shell profiles, paths, and permissions…"
            )

            // 4. Write clean .bashrc and .profile
            val bashrc = File(home, ".bashrc")
            val envLines = buildEnv(context).entries.joinToString("\n") { (k, v) -> "export $k=\"$v\"" }
            bashrc.writeText(
                """
                # Zero-Terminal auto-configured shell
                $envLines
                cd "${home.absolutePath}" 2>/dev/null || true
                """.trimIndent() + "\n"
            )
            File(home, ".profile").writeText("if [ -f \"\$HOME/.bashrc\" ]; then . \"\$HOME/.bashrc\"; fi\n")
            appendLog("[config] Configured .bashrc & .profile")
        }

    private suspend fun verifyShell(context: Context) = withContext(Dispatchers.IO) {
        val shell = getShellBinary(context)
        if (!shell.exists()) {
            error("Shell binary missing: ${shell.absolutePath}")
        }
        appendLog("[verify] Testing ${shell.name} execution…")
        val totalBytes = getPrefixDir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val totalGb = String.format("%.2f GB", totalBytes / (1024.0 * 1024.0 * 1024.0))
        appendLog("[verify] Total installed rootfs size: $totalGb ($totalBytes bytes)")
        val pb = ProcessBuilder(shell.absolutePath, "-c", "echo ZERO_LOCAL_TOOLS_OK && pwd && command -v bash")
        pb.directory(getHomeDir(context))
        pb.environment().putAll(buildEnv(context))
        pb.redirectErrorStream(true)

        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        appendLog("[verify] Verification output:")
        output.lineSequence().forEach { appendLog(it) }
        if (code != 0 || !output.contains("ZERO_LOCAL_TOOLS_OK")) {
            error("Shell verification failed (exit $code): $output")
        }
    }
}
