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
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val changelog: List<String>,
    val downloadUrl: String,
    val expectedSha256: String?,
    val sizeBytes: Long
)

sealed class VerifyResult {
    data class Verified(val sha256: String) : VerifyResult()
    data class Failed(val reason: String) : VerifyResult()
}

class ZeroUpdater {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(repoSlug: String): UpdateInfo? = withContext(Dispatchers.IO) {
        val cleanSlug = repoSlug.trim().removePrefix("https://github.com/").trim('/')
        if (!cleanSlug.contains("/")) return@withContext null

        val apiUrl = "https://api.github.com/repos/$cleanSlug/releases/latest"
        if (!apiUrl.startsWith("https://")) return@withContext null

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
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name")
                    val candidateUrl = asset.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) && candidateUrl.startsWith("https://")) {
                        apkUrl = candidateUrl
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
                if (apkUrl.isEmpty()) return@withContext null

                val rawBody = json.optString("body", "")
                val expectedSha = Regex("(?i)sha256[:\\s]+([a-f0-9]{64})").find(rawBody)?.groupValues?.get(1)?.lowercase()
                val notes = rawBody.lines()
                    .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                    .filter { it.isNotEmpty() && !it.lowercase().startsWith("sha256:") }
                    .take(4)
                    .ifEmpty {
                        listOf(
                            "Faster UI tree & gesture speed",
                            "Improved Voice & Auto-Pilot sync",
                            "Bug fixes & stability"
                        )
                    }

                UpdateInfo(
                    currentVersion = BuildConfig.VERSION_NAME,
                    latestVersion = tag,
                    changelog = notes,
                    downloadUrl = apkUrl,
                    expectedSha256 = expectedSha,
                    sizeBytes = apkSize
                )
            }
        }.getOrNull()
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (Float, String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext null
        runCatching {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                val total = body.contentLength()
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val outFile = File(dir, "zero_update.apk")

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
                                val mb = String.format("%.1f MB", copied / (1024f * 1024f))
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, mb)
                                }
                            }
                        }
                    }
                }
                outFile
            }
        }.getOrNull()
    }

    fun verifyDownloadedApk(context: Context, apkFile: File, expectedSha256: String?): VerifyResult {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            return VerifyResult.Failed("Downloaded APK file is missing or empty.")
        }

        // 1. Verify SHA-256 checksum if provided by release metadata
        val actualSha = computeSha256(apkFile)
        if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            return VerifyResult.Failed("Checksum mismatch (expected $expectedSha256, got $actualSha).")
        }

        // 2. Verify APK package name & signing certificate match currently installed app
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
            return VerifyResult.Failed("APK signing certificate does not match this app.")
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
