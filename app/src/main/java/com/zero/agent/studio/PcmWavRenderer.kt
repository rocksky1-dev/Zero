package com.zero.agent.studio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Pure native Kotlin PCM synthesizer -> 16-bit mono 44.1kHz RIFF WAV.
 * Zero Python, zero FFmpeg, zero external dependencies.
 */
object PcmWavRenderer {

    suspend fun synthesizePcmShorts(
        spec: SoundSpec,
        onProgress: (Float) -> Unit = {}
    ): ShortArray = withContext(Dispatchers.Default) {
        val sr = spec.sampleRate
        val totalSamples = (spec.durationSec * sr).toInt().coerceIn(sr / 5, sr * 15)
        val mix = FloatArray(totalSamples)
        val rng = Random(42)

        val noteCount = spec.notes.size.coerceAtLeast(1)
        spec.notes.forEachIndexed { idx, note ->
            coroutineContext.ensureActive()
            val startIdx = (note.startSec * sr).toInt().coerceIn(0, totalSamples - 1)
            val bodySamples = (note.durationSec * sr).toInt().coerceAtLeast(1)
            val relSamples = (note.releaseSec * sr).toInt().coerceAtLeast(1)
            val noteTotal = (bodySamples + relSamples).coerceAtMost(totalSamples - startIdx)

            val attackSamples = (note.attackSec * sr).toInt().coerceAtLeast(1)
            val decaySamples = (note.decaySec * sr).toInt().coerceAtLeast(1)
            val harmonics = if (note.harmonics.isEmpty()) listOf(1.0f) else note.harmonics
            val harmonicWeightSum = harmonics.sum().coerceAtLeast(0.001f)

            var phase = 0.0
            for (s in 0 until noteTotal) {
                if ((s and 2047) == 0) coroutineContext.ensureActive()
                val frac = if (bodySamples > 1) (s.toFloat() / bodySamples).coerceIn(0f, 1f) else 0f
                val instFreq = note.freqHz + (note.endFreqHz - note.freqHz) * frac
                phase += (2.0 * PI * instFreq) / sr

                val env = computeAdsr(
                    sampleIndex = s,
                    bodySamples = bodySamples,
                    attackSamples = attackSamples,
                    decaySamples = decaySamples,
                    sustain = note.sustain,
                    releaseSamples = relSamples
                )

                var sampleVal = 0.0f
                if (note.waveform == "noise") {
                    sampleVal = rng.nextFloat() * 2f - 1f
                } else {
                    for (h in harmonics.indices) {
                        val amp = harmonics[h]
                        if (amp <= 0.0001f) continue
                        val harmonicPhase = phase * (h + 1)
                        sampleVal += osc(note.waveform, harmonicPhase) * amp
                    }
                    sampleVal /= harmonicWeightSum
                }

                mix[startIdx + s] += sampleVal * env * note.gain
            }
            onProgress(((idx + 1).toFloat() / noteCount) * 0.75f)
        }

        // Apply feedback echo/delay if requested
        if (spec.echoDelayMs > 0 && spec.echoMix > 0.001f) {
            coroutineContext.ensureActive()
            val delaySamples = ((spec.echoDelayMs / 1000f) * sr).toInt().coerceIn(1, totalSamples)
            val delayBuf = FloatArray(totalSamples)
            val fb = spec.echoFeedback.coerceIn(0f, 0.7f)
            val wet = spec.echoMix.coerceIn(0f, 0.6f)
            for (i in 0 until totalSamples) {
                val delayed = if (i >= delaySamples) delayBuf[i - delaySamples] else 0f
                val out = mix[i] + delayed * wet
                delayBuf[i] = mix[i] + delayed * fb
                mix[i] = out
            }
        }
        onProgress(0.88f)

        // Normalize / soft-limit to prevent clipping
        var peak = 0.0001f
        for (v in mix) {
            val av = abs(v)
            if (av > peak) peak = av
        }
        val normScale = if (peak > 0.95f) (0.95f / peak) * spec.volume else spec.volume
        val pcm = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val limited = tanh((mix[i] * normScale).toDouble()).toFloat()
            pcm[i] = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        onProgress(1.0f)
        pcm
    }

    suspend fun renderToWavFile(
        spec: SoundSpec,
        outFile: File,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val pcm = synthesizePcmShorts(spec, onProgress)
        outFile.parentFile?.mkdirs()
        writeWav(outFile, pcm, spec.sampleRate)
        outFile
    }

    private fun computeAdsr(
        sampleIndex: Int,
        bodySamples: Int,
        attackSamples: Int,
        decaySamples: Int,
        sustain: Float,
        releaseSamples: Int
    ): Float {
        if (sampleIndex >= bodySamples) {
            val rIdx = sampleIndex - bodySamples
            return (1f - (rIdx.toFloat() / max(1, releaseSamples))).coerceIn(0f, 1f) * sustain
        }
        return when {
            sampleIndex < attackSamples -> sampleIndex.toFloat() / attackSamples
            sampleIndex < attackSamples + decaySamples -> {
                val dFrac = (sampleIndex - attackSamples).toFloat() / decaySamples
                1f - (1f - sustain) * dFrac
            }
            else -> sustain
        }
    }

    private fun osc(waveform: String, phase: Double): Float {
        val wrapped = ((phase % (2.0 * PI)) + 2.0 * PI) % (2.0 * PI)
        val norm = wrapped / (2.0 * PI) // 0..1
        return when (waveform) {
            "square" -> if (norm < 0.5) 1f else -1f
            "triangle" -> (1.0 - 4.0 * abs(norm - 0.5)).toFloat()
            "sawtooth" -> (2.0 * norm - 1.0).toFloat()
            else -> sin(wrapped).toFloat()
        }
    }

    private fun writeWav(outFile: File, pcm: ShortArray, sampleRate: Int) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = pcm.size * 2
        val chunkSize = 36 + dataSize

        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
            bos.write("RIFF".toByteArray(Charsets.US_ASCII))
            bos.write(intLE(chunkSize))
            bos.write("WAVE".toByteArray(Charsets.US_ASCII))
            bos.write("fmt ".toByteArray(Charsets.US_ASCII))
            bos.write(intLE(16)) // PCM subchunk size
            bos.write(shortLE(1)) // AudioFormat = 1 (PCM)
            bos.write(shortLE(channels.toShort()))
            bos.write(intLE(sampleRate))
            bos.write(intLE(byteRate))
            bos.write(shortLE((channels * bitsPerSample / 8).toShort()))
            bos.write(shortLE(bitsPerSample.toShort()))
            bos.write("data".toByteArray(Charsets.US_ASCII))
            bos.write(intLE(dataSize))

            val buffer = ByteArray(dataSize)
            var offset = 0
            for (sample in pcm) {
                buffer[offset++] = (sample.toInt() and 0xFF).toByte()
                buffer[offset++] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }
            bos.write(buffer)
            bos.flush()
        }
    }

    private fun intLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte()
    )

    private fun shortLE(v: Short): ByteArray = byteArrayOf(
        (v.toInt() and 0xFF).toByte(),
        ((v.toInt() shr 8) and 0xFF).toByte()
    )
}
