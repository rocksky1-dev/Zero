package com.zero.agent.terminal

import android.content.Context
import android.system.Os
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

data class LocalEnvInstallState(
    val isInstalling: Boolean = false,
    val isInstalled: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val errorText: String? = null
)

/**
 * Manages Zero's own standalone Linux userspace inside app-private filesDir/usr.
 * No external Termux app or allow-external-apps flag required.
 */
object ZeroLocalEnv {

    const val DEFAULT_BOOTSTRAP_URL =
        "https://github.com/termux/termux-packages/releases/latest/download/bootstrap-aarch64.zip"

    private val _state = MutableStateFlow(LocalEnvInstallState())
    val state = _state.asStateFlow()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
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

    fun isInstalled(context: Context): Boolean {
        val shell = getShellBinary(context)
        return shell.exists() && shell.canExecute()
    }

    fun refreshState(context: Context) {
        val ok = isInstalled(context)
        _state.value = _state.value.copy(
            isInstalled = ok,
            statusText = if (ok) "Standalone Linux shell ready" else "Not installed yet"
        )
    }

    fun buildEnv(context: Context): Map<String, String> {
        val prefix = getPrefixDir(context).absolutePath
        val home = getHomeDir(context).absolutePath
        val tmp = getTmpDir(context).absolutePath
        return mapOf(
            "PREFIX" to prefix,
            "HOME" to home,
            "TMPDIR" to tmp,
            "PATH" to "$prefix/bin:$prefix/bin/applets:/system/bin:/system/xbin",
            "LD_LIBRARY_PATH" to "$prefix/lib",
            "LANG" to "en_US.UTF-8",
            "TERM" to "xterm-256color"
        )
    }

    suspend fun installFromUrl(
        context: Context,
        downloadUrl: String = DEFAULT_BOOTSTRAP_URL
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanUrl = downloadUrl.trim()
        if (!cleanUrl.startsWith("https://")) {
            val msg = "Only HTTPS bootstrap URLs are allowed."
            _state.value = _state.value.copy(isInstalling = false, errorText = msg)
            return@withContext Result.failure(IllegalArgumentException(msg))
        }

        _state.value = LocalEnvInstallState(
            isInstalling = true,
            isInstalled = isInstalled(context),
            progress = 0.02f,
            statusText = "Downloading Linux bootstrap…",
            errorText = null
        )

        val tempZip = File(context.cacheDir, "zero_bootstrap.zip")
        try {
            val req = Request.Builder().url(cleanUrl).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: error("Empty download response.")
                val total = body.contentLength()
                var downloaded = 0L

                BufferedInputStream(body.byteStream()).use { inp ->
                    BufferedOutputStream(FileOutputStream(tempZip)).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = inp.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val p = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                _state.value = _state.value.copy(
                                    progress = p * 0.65f,
                                    statusText = "Downloading… ${downloaded / (1024 * 1024)} MB / ${total / (1024 * 1024)} MB"
                                )
                            } else {
                                _state.value = _state.value.copy(
                                    progress = 0.35f,
                                    statusText = "Downloading… ${downloaded / (1024 * 1024)} MB"
                                )
                            }
                        }
                        out.flush()
                    }
                }
            }

            if (tempZip.length() < 5 * 1024 * 1024L) {
                error("Downloaded archive is too small (${tempZip.length()} bytes). Check URL.")
            }

            _state.value = _state.value.copy(progress = 0.70f, statusText = "Extracting files safely…")
            extractBootstrap(context, tempZip)

            val ready = isInstalled(context)
            if (!ready) {
                error("Extraction completed but no executable bash/sh binary was found in filesDir/usr/bin.")
            }

            _state.value = LocalEnvInstallState(
                isInstalling = false,
                isInstalled = true,
                progress = 1f,
                statusText = "Standalone Linux shell ready",
                errorText = null
            )
            Result.success(Unit)
        } catch (e: Exception) {
            val msg = e.message ?: "Bootstrap install failed."
            _state.value = _state.value.copy(
                isInstalling = false,
                isInstalled = isInstalled(context),
                errorText = msg,
                statusText = ""
            )
            Result.failure(e)
        } finally {
            runCatching { if (tempZip.exists()) tempZip.delete() }
        }
    }

    private suspend fun extractBootstrap(context: Context, zipFile: File) = withContext(Dispatchers.IO) {
        val prefix = getPrefixDir(context)
        if (prefix.exists()) {
            runCatching { prefix.deleteRecursively() }
        }
        prefix.mkdirs()
        getHomeDir(context).mkdirs()
        val canonicalPrefix = prefix.canonicalPath

        val symlinks = mutableListOf<Pair<String, String>>()
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
            var entryCount = 0
            while (true) {
                coroutineContext.ensureActive()
                val entry = zis.nextEntry ?: break
                val name = entry.name.removePrefix("./")
                if (name.isBlank()) {
                    zis.closeEntry()
                    continue
                }

                // Collect Termux-style SYMLINKS.txt instead of writing as plain file
                if (name == "SYMLINKS.txt") {
                    val text = zis.bufferedReader(Charsets.UTF_8).readText()
                    text.lineSequence().forEach { line ->
                        val parts = line.split("←")
                        if (parts.size == 2) {
                            symlinks.add(parts[0].trim() to parts[1].trim().removePrefix("./"))
                        }
                    }
                    zis.closeEntry()
                    continue
                }

                val target = File(prefix, name)
                // Zip-slip protection
                if (!target.canonicalPath.startsWith(canonicalPrefix)) {
                    zis.closeEntry()
                    continue
                }

                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(target)).use { bos ->
                        zis.copyTo(bos)
                    }
                    if (name.startsWith("bin/") || name.startsWith("libexec/") || name.endsWith(".so")) {
                        runCatching { target.setExecutable(true, false) }
                    }
                }
                zis.closeEntry()
                entryCount++
                if (entryCount % 150 == 0) {
                    _state.value = _state.value.copy(
                        progress = (0.70f + (entryCount.coerceAtMost(2500) / 2500f) * 0.22f).coerceAtMost(0.92f),
                        statusText = "Extracting ($entryCount files)…"
                    )
                }
            }
        }

        // Apply extracted symlinks safely
        _state.value = _state.value.copy(progress = 0.94f, statusText = "Linking binaries…")
        for ((dest, linkName) in symlinks) {
            runCatching {
                val linkFile = File(prefix, linkName)
                if (!linkFile.canonicalPath.startsWith(canonicalPrefix)) return@runCatching
                linkFile.parentFile?.mkdirs()
                if (linkFile.exists()) linkFile.delete()
                Os.symlink(dest, linkFile.absolutePath)
            }
        }

        // Ensure tmp and bin executables have proper permissions
        getTmpDir(context).mkdirs()
        File(prefix, "bin").listFiles()?.forEach { f ->
            runCatching { f.setExecutable(true, false) }
        }
    }
}
