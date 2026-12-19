package com.zero.agent.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.zero.agent.overlay.ZeroOverlayState

/**
 * Beep-free silent SpeechRecognizer controller that temporarily requests
 * exclusive transient audio focus so background media (e.g. YouTube) pauses
 * while the user speaks, streams live normalized mic amplitude to the notch
 * waveform, retries once on ERROR_RECOGNIZER_BUSY, and restores streams cleanly.
 */
object ZeroVoiceController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeRecognizer: SpeechRecognizer? = null
    private var activeFocusRequest: AudioFocusRequest? = null
    private var activeAudioManager: AudioManager? = null
    private val mutedStreams = mutableListOf<Int>()
    @Volatile
    private var isStarting = false

    private val beepStreams = intArrayOf(
        AudioManager.STREAM_SYSTEM,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_MUSIC
    )

    fun startSilentListening(
        context: Context,
        onStart: () -> Unit,
        onResult: (String) -> Unit,
        onError: () -> Unit,
        allowBusyRetry: Boolean = true,
        passiveMode: Boolean = false
    ) {
        val appCtx = context.applicationContext
        mainHandler.post {
            stopInternal()
            isStarting = true

            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            activeAudioManager = am

            // In passive wake-word standby, do NOT steal audio focus or mute music (keeps mic alive & fast).
            if (!passiveMode) {
                requestTransientFocus(am)
                muteBeepStreams(am)
            }

            if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
                isStarting = false
                cleanupAudio(am)
                onError()
                return@post
            }
            val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appCtx) }.getOrNull()
            if (recognizer == null) {
                isStarting = false
                cleanupAudio(am)
                onError()
                return@post
            }
            activeRecognizer = recognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appCtx.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 400L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
            }

            val safetyRestore = Runnable { restoreBeepStreams(am) }
            mainHandler.postDelayed(safetyRestore, 2200L)

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isStarting = false
                    ZeroOverlayState.updateAudioLevel(0f)
                    onStart()
                    mainHandler.postDelayed({ restoreBeepStreams(am) }, 450L)
                }

                override fun onResults(results: Bundle?) {
                    isStarting = false
                    mainHandler.removeCallbacks(safetyRestore)
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    stopInternal()
                    if (text.isNotEmpty()) onResult(text) else onError()
                }

                override fun onError(error: Int) {
                    isStarting = false
                    mainHandler.removeCallbacks(safetyRestore)
                    stopInternal()
                    if (allowBusyRetry && error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                        mainHandler.postDelayed({
                            startSilentListening(
                                context = appCtx,
                                onStart = onStart,
                                onResult = onResult,
                                onError = onError,
                                allowBusyRetry = false,
                                passiveMode = passiveMode
                            )
                        }, 180L)
                    } else {
                        onError()
                    }
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    // Android reports roughly -2 dB (silence) to ~10 dB (loud speech).
                    val normalized = ((rmsdB - 0.5f) / 8.5f).coerceIn(0f, 1f)
                    ZeroOverlayState.updateAudioLevel(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    mainHandler.removeCallbacks(safetyRestore)
                    ZeroOverlayState.updateAudioLevel(0f)
                    restoreBeepStreams(am)
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            runCatching { recognizer.startListening(intent) }.onFailure {
                isStarting = false
                mainHandler.removeCallbacks(safetyRestore)
                stopInternal()
                onError()
            }
        }
    }

    fun stop() {
        mainHandler.post {
            isStarting = false
            stopInternal()
        }
    }

    private fun stopInternal() {
        ZeroOverlayState.updateAudioLevel(0f)
        runCatching { activeRecognizer?.cancel() }
        runCatching { activeRecognizer?.destroy() }
        activeRecognizer = null
        cleanupAudio(activeAudioManager)
    }

    private fun requestTransientFocus(am: AudioManager?) {
        am ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                activeFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        }
    }

    private fun abandonTransientFocus(am: AudioManager?) {
        am ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
    }

    private fun muteBeepStreams(am: AudioManager?) {
        am ?: return
        mutedStreams.clear()
        beepStreams.forEach { stream ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (!am.isStreamMute(stream)) {
                        am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                        mutedStreams.add(stream)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    am.setStreamMute(stream, true)
                    mutedStreams.add(stream)
                }
            }
        }
    }

    private fun restoreBeepStreams(am: AudioManager?) {
        am ?: return
        if (mutedStreams.isEmpty()) return
        val copy = mutedStreams.toList()
        mutedStreams.clear()
        copy.forEach { stream ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                } else {
                    @Suppress("DEPRECATION")
                    am.setStreamMute(stream, false)
                }
            }
        }
    }

    private fun cleanupAudio(am: AudioManager?) {
        restoreBeepStreams(am)
        abandonTransientFocus(am)
    }
}
