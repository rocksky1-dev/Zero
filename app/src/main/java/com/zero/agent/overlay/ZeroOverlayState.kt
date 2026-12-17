package com.zero.agent.overlay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class OverlayStatus(
    val text: String = "Zero",
    val isActive: Boolean = false,
    val isListening: Boolean = false
)

object ZeroOverlayState {
    private val _status = MutableStateFlow(OverlayStatus())
    val status = _status.asStateFlow()

    @Volatile
    var onStopRequested: (() -> Unit)? = null
    @Volatile
    var onAutoListenRequested: (() -> Unit)? = null

    fun requestAutoListen() {
        setListening()
        onAutoListenRequested?.invoke()
    }

    fun setIdle() {
        _status.value = OverlayStatus(text = "Zero", isActive = false, isListening = false)
    }

    fun setListening() {
        _status.value = OverlayStatus(text = "Listening...", isActive = true, isListening = true)
    }

    fun setActing(headline: String) {
        val compact = if (headline.length > 22) headline.take(20) + "…" else headline
        _status.value = OverlayStatus(text = compact, isActive = true, isListening = false)
    }

    fun requestStop() {
        onStopRequested?.invoke()
        setIdle()
    }
}
