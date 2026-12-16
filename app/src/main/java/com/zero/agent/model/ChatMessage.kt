package com.zero.agent.model

import java.util.concurrent.atomic.AtomicLong

private val nextMessageId = AtomicLong()

data class ActionStep(
    val label: String,
    val done: Boolean = false,
    val active: Boolean = false
)

data class ChatMessage(
    val id: Long = nextMessageId.getAndIncrement(),
    val text: String,
    val isUser: Boolean,
    val steps: List<ActionStep> = emptyList(),
    val latencyMs: Long? = null
)
