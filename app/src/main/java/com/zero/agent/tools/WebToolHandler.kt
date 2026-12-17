package com.zero.agent.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.zero.agent.agent.SafetyGuard
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class WebToolHandler(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "web_search" -> {
                    val q = URLEncoder.encode(args.optString("query"), "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened web search for '${args.optString("query")}'.")
                }

                "fetch_page" -> {
                    val url = args.optString("url").trim()
                    if (!url.startsWith("https://")) return@runCatching err("Only HTTPS URLs are allowed.")
                    val req = Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching err("HTTP ${resp.code} fetching page.")
                        val html = resp.body?.string().orEmpty()
                        val text = html
                            .replace(Regex("(?is)<script.*?</script>"), " ")
                            .replace(Regex("(?is)<style.*?</style>"), " ")
                            .replace(Regex("<[^>]+>"), " ")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .take(4000)
                        ok().put("url", url)
                            .put("content", SafetyGuard.wrapUntrustedData("web", text))
                    }
                }

                "download_file" -> {
                    val url = args.optString("url").trim()
                    if (!url.startsWith("https://")) return@runCatching err("Only HTTPS downloads are allowed.")
                    val name = args.optString("filename", "download.bin").replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val out = File(context.getExternalFilesDir(null) ?: context.filesDir, name)
                    val req = Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching err("HTTP ${resp.code} downloading file.")
                        resp.body?.byteStream()?.use { input ->
                            out.outputStream().use { input.copyTo(it) }
                        }
                    }
                    ok().put("saved_path", out.absolutePath).put("size_bytes", out.length())
                }

                "translate" -> {
                    val text = URLEncoder.encode(args.optString("text"), "UTF-8")
                    val lang = URLEncoder.encode(args.optString("target_lang", "en"), "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://translate.google.com/?sl=auto&tl=$lang&text=$text")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Google Translate.")
                }

                "get_weather" -> {
                    val city = URLEncoder.encode(args.optString("city"), "UTF-8")
                    val req = Request.Builder().url("https://wttr.in/$city?format=3").build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching err("Weather fetch failed (HTTP ${resp.code}).")
                        val txt = resp.body?.string()?.trim().orEmpty()
                        ok().put("weather", SafetyGuard.wrapUntrustedData("weather", txt))
                    }
                }

                "get_location" -> {
                    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (!fine && !coarse) {
                        return@runCatching err("Location permission not granted.")
                    }
                    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    val loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                        ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: return@runCatching err("No cached location available.")
                    ok().put("lat", loc.latitude).put("lon", loc.longitude)
                }

                "navigate_to" -> {
                    val dest = URLEncoder.encode(args.optString("destination"), "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$dest")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened navigation to ${args.optString("destination")}.")
                }

                "search_places" -> {
                    val q = URLEncoder.encode(args.optString("query"), "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Maps search for '${args.optString("query")}'.")
                }

                "share_location" -> {
                    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (!fine && !coarse) return@runCatching err("Location permission not granted.")
                    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    val loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                        ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: return@runCatching err("No cached location available.")
                    val link = "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "My location: $link")
                    }
                    context.startActivity(Intent.createChooser(intent, "Share location").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    ok().put("shared_link", link)
                }

                else -> err("Unknown web tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Web action failed.") }
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
