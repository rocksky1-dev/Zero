package com.zero.agent.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.zero.agent.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.InflaterInputStream

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val changelog: List<String>,
    val downloadUrl: String,
    val expectedSha256: String?,
    val sizeBytes: Long,
    val patchUrl: String? = null,
    val patchSizeBytes: Long = 0L,
    val patchBaseSha256: String? = null
)

sealed class VerifyResult {
    data class Verified(val sha256: String) : VerifyResult()
    data class Failed(val reason: String) : VerifyResult()
}

class ZeroUpdater {
    companion object {
        const val DEFAULT_REPO_SLUG = "rocksky1-dev/Zero"
        private val DELTA_MAGIC = "ZDELTA1\n".toByteArray(Charsets.US_ASCII)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(repoSlug: String = DEFAULT_REPO_SLUG): UpdateInfo? = withContext(Dispatchers.IO) {
        val cleanSlug = repoSlug.trim()
            .ifBlank { DEFAULT_REPO_SLUG }
            .removePrefix("https://github.com/")
            .removeSuffix(".git")
            .trim('/')
        if (!cleanSlug.contains("/")) return@withContext null

        val apiUrl = "https://api.github.com/repos/$cleanSlug/releases/latest"
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                val tag = json.optString("tag_name").removePrefix("v").trim()
                if (tag.isEmpty() || !isNewerVersion(tag, BuildConfig.VERSION_NAME)) {
                    return@withContext null
                }

                val assets = json.optJSONArray("assets") ?: return@withContext null
                var apkUrl = ""
                var apkSize = 0L
                var patchUrl: String? = null
                var patchSize = 0L
                val expectedPatchName = "zero-delta-from-${BuildConfig.VERSION_NAME}.zdelta"

                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name")
                    val candidateUrl = asset.optString("browser_download_url")
                    if (!candidateUrl.startsWith("https://")) continue
                    if (name.endsWith(".apk", ignoreCase = true) && apkUrl.isEmpty()) {
                        apkUrl = candidateUrl
                        apkSize = asset.optLong("size", 0L)
                    } else if (name.equals(expectedPatchName, ignoreCase = true)) {
                        patchUrl = candidateUrl
                        patchSize = asset.optLong("size", 0L)
                    }
                }
                if (apkUrl.isEmpty()) return@withContext null

                val rawBody = json.optString("body", "")
                val expectedSha = Regex("(?i)sha256[:\\s]+([a-f0-9]{64})")
                    .find(rawBody)?.groupValues?.get(1)?.lowercase()
                val baseSha = Regex("(?i)base_sha256[:\\s]+([a-f0-9]{64})")
                    .find(rawBody)?.groupValues?.get(1)?.lowercase()

                val notes = rawBody.lines()
                    .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                    .filter {
                        it.isNotEmpty() &&
                            !it.lowercase().startsWith("sha256:") &&
                            !it.lowercase().startsWith("base_sha256:")
                    }
                    .take(4)
                    .ifEmpty {
                        listOf(
                            "Improved Read-Act-Read screen control",
                            "Better Auto-Pilot voice & stability",
                            "Bug fixes & performance updates"
                        )
                    }

                UpdateInfo(
                    currentVersion = BuildConfig.VERSION_NAME,
                    latestVersion = tag,
                    changelog = notes,
                    downloadUrl = apkUrl,
                    expectedSha256 = expectedSha,
                    sizeBytes = apkSize,
                    patchUrl = patchUrl,
                    patchSizeBytes = patchSize,
                    patchBaseSha256 = baseSha
                )
            }
        }.getOrNull()
    }

    /**
     * Play Store-style update download:
     * 1. If a matching tiny binary delta patch (.zdelta) exists for the installed APK,
     *    download it (usually 1-2 MB) and reconstruct the exact signed APK locally.
     * 2. Verify SHA-256 + signing certificate. If patch is missing or fails for any reason,
     *    automatically fall back to downloading the full signed APK.
     */
    suspend fun downloadSmartUpdate(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float, String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val outApk = File(dir, "zero_update.apk")

        val baseApk = File(context.applicationInfo.sourceDir)
        val canTryPatch = !info.patchUrl.isNullOrBlank() &&
            baseApk.exists() &&
            (info.patchBaseSha256.isNullOrBlank() ||
                computeSha256(baseApk).equals(info.patchBaseSha256, ignoreCase = true))

        if (canTryPatch && info.patchUrl != null) {
            val patchFile = File(dir, "zero_update.zdelta")
            val downloadedPatch = downloadToFile(info.patchUrl, patchFile, "Patch", onProgress)
            if (downloadedPatch != null) {
                val applied = runCatching { applyDeltaPatch(baseApk, downloadedPatch, outApk) }.getOrDefault(false)
                downloadedPatch.delete()
                if (applied) {
                    val verify = verifyDownloadedApk(context, outApk, info.expectedSha256)
                    if (verify is VerifyResult.Verified) {
                        return@withContext outApk
                    }
                }
                outApk.delete()
            }
        }

        // Seamless fallback to full signed APK
        return@withContext downloadApk(context, info.downloadUrl, onProgress)
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (Float, String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val outFile = File(dir, "zero_update.apk")
        downloadToFile(url, outFile, "", onProgress)
    }

    private suspend fun downloadToFile(
        url: String,
        outFile: File,
        labelPrefix: String,
        onProgress: (Float, String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext null
        runCatching {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                val total = body.contentLength()
                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var copied = 0L
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            copied += read
                            if (total > 0) {
                                val pct = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                val mb = String.format("%.2f MB", copied / (1024f * 1024f))
                                val text = if (labelPrefix.isNotEmpty()) "$labelPrefix $mb" else mb
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, text)
                                }
                            }
                        }
                    }
                }
                outFile
            }
        }.getOrNull()
    }

    /**
     * Pure-Kotlin ZDELTA1 binary patcher: reconstructs the exact CI-signed APK byte-for-byte
     * so developer signature stays 100% intact with zero on-device re-signing.
     */
    private fun applyDeltaPatch(baseFile: File, patchFile: File, outFile: File): Boolean {
        patchFile.inputStream().buffered().use { rawIn ->
            val header = ByteArray(DELTA_MAGIC.size)
            if (rawIn.read(header) != header.size || !header.contentEquals(DELTA_MAGIC)) {
                return false
            }
            val metaIn = DataInputStream(rawIn)
            val expectedBaseSize = metaIn.readInt().toLong() and 0xFFFFFFFFL
            val expectedTargetSize = metaIn.readInt().toLong() and 0xFFFFFFFFL
            if (baseFile.length() != expectedBaseSize) {
                return false
            }

            RandomAccessFile(baseFile, "r").use { baseRaf ->
                outFile.outputStream().buffered().use { out ->
                    InflaterInputStream(rawIn).use { zIn ->
                        val dis = DataInputStream(zIn)
                        val buf = ByteArray(16384)
                        var written = 0L
                        while (written < expectedTargetSize) {
                            val op = dis.readUnsignedByte()
                            when (op) {
                                0 -> { // COPY from installed base APK
                                    val offset = dis.readInt().toLong() and 0xFFFFFFFFL
                                    var len = dis.readInt()
                                    if (len < 0 || offset + len > expectedBaseSize) return false
                                    baseRaf.seek(offset)
                                    while (len > 0) {
                                        val toRead = minOf(len, buf.size)
                                        val read = baseRaf.read(buf, 0, toRead)
                                        if (read <= 0) return false
                                        out.write(buf, 0, read)
                                        len -= read
                                        written += read
                                    }
                                }
                                1 -> { // ADD literal new bytes
                                    var len = dis.readInt()
                                    if (len < 0) return false
                                    while (len > 0) {
                                        val toRead = minOf(len, buf.size)
                                        val read = dis.read(buf, 0, toRead)
                                        if (read <= 0) return false
                                        out.write(buf, 0, read)
                                        len -= read
                                        written += read
                                    }
                                }
                                else -> return false
                            }
                        }
                        if (written != expectedTargetSize) return false
                    }
                }
            }
        }
        return true
    }

    fun verifyDownloadedApk(context: Context, apkFile: File, expectedSha256: String?): VerifyResult {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            return VerifyResult.Failed("Downloaded APK file is missing or empty.")
        }

        val actualSha = computeSha256(apkFile)
        if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            return VerifyResult.Failed("Checksum mismatch. Please retry update.")
        }

        val pm = context.packageManager
        val installedSigners = getInstalledSignerDigests(pm, context.packageName)
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
        } ?: return VerifyResult.Failed("Invalid or corrupted APK package.")

        if (archiveInfo.packageName != context.packageName) {
            return VerifyResult.Failed("Package ID mismatch (${archiveInfo.packageName}).")
        }

        val archiveSigners = extractSignerDigests(archiveInfo)
        if (installedSigners.isNotEmpty() && archiveSigners.intersect(installedSigners).isEmpty()) {
            return VerifyResult.Failed(
                "Signing key mismatch — add the persistent ZERO_KEYSTORE_B64 secret in rocksky1-dev/Zero, then install once over a clean uninstall."
            )
        }

        return VerifyResult.Verified(actualSha)
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var r: Int
            while (input.read(buf).also { r = it } != -1) {
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getInstalledSignerDigests(pm: PackageManager, pkg: String): Set<String> {
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return emptySet()
        return extractSignerDigests(info)
    }

    private fun extractSignerDigests(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners ?: emptyArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures ?: emptyArray()
        }
        return sigs.map { sig ->
            val md = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            md.joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val lParts = latest.split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(lParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val l = lParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return false
    }
}
