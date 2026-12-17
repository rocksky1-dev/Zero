package com.zero.agent.studio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class StudioAiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val models = listOf("gemini-3.8-flash", "gemini-4-hydrogen", "gemini-3.5-flash-lite")

    suspend fun generateSoundSpec(
        apiKey: String,
        userPrompt: String,
        onStatus: (String) -> Unit = {}
    ): Result<SoundSpec> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Gemini API key is missing. Add it in Zero Settings."))
        }
        var lastError = "Invalid JSON spec"
        var retryHint: String? = null

        repeat(2) { attempt ->
            onStatus(if (attempt == 0) "Generating sound JSON spec…" else "Retrying sound spec (fixing format)…")
            val prompt = if (retryHint == null) {
                userPrompt
            } else {
                "$userPrompt\n\nPREVIOUS OUTPUT WAS INVALID: $retryHint\nReturn ONLY a corrected JSON object matching the schema."
            }
            val raw = callGeminiJson(apiKey, SOUND_SYSTEM_PROMPT, prompt)
                ?: return@withContext Result.failure(IllegalStateException("Could not reach Gemini API. Check internet and API key."))

            when (val res = StudioJsonValidator.parseSoundSpec(raw)) {
                is ValidationResult.Valid -> return@withContext Result.success(res.value)
                is ValidationResult.Invalid -> {
                    lastError = res.reason
                    retryHint = res.reason
                }
            }
        }
        Result.failure(IllegalStateException("AI returned invalid sound JSON twice: $lastError"))
    }

    suspend fun generateMotionSpec(
        apiKey: String,
        userPrompt: String,
        onStatus: (String) -> Unit = {}
    ): Result<MotionSpec> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Gemini API key is missing. Add it in Zero Settings."))
        }
        var lastError = "Invalid JSON spec"
        var retryHint: String? = null

        repeat(2) { attempt ->
            onStatus(if (attempt == 0) "Generating motion JSON spec…" else "Retrying motion spec (fixing format)…")
            val prompt = if (retryHint == null) {
                userPrompt
            } else {
                "$userPrompt\n\nPREVIOUS OUTPUT WAS INVALID: $retryHint\nReturn ONLY a corrected JSON object matching the schema."
            }
            val raw = callGeminiJson(apiKey, MOTION_SYSTEM_PROMPT, prompt)
                ?: return@withContext Result.failure(IllegalStateException("Could not reach Gemini API. Check internet and API key."))

            when (val res = StudioJsonValidator.parseMotionSpec(raw)) {
                is ValidationResult.Valid -> return@withContext Result.success(res.value)
                is ValidationResult.Invalid -> {
                    lastError = res.reason
                    retryHint = res.reason
                }
            }
        }
        Result.failure(IllegalStateException("AI returned invalid motion JSON twice: $lastError"))
    }

    private fun callGeminiJson(apiKey: String, systemPrompt: String, userPrompt: String): String? {
        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            put("contents", JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            ))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.5)
                put("responseMimeType", "application/json")
            })
        }

        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bodyStr = resp.body?.string() ?: return@use null
                    val json = JSONObject(bodyStr)
                    val text = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                    if (!text.isNullOrBlank()) return text
                }
            }
        }
        return null
    }

    companion object {
        private val SOUND_SYSTEM_PROMPT = """
            You are a sound-design JSON generator.
            NEVER return code, Python, explanations, or markdown. Return ONLY a single valid JSON object.
            Schema:
            {
              "title": "short name",
              "duration_sec": 0.2 to 15.0,
              "volume": 0.1 to 1.0,
              "echo": { "delay_ms": 0 to 800, "feedback": 0.0 to 0.7, "mix": 0.0 to 0.6 },
              "notes": [
                {
                  "start_sec": 0.0,
                  "duration_sec": 0.35,
                  "freq_hz": 523.25,
                  "end_freq_hz": 523.25,
                  "waveform": "sine" | "square" | "triangle" | "sawtooth" | "noise",
                  "gain": 0.01 to 1.0,
                  "envelope": { "attack_sec": 0.01, "decay_sec": 0.08, "sustain": 0.4, "release_sec": 0.2 },
                  "harmonics": [1.0, 0.35, 0.12]
                }
              ]
            }
            Design musical, pleasant, realistic audio using chords, arpeggios, pitch glides, harmonics, and echo.
        """.trimIndent()

        private val MOTION_SYSTEM_PROMPT = """
            You are a motion-graphics JSON generator.
            NEVER return code, Python, explanations, or markdown. Return ONLY a single valid JSON object.
            Schema:
            {
              "title": "short name",
              "width": 720,
              "height": 720,
              "fps": 30,
              "duration_sec": 1.0 to 12.0,
              "background": { "start": "#141412", "end": "#2B1914", "angle_deg": 135 },
              "elements": [
                {
                  "type": "circle" | "rect" | "rounded_rect" | "line" | "star" | "text",
                  "color": "#FF5A36",
                  "text": "optional text when type is text",
                  "font_size": 56,
                  "bold": true,
                  "corner_radius": 24,
                  "stroke_width": 0,
                  "keyframes": [
                    { "t": 0.0, "x": 0.5, "y": 0.5, "scale": 0.2, "rotation_deg": 0, "alpha": 0.0, "width": 0.25, "height": 0.25, "easing": "overshoot" },
                    { "t": 0.4, "x": 0.5, "y": 0.5, "scale": 1.0, "rotation_deg": 0, "alpha": 1.0, "width": 0.25, "height": 0.25, "easing": "ease_out" }
                  ]
                }
              ],
              "sound": {
                "title": "matching audio cues",
                "duration_sec": 4.0,
                "volume": 0.8,
                "echo": { "delay_ms": 180, "feedback": 0.3, "mix": 0.25 },
                "notes": [
                  { "start_sec": 0.0, "duration_sec": 0.5, "freq_hz": 220, "end_freq_hz": 440, "waveform": "sine", "gain": 0.5, "envelope": { "attack_sec": 0.02, "decay_sec": 0.1, "sustain": 0.5, "release_sec": 0.3 }, "harmonics": [1.0, 0.3] }
                ]
              }
            }
            Normalized coordinates: x=0.5, y=0.5 is center. Use crisp typography, layered shapes, smooth easing, and synced sound cues.
        """.trimIndent()
    }
}
