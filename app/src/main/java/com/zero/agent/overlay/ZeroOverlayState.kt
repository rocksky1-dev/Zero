package com.zero.agent.overlay

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class OverlayStatus(
    val text: String = "Zero",
    val isActive: Boolean = false,
    val isListening: Boolean = false,
    val isAccessibilityOff: Boolean = false
)

object ZeroOverlayState {
    private val _status = MutableStateFlow(OverlayStatus())
    val status = _status.asStateFlow()

    // Normalized real-time microphone RMS amplitude (0f..1f) while listening.
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel = _audioLevel.asStateFlow()

    // Spoken commands captured by ZeroFloatingService's mic listener.
    private val _spokenCommands = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val spokenCommands = _spokenCommands.asSharedFlow()

    private val _autoPilotOff = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val autoPilotOff = _autoPilotOff.asSharedFlow()

    fun notifyAutoPilotOff() {
        _autoPilotOff.tryEmit(Unit)
    }

    @Volatile
    var onStopRequested: (() -> Unit)? = null

    @Volatile
    var onAutoListenRequested: (() -> Unit)? = null

    fun emitSpokenCommand(text: String) {
        if (text.isNotBlank()) {
            _spokenCommands.tryEmit(text.trim())
        }
    }

    fun requestAutoListen() {
        setListening()
        onAutoListenRequested?.invoke()
    }

    fun updateAudioLevel(level: Float) {
        _audioLevel.value = level.coerceIn(0f, 1f)
    }

    fun setIdle() {
        _audioLevel.value = 0f
        _status.value = OverlayStatus(text = "Zero", isActive = false, isListening = false)
    }

    fun setListening() {
        _audioLevel.value = 0f
        _status.value = OverlayStatus(text = "Listening...", isActive = true, isListening = true)
    }

    fun setActing(headline: String) {
        _audioLevel.value = 0f
        val cleaned = headline
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .split(" ")
            .take(3)
            .joinToString(" ")
        val compact = when {
            cleaned.isBlank() -> "Working…"
            cleaned.length > 20 -> cleaned.take(18).trimEnd() + "…"
            else -> cleaned
        }
        _status.value = OverlayStatus(text = compact, isActive = true, isListening = false)
    }

    fun setAccessibilityOff() {
        _audioLevel.value = 0f
        _status.value = OverlayStatus(
            text = "Enable Access",
            isActive = true,
            isListening = false,
            isAccessibilityOff = true
        )
    }

    fun requestStop() {
        _audioLevel.value = 0f
        onStopRequested?.invoke()
        setIdle()
    }
}
