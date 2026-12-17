package com.zero.agent.studio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure native Android Canvas + MediaCodec (H.264/AVC + AAC) + MediaMuxer -> MP4.
 * Zero Python, zero FFmpeg, zero external dependencies.
 */
object MotionMp4Renderer {

    private const val VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val AUDIO_MIME = MediaFormat.MIMETYPE_AUDIO_AAC
    private const val TIMEOUT_US = 10_000L

    suspend fun renderToMp4(
        spec: MotionSpec,
        outFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.Default) {
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val width = spec.width
        val height = spec.height
        val fps = spec.fps
        val totalFrames = (spec.durationSec * fps).toInt().coerceAtLeast(15)
        val hasAudio = spec.sound != null

        // Pre-synthesize PCM audio cues on-device before opening MediaCodec
        val pcmAudio: ShortArray? = if (hasAudio) {
            onProgress(0.05f, "Synthesizing audio cues…")
            PcmWavRenderer.synthesizePcmShorts(spec.sound!!) { p ->
                onProgress(0.05f + p * 0.15f, "Synthesizing audio cues…")
            }
        } else null

        var videoEncoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var videoDone = false
        var audioDone = pcmAudio == null

        val videoBufferInfo = MediaCodec.BufferInfo()
        val audioBufferInfo = MediaCodec.BufferInfo()

        try {
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            // Configure H.264 video encoder with InputSurface
            val videoFormat = MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps / 8).coerceIn(1_200_000, 6_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            videoEncoder = MediaCodec.createEncoderByType(VIDEO_MIME).apply {
                configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = createInputSurface()
                start()
            }

            // Configure AAC audio encoder if sound cues are present
            val sampleRate = spec.sound?.sampleRate ?: 44100
            if (pcmAudio != null) {
                val audioFormat = MediaFormat.createAudioFormat(AUDIO_MIME, sampleRate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                audioEncoder = MediaCodec.createEncoderByType(AUDIO_MIME).apply {
                    configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
            }

            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val surface = inputSurface ?: error("Failed to create encoder input surface.")

            fun tryStartMuxer() {
                if (!muxerStarted && videoTrackIndex >= 0 && (pcmAudio == null || audioTrackIndex >= 0)) {
                    muxer.start()
                    muxerStarted = true
                }
            }

            fun drainVideo(endOfStream: Boolean) {
                val enc = videoEncoder ?: return
                if (endOfStream) enc.signalEndOfInputStream()
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(videoBufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (videoTrackIndex < 0) {
                                videoTrackIndex = muxer.addTrack(enc.outputFormat)
                                tryStartMuxer()
                            }
                        }
                        outIdx >= 0 -> {
                            val encoded = enc.getOutputBuffer(outIdx)
                            if (encoded != null && (videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && videoBufferInfo.size > 0 && muxerStarted) {
                                encoded.position(videoBufferInfo.offset)
                                encoded.limit(videoBufferInfo.offset + videoBufferInfo.size)
                                muxer.writeSampleData(videoTrackIndex, encoded, videoBufferInfo)
                            }
                            enc.releaseOutputBuffer(outIdx, false)
                            if ((videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                videoDone = true
                                break
                            }
                        }
                    }
                }
            }

            fun encodeAudioAll() {
                val enc = audioEncoder ?: return
                val pcm = pcmAudio ?: return
                var sampleOffset = 0
                val chunkSamples = 1024
                var inputEosSent = false

                while (!audioDone) {
                    coroutineContext.ensureActive()
                    if (!inputEosSent) {
                        val inIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf: ByteBuffer = enc.getInputBuffer(inIdx) ?: continue
                            inBuf.clear()
                            inBuf.order(ByteOrder.LITTLE_ENDIAN)
                            val ptsUs = (sampleOffset * 1_000_000L) / sampleRate
                            if (sampleOffset >= pcm.size) {
                                enc.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEosSent = true
                            } else {
                                val count = minOf(chunkSamples, pcm.size - sampleOffset, inBuf.remaining() / 2)
                                for (i in 0 until count) {
                                    inBuf.putShort(pcm[sampleOffset + i])
                                }
                                enc.queueInputBuffer(inIdx, 0, count * 2, ptsUs, 0)
                                sampleOffset += count
                            }
                        }
                    }

                    val outIdx = enc.dequeueOutputBuffer(audioBufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            // Keep looping until EOS
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (audioTrackIndex < 0) {
                                audioTrackIndex = muxer.addTrack(enc.outputFormat)
                                tryStartMuxer()
                            }
                        }
                        outIdx >= 0 -> {
                            val encoded = enc.getOutputBuffer(outIdx)
                            if (encoded != null && (audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && audioBufferInfo.size > 0 && muxerStarted) {
                                encoded.position(audioBufferInfo.offset)
                                encoded.limit(audioBufferInfo.offset + audioBufferInfo.size)
                                muxer.writeSampleData(audioTrackIndex, encoded, audioBufferInfo)
                            }
                            enc.releaseOutputBuffer(outIdx, false)
                            if ((audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                audioDone = true
                            }
                        }
                    }
                }
            }

            // First emit at least one video frame so video track format is added early,
            // then encode frames and drain cleanly.
            val bgStartColor = parseColorSafe(spec.bgStartHex, Color.parseColor("#141412"))
            val bgEndColor = parseColorSafe(spec.bgEndHex, bgStartColor)
            val rad = spec.bgAngleDeg * (PI / 180.0)
            val dx = (cos(rad) * width * 0.5).toFloat()
            val dy = (sin(rad) * height * 0.5).toFloat()
            val bgShader = LinearGradient(
                width * 0.5f - dx, height * 0.5f - dy,
                width * 0.5f + dx, height * 0.5f + dy,
                bgStartColor, bgEndColor, Shader.TileMode.CLAMP
            )

            for (frameIdx in 0 until totalFrames) {
                coroutineContext.ensureActive()
                val t = if (totalFrames > 1) frameIdx.toFloat() / (totalFrames - 1) else 0f
                val canvas: Canvas = surface.lockCanvas(null)
                try {
                    drawFrame(canvas, spec, width, height, t, bgShader, paint)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drainVideo(endOfStream = false)

                val p = 0.20f + ((frameIdx + 1).toFloat() / totalFrames) * 0.65f
                onProgress(p, "Rendering frame ${frameIdx + 1}/$totalFrames…")
            }

            // Signal end of video frames so video track finalizes
            drainVideo(endOfStream = true)

            if (pcmAudio != null) {
                onProgress(0.88f, "Muxing synthesized AAC audio…")
                encodeAudioAll()
            }
            onProgress(1.0f, "MP4 ready")
            outFile
        } finally {
            runCatching { videoEncoder?.stop() }
            runCatching { videoEncoder?.release() }
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
        }
    }

    private fun drawFrame(
        canvas: Canvas,
        spec: MotionSpec,
        width: Int,
        height: Int,
        t: Float,
        bgShader: LinearGradient,
        paint: Paint
    ) {
        paint.reset()
        paint.isAntiAlias = true
        paint.shader = bgShader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        val minDim = minOf(width, height).toFloat()

        for (el in spec.elements) {
            val state = interpolateKeyframes(el.keyframes, t)
            if (state.alpha <= 0.005f) continue

            val cx = state.x * width
            val cy = state.y * height
            val color = parseColorSafe(el.colorHex, Color.parseColor("#FF5A36"))
            val alphaInt = (state.alpha.coerceIn(0f, 1f) * 255).toInt()

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(state.rotationDeg)
            canvas.scale(state.scale, state.scale)

            paint.reset()
            paint.isAntiAlias = true
            paint.color = color
            paint.alpha = alphaInt
            if (el.strokeWidth > 0f && el.type != "text") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = el.strokeWidth
                paint.strokeCap = Paint.Cap.ROUND
            } else {
                paint.style = Paint.Style.FILL
            }

            val ew = state.width * minDim
            val eh = state.height * minDim

            when (el.type) {
                "circle" -> {
                    canvas.drawCircle(0f, 0f, ew * 0.5f, paint)
                }
                "rect" -> {
                    canvas.drawRect(-ew * 0.5f, -eh * 0.5f, ew * 0.5f, eh * 0.5f, paint)
                }
                "rounded_rect" -> {
                    val rect = RectF(-ew * 0.5f, -eh * 0.5f, ew * 0.5f, eh * 0.5f)
                    canvas.drawRoundRect(rect, el.cornerRadius, el.cornerRadius, paint)
                }
                "line" -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = if (el.strokeWidth > 0f) el.strokeWidth else 6f
                    paint.strokeCap = Paint.Cap.ROUND
                    canvas.drawLine(-ew * 0.5f, 0f, ew * 0.5f, 0f, paint)
                }
                "star" -> {
                    val path = buildStarPath(outerR = ew * 0.5f, innerR = ew * 0.22f, points = 5)
                    canvas.drawPath(path, paint)
                }
                "text" -> {
                    paint.style = Paint.Style.FILL
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = el.fontSize
                    paint.typeface = if (el.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    val fm = paint.fontMetrics
                    val baseline = -(fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(el.text, 0f, baseline, paint)
                }
            }
            canvas.restore()
        }
    }

    private fun buildStarPath(outerR: Float, innerR: Float, points: Int): Path {
        val path = Path()
        val total = points * 2
        for (i in 0 until total) {
            val angle = (-PI / 2.0) + (i * PI / points)
            val r = if (i % 2 == 0) outerR else innerR
            val x = (cos(angle) * r).toFloat()
            val y = (sin(angle) * r).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private fun interpolateKeyframes(keyframes: List<MotionKeyframe>, t: Float): MotionKeyframe {
        if (keyframes.isEmpty()) {
            return MotionKeyframe(0f, 0.5f, 0.5f, 1f, 0f, 1f, 0.25f, 0.25f, "linear")
        }
        if (t <= keyframes.first().t) return keyframes.first()
        if (t >= keyframes.last().t) return keyframes.last()

        var a = keyframes.first()
        var b = keyframes.last()
        for (i in 0 until keyframes.size - 1) {
            if (t >= keyframes[i].t && t <= keyframes[i + 1].t) {
                a = keyframes[i]
                b = keyframes[i + 1]
                break
            }
        }
        val span = (b.t - a.t).coerceAtLeast(0.0001f)
        val rawFrac = ((t - a.t) / span).coerceIn(0f, 1f)
        val f = applyEasing(rawFrac, a.easing)

        return MotionKeyframe(
            t = t,
            x = lerp(a.x, b.x, f),
            y = lerp(a.y, b.y, f),
            scale = lerp(a.scale, b.scale, f),
            rotationDeg = lerp(a.rotationDeg, b.rotationDeg, f),
            alpha = lerp(a.alpha, b.alpha, f).coerceIn(0f, 1f),
            width = lerp(a.width, b.width, f),
            height = lerp(a.height, b.height, f),
            easing = a.easing
        )
    }

    private fun applyEasing(x: Float, easing: String): Float {
        return when (easing) {
            "ease_in" -> x * x
            "ease_out" -> 1f - (1f - x) * (1f - x)
            "ease_in_out" -> if (x < 0.5f) 2f * x * x else 1f - ((-2f * x + 2f) * (-2f * x + 2f)) / 2f
            "overshoot" -> {
                val c1 = 1.70158f
                val c3 = c1 + 1f
                1f + c3 * ((x - 1f) * (x - 1f) * (x - 1f)) + c1 * ((x - 1f) * (x - 1f))
            }
            else -> x
        }
    }

    private fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f

    private fun parseColorSafe(hex: String, fallback: Int): Int =
        runCatching { Color.parseColor(hex) }.getOrDefault(fallback)
}
