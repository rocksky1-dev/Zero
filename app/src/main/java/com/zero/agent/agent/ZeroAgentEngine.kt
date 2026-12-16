package com.zero.agent.agent

import android.accessibilityservice.AccessibilityService
import com.zero.agent.accessibility.ZeroAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentResult(
    val reply: String,
    val steps: List<String>,
    val latencyMs: Long
)

class ZeroAgentEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun handleCommand(
        prompt: String,
        apiKey: String,
        autoPilot: Boolean,
        includeScreen: Boolean
    ): AgentResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val lower = prompt.lowercase().trim()
        val service = ZeroAccessibilityService.instance

        // Layer 1: Local Fast-Path (< 20ms, 0 API calls)
        if (autoPilot && service != null) {
            when {
                lower == "back" || lower == "go back" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    return@withContext AgentResult("Went back.", listOf("Executed local Back action"), System.currentTimeMillis() - start)
                }
                lower == "home" || lower == "go home" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    return@withContext AgentResult("Returned to Home screen.", listOf("Executed local Home action"), System.currentTimeMillis() - start)
                }
                lower.startsWith("open ") -> {
                    val app = prompt.substring(5).trim()
                    if (service.launchAppByName(app)) {
                        return@withContext AgentResult("Opened $app.", listOf("Launched $app locally"), System.currentTimeMillis() - start)
                    }
                }
                lower.contains("scroll down") -> {
                    service.swipe(540f, 1500f, 540f, 600f)
                    return@withContext AgentResult("Scrolled down.", listOf("Swiped down locally"), System.currentTimeMillis() - start)
                }
            }
        }

        if (apiKey.isBlank()) {
            return@withContext AgentResult(
                "Add your free Google AI Studio API key in Settings (top-right) to enable Gemini 3.8 Flash / 4 Hydrogen.",
                emptyList(),
                System.currentTimeMillis() - start
            )
        }

        // Layer 2: Agentic Loop with Accessibility UI Tree
        val steps = mutableListOf<String>()
        val maxIterations = if (autoPilot) 4 else 1
        var finalReply = "Done."

        for (stepIdx in 1..maxIterations) {
            val screenTree = if (includeScreen || autoPilot) {
                service?.dumpScreenTree() ?: "Accessibility service not enabled"
            } else {
                "Screen reading off"
            }

            val systemPrompt = if (autoPilot) {
                "You are Zero, a fast Android phone-control agent.\n" +
                    "Respond ONLY with a valid JSON object:\n" +
                    "{\"action\": \"tap|swipe|type|open_app|back|done\", \"x\": 0, \"y\": 0, \"text\": \"\", \"reply\": \"short user message\"}\n" +
                    "Current Android UI tree:\n$screenTree"
            } else {
                "You are Zero, a concise, helpful AI assistant. Screen context:\n$screenTree"
            }

            val responseText = runCatching { callGeminiFlash(apiKey, "$systemPrompt\n\nUser request: $prompt") }
                .getOrElse { "Network error. Check your internet connection and try again." }
            if (!autoPilot) {
                finalReply = responseText
                break
            }

            val parsed = runCatching { JSONObject(extractJson(responseText)) }.getOrNull()
            if (parsed == null) {
                finalReply = responseText
                break
            }

            val action = parsed.optString("action", "done")
            finalReply = parsed.optString("reply", "Completed.")

            when (action) {
                "tap" -> {
                    val x = parsed.optDouble("x", 0.0).toFloat()
                    val y = parsed.optDouble("y", 0.0).toFloat()
                    service?.tapAt(x, y)
                    steps.add("Tapped ($x, $y)")
                }
                "type" -> {
                    val txt = parsed.optString("text", "")
                    service?.typeInFocusedInput(txt)
                    steps.add("Typed '$txt'")
                }
                "open_app" -> {
                    val app = parsed.optString("text", "")
                    service?.launchAppByName(app)
                    steps.add("Opened $app")
                }
                "back" -> {
                    service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    steps.add("Pressed Back")
                }
                "swipe" -> {
                    service?.swipe(540f, 1500f, 540f, 600f)
                    steps.add("Scrolled screen")
                }
                else -> {
                    steps.add("Task complete")
                    break
                }
            }
            delay(450)
        }

        AgentResult(finalReply, steps, System.currentTimeMillis() - start)
    }

    private fun extractJson(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start != -1 && end > start) raw.substring(start, end + 1) else raw
    }

    private fun callGeminiFlash(apiKey: String, prompt: String): String {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent?key=$apiKey"
        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                    })
                })
            })
        }
        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return "API Error ${resp.code}: $raw"
            val json = JSONObject(raw)
            return json.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                ?: "No response"
        }
    }
}
