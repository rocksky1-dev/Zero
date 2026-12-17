package com.zero.agent.studio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

enum class StudioMode { SOUND, MOTION }

data class SoundNote(
    val startSec: Float,
    val durationSec: Float,
    val freqHz: Float,
    val endFreqHz: Float,
    val waveform: String,
    val gain: Float,
    val attackSec: Float,
    val decaySec: Float,
    val sustain: Float,
    val releaseSec: Float,
    val harmonics: List<Float>
)

data class SoundSpec(
    val title: String,
    val durationSec: Float,
    val sampleRate: Int = 44100,
    val volume: Float,
    val echoDelayMs: Int,
    val echoFeedback: Float,
    val echoMix: Float,
    val notes: List<SoundNote>,
    val rawJson: String
)

data class MotionKeyframe(
    val t: Float,
    val x: Float,
    val y: Float,
    val scale: Float,
    val rotationDeg: Float,
    val alpha: Float,
    val width: Float,
    val height: Float,
    val easing: String
)

data class MotionElement(
    val type: String,
    val colorHex: String,
    val text: String,
    val fontSize: Float,
    val bold: Boolean,
    val cornerRadius: Float,
    val strokeWidth: Float,
    val keyframes: List<MotionKeyframe>
)

data class MotionSpec(
    val title: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationSec: Float,
    val bgStartHex: String,
    val bgEndHex: String,
    val bgAngleDeg: Float,
    val elements: List<MotionElement>,
    val sound: SoundSpec?,
    val rawJson: String
)

sealed class ValidationResult<out T> {
    data class Valid<T>(val value: T) : ValidationResult<T>()
    data class Invalid(val reason: String) : ValidationResult<Nothing>()
}

object StudioJsonValidator {

    private val ALLOWED_WAVEFORMS = setOf("sine", "square", "triangle", "sawtooth", "noise")
    private val ALLOWED_SHAPES = setOf("circle", "rect", "rounded_rect", "line", "star", "text")
    private val ALLOWED_EASINGS = setOf("linear", "ease_in", "ease_out", "ease_in_out", "overshoot")

    fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val first = trimmed.indexOf('{')
        val last = trimmed.lastIndexOf('}')
        if (first >= 0 && last > first) {
            return trimmed.substring(first, last + 1)
        }
        return trimmed
    }

    fun parseSoundSpec(rawText: String): ValidationResult<SoundSpec> {
        val jsonStr = extractJsonObject(rawText)
        val root = runCatching { JSONObject(jsonStr) }.getOrNull()
            ?: return ValidationResult.Invalid("Response is not a valid JSON object.")
        return parseSoundObject(root, jsonStr)
    }

    fun parseSoundObject(root: JSONObject, rawJson: String = root.toString(2)): ValidationResult<SoundSpec> {
        val notesArr = root.optJSONArray("notes")
            ?: return ValidationResult.Invalid("Missing required 'notes' array.")
        if (notesArr.length() == 0) {
            return ValidationResult.Invalid("'notes' array must contain at least 1 note.")
        }

        val durationSec = clampFloat(root.optDouble("duration_sec", 2.0), 0.2f, 15.0f)
        val volume = clampFloat(root.optDouble("volume", 0.85), 0.1f, 1.0f)

        val echoObj = root.optJSONObject("echo")
        val echoDelayMs = (echoObj?.optInt("delay_ms", 0) ?: root.optInt("echo_delay_ms", 0)).coerceIn(0, 800)
        val echoFeedback = clampFloat(
            echoObj?.optDouble("feedback", 0.0) ?: root.optDouble("echo_feedback", 0.0),
            0f,
            0.7f
        )
        val echoMix = clampFloat(
            echoObj?.optDouble("mix", 0.0) ?: root.optDouble("echo_mix", 0.0),
            0f,
            0.6f
        )

        val notes = mutableListOf<SoundNote>()
        val count = notesArr.length().coerceAtMost(64)
        for (i in 0 until count) {
            val n = notesArr.optJSONObject(i) ?: continue
            val startSec = clampFloat(n.optDouble("start_sec", 0.0), 0f, durationSec)
            val noteDur = clampFloat(n.optDouble("duration_sec", 0.25), 0.02f, 10.0f)
            val freq = clampFloat(n.optDouble("freq_hz", 440.0), 40f, 8000f)
            val endFreq = clampFloat(n.optDouble("end_freq_hz", freq.toDouble()), 40f, 8000f)
            val waveRaw = n.optString("waveform", "sine").trim().lowercase()
            val waveform = if (waveRaw in ALLOWED_WAVEFORMS) waveRaw else "sine"
            val gain = clampFloat(n.optDouble("gain", 0.6), 0.01f, 1.0f)

            val envObj = n.optJSONObject("envelope")
            val attack = clampFloat(envObj?.optDouble("attack_sec", 0.01) ?: n.optDouble("attack_sec", 0.01), 0.002f, 2.0f)
            val decay = clampFloat(envObj?.optDouble("decay_sec", 0.08) ?: n.optDouble("decay_sec", 0.08), 0.005f, 3.0f)
            val sustain = clampFloat(envObj?.optDouble("sustain", 0.5) ?: n.optDouble("sustain", 0.5), 0.0f, 1.0f)
            val release = clampFloat(envObj?.optDouble("release_sec", 0.12) ?: n.optDouble("release_sec", 0.12), 0.005f, 4.0f)

            val harmonics = mutableListOf<Float>()
            val hArr = n.optJSONArray("harmonics")
            if (hArr != null) {
                for (j in 0 until hArr.length().coerceAtMost(6)) {
                    harmonics.add(clampFloat(hArr.optDouble(j, 0.0), 0f, 1.0f))
                }
            }

            notes.add(
                SoundNote(
                    startSec = startSec,
                    durationSec = noteDur,
                    freqHz = freq,
                    endFreqHz = endFreq,
                    waveform = waveform,
                    gain = gain,
                    attackSec = attack,
                    decaySec = decay,
                    sustain = sustain,
                    releaseSec = release,
                    harmonics = harmonics
                )
            )
        }

        if (notes.isEmpty()) {
            return ValidationResult.Invalid("No valid note objects found in 'notes'.")
        }

        val title = root.optString("title", "Zero Sound").trim().take(60).ifBlank { "Zero Sound" }
        return ValidationResult.Valid(
            SoundSpec(
                title = title,
                durationSec = durationSec,
                sampleRate = 44100,
                volume = volume,
                echoDelayMs = echoDelayMs,
                echoFeedback = echoFeedback,
                echoMix = echoMix,
                notes = notes,
                rawJson = rawJson
            )
        )
    }

    fun parseMotionSpec(rawText: String): ValidationResult<MotionSpec> {
        val jsonStr = extractJsonObject(rawText)
        val root = runCatching { JSONObject(jsonStr) }.getOrNull()
            ?: return ValidationResult.Invalid("Response is not a valid JSON object.")

        val elementsArr = root.optJSONArray("elements")
            ?: return ValidationResult.Invalid("Missing required 'elements' array.")
        if (elementsArr.length() == 0) {
            return ValidationResult.Invalid("'elements' array must contain at least 1 visual element.")
        }

        val width = evenClamp(root.optInt("width", 720), 320, 1080)
        val height = evenClamp(root.optInt("height", 720), 320, 1280)
        val fps = root.optInt("fps", 30).coerceIn(15, 60)
        val durationSec = clampFloat(root.optDouble("duration_sec", 4.0), 1.0f, 12.0f)

        val bgObj = root.optJSONObject("background")
        val bgStart = sanitizeHex(bgObj?.optString("start") ?: root.optString("bg_start"), "#121210")
        val bgEnd = sanitizeHex(bgObj?.optString("end") ?: root.optString("bg_end"), bgStart)
        val bgAngle = clampFloat(bgObj?.optDouble("angle_deg", 135.0) ?: 135.0, 0f, 360f)

        val elements = mutableListOf<MotionElement>()
        for (i in 0 until elementsArr.length().coerceAtMost(32)) {
            val el = elementsArr.optJSONObject(i) ?: continue
            val typeRaw = el.optString("type", "circle").trim().lowercase()
            val type = if (typeRaw in ALLOWED_SHAPES) typeRaw else "circle"
            val colorHex = sanitizeHex(el.optString("color"), "#FF5A36")
            val text = el.optString("text", "").take(80)
            val fontSize = clampFloat(el.optDouble("font_size", 56.0), 12f, 180f)
            val bold = el.optBoolean("bold", true)
            val cornerRadius = clampFloat(el.optDouble("corner_radius", 24.0), 0f, 200f)
            val strokeWidth = clampFloat(el.optDouble("stroke_width", 0.0), 0f, 24f)

            val kfArr = el.optJSONArray("keyframes")
            val keyframes = parseKeyframes(kfArr)
            elements.add(
                MotionElement(
                    type = type,
                    colorHex = colorHex,
                    text = text,
                    fontSize = fontSize,
                    bold = bold,
                    cornerRadius = cornerRadius,
                    strokeWidth = strokeWidth,
                    keyframes = keyframes
                )
            )
        }

        if (elements.isEmpty()) {
            return ValidationResult.Invalid("No valid visual elements found in 'elements'.")
        }

        val soundObj = root.optJSONObject("sound")
        val parsedSound = if (soundObj != null) {
            when (val r = parseSoundObject(soundObj, soundObj.toString(2))) {
                is ValidationResult.Valid -> r.value.copy(durationSec = durationSec)
                is ValidationResult.Invalid -> null
            }
        } else null

        val title = root.optString("title", "Zero Motion").trim().take(60).ifBlank { "Zero Motion" }
        return ValidationResult.Valid(
            MotionSpec(
                title = title,
                width = width,
                height = height,
                fps = fps,
                durationSec = durationSec,
                bgStartHex = bgStart,
                bgEndHex = bgEnd,
                bgAngleDeg = bgAngle,
                elements = elements,
                sound = parsedSound,
                rawJson = jsonStr
            )
        )
    }

    private fun parseKeyframes(arr: JSONArray?): List<MotionKeyframe> {
        if (arr == null || arr.length() == 0) {
            return listOf(
                MotionKeyframe(0f, 0.5f, 0.5f, 0.6f, 0f, 0f, 0.25f, 0.25f, "ease_out"),
                MotionKeyframe(0.3f, 0.5f, 0.5f, 1.0f, 0f, 1f, 0.25f, 0.25f, "ease_out"),
                MotionKeyframe(1f, 0.5f, 0.5f, 1.0f, 0f, 1f, 0.25f, 0.25f, "linear")
            )
        }
        val list = mutableListOf<MotionKeyframe>()
        for (i in 0 until arr.length().coerceAtMost(16)) {
            val k = arr.optJSONObject(i) ?: continue
            val t = clampFloat(k.optDouble("t", if (arr.length() == 1) 0.0 else i.toDouble() / (arr.length() - 1)), 0f, 1f)
            val x = clampFloat(k.optDouble("x", 0.5), -0.5f, 1.5f)
            val y = clampFloat(k.optDouble("y", 0.5), -0.5f, 1.5f)
            val scale = clampFloat(k.optDouble("scale", 1.0), 0.05f, 5.0f)
            val rot = clampFloat(k.optDouble("rotation_deg", 0.0), -720f, 720f)
            val alpha = clampFloat(k.optDouble("alpha", 1.0), 0f, 1f)
            val w = clampFloat(k.optDouble("width", 0.25), 0.01f, 1.5f)
            val h = clampFloat(k.optDouble("height", 0.25), 0.01f, 1.5f)
            val easingRaw = k.optString("easing", "ease_out").trim().lowercase()
            val easing = if (easingRaw in ALLOWED_EASINGS) easingRaw else "ease_out"
            list.add(MotionKeyframe(t, x, y, scale, rot, alpha, w, h, easing))
        }
        return list.sortedBy { it.t }.ifEmpty {
            listOf(MotionKeyframe(0f, 0.5f, 0.5f, 1f, 0f, 1f, 0.25f, 0.25f, "linear"))
        }
    }

    private fun clampFloat(v: Double, min: Float, max: Float): Float {
        if (v.isNaN() || v.isInfinite()) return min
        return v.toFloat().coerceIn(min, max)
    }

    private fun evenClamp(v: Int, min: Int, max: Int): Int {
        val c = v.coerceIn(min, max)
        return ((c / 2f).roundToInt() * 2).coerceIn(min, max)
    }

    private fun sanitizeHex(raw: String?, fallback: String): String {
        val s = raw?.trim().orEmpty()
        return if (Regex("^#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$").matches(s)) s else fallback
    }
}
