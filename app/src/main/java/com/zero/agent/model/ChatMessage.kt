package com.zero.agent.model

data class ActionPill(
    val label: String,
    val type: String = "action"
)

data class ChatAttachment(
    val path: String,
    val name: String,
    val mimeType: String = "*/*",
    val sizeBytes: Long = 0L
)

data class TerminalRunLog(
    val command: String,
    val output: String,
    val exitCode: Int = 0
)

data class ThinkingState(
    val isActive: Boolean = false,
    val headline: String = "Thinking...",
    val detail: String = "Planning your request...",
    val pills: List<ActionPill> = emptyList()
)

data class ChatMessage(
    val id: Long = System.currentTimeMillis(),
    val text: String,
    val isUser: Boolean,
    val actionPills: List<ActionPill> = emptyList(),
    val attachments: List<ChatAttachment> = emptyList(),
    val terminalLogs: List<TerminalRunLog> = emptyList(),
    val latencyMs: Long? = null,
    val animateTyping: Boolean = false
)
