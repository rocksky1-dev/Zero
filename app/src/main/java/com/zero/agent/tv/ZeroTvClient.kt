package com.zero.agent.tv

import android.content.Context
import android.util.Base64
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class TvLiveStatus(
    val reachable: Boolean = false,
    val tvOn: Boolean = false,
    val model: String = "",
    val currentPackage: String = "",
    val latencyMs: Long = -1L,
    val accessibilityOk: Boolean = false
)

object ZeroTvClient {
    private val pingClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    private val actionClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun pingTv(context: Context): TvLiveStatus = withContext(Dispatchers.IO) {
        val ip = ZeroTvConfig.getPairedTvIp(context)
        val port = ZeroTvConfig.getPairedTvPort(context)
        if (ip.isBlank()) return@withContext TvLiveStatus()
        val t0 = System.currentTimeMillis()
        runCatching {
            val req = Request.Builder().url("http://$ip:$port/ping").get().build()
            pingClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext TvLiveStatus()
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                TvLiveStatus(
                    reachable = json.optBoolean("ok", false),
                    tvOn = json.optBoolean("tv_on", false),
                    model = json.optString("model"),
                    currentPackage = json.optString("current_package"),
                    latencyMs = System.currentTimeMillis() - t0,
                    accessibilityOk = json.optBoolean("accessibility_ok", false)
                )
            }
        }.getOrDefault(TvLiveStatus())
    }

    suspend fun pairTv(context: Context, ip: String, port: Int, code: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val cleanIp = ip.trim()
            if (cleanIp.isBlank() || code.trim().length != 6) {
                return@withContext false to "Enter TV IP and 6-digit pairing code."
            }
            runCatching {
                val payload = JSONObject().put("code", code.trim()).toString()
                val req = Request.Builder()
                    .url("http://$cleanIp:$port/pair")
                    .post(payload.toRequestBody(jsonType))
                    .build()
                actionClient.newCall(req).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    if (json.optBoolean("ok", false)) {
                        val token = json.optString("token")
                        ZeroTvConfig.savePairedTv(context, cleanIp, port, token)
                        true to "Paired with ${json.optString("model", "Android TV")}!"
                    } else {
                        false to json.optString("error", "Pairing failed.")
                    }
                }
            }.getOrElse { false to "Could not reach TV at $cleanIp:$port (${it.message})" }
        }

    fun executeSync(context: Context, toolName: String, args: JSONObject): JSONObject {
        val ip = ZeroTvConfig.getPairedTvIp(context)
        val port = ZeroTvConfig.getPairedTvPort(context)
        val token = ZeroTvConfig.getPairedTvToken(context)
        if (ip.isBlank() || token.isBlank()) {
            return JSONObject().put("ok", false).put("error", "No TV paired yet. Tap the TV icon in Zero's top bar to login/pair with your Android TV.")
        }
        if (toolName == "tv_press_key" && GoogleTvRemoteClient.isPaired(context)) {
            val key = args.optString("key", "").trim().lowercase()
            val count = args.optInt("count", 1).coerceIn(1, 15)
            val ok = GoogleTvRemoteClient.sendKeySync(context, key, count)
            if (ok) {
                return JSONObject()
                    .put("ok", true)
                    .put("key", key)
                    .put("count", count)
                    .put("method", "google_tv_remote_v2")
            }
        }
        if (toolName == "tv_status") {
            val t0 = System.currentTimeMillis()
            return runCatching {
                val req = Request.Builder().url("http://$ip:$port/ping").get().build()
                pingClient.newCall(req).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    json.put("latency_ms", System.currentTimeMillis() - t0).put("tv_ip", ip)
                }
            }.getOrElse {
                JSONObject().put("ok", true).put("reachable", false).put("tv_on", false).put("message", "TV appears OFF or unreachable on Wi-Fi ($ip:$port).")
            }
        }
        return runCatching {
            val payload = JSONObject().put("action", toolName).put("args", args).toString()
            val req = Request.Builder()
                .url("http://$ip:$port/action")
                .addHeader("X-Zero-Token", token)
                .post(payload.toRequestBody(jsonType))
                .build()
            actionClient.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                val b64 = json.optString("image_base64")
                if (b64.isNotBlank()) {
                    runCatching {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        val shotFile = File(context.cacheDir, "tv_shot_${System.currentTimeMillis()}.jpg")
                        shotFile.writeBytes(bytes)
                        json.remove("image_base64")
                        json.put("attach_file_path", shotFile.absolutePath)
                        json.put("attach_file_name", shotFile.name)
                        json.put("attach_mime_type", "image/jpeg")
                        json.put("attach_size_bytes", shotFile.length())
                    }
                }
                json
            }
        }.getOrElse {
            JSONObject().put("ok", false).put("error", "TV unreachable ($ip:$port): ${it.message}")
        }
    }

    fun notifyTaskEndAsync(context: Context) {
        val ip = ZeroTvConfig.getPairedTvIp(context)
        val port = ZeroTvConfig.getPairedTvPort(context)
        val token = ZeroTvConfig.getPairedTvToken(context)
        if (ip.isBlank() || token.isBlank()) return
        Thread {
            runCatching {
                val payload = JSONObject().put("action", "tv_task_end").put("args", JSONObject()).toString()
                val req = Request.Builder()
                    .url("http://$ip:$port/action")
                    .addHeader("X-Zero-Token", token)
                    .post(payload.toRequestBody(jsonType))
                    .build()
                pingClient.newCall(req).execute().close()
            }
        }.start()
    }
}
