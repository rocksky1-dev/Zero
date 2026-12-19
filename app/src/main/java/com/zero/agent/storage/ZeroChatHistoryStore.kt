package com.zero.agent.storage

import android.content.Context
import com.zero.agent.model.ActionPill
import com.zero.agent.model.ChatAttachment
import com.zero.agent.model.ChatMessage
import com.zero.agent.model.TerminalRunLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New Chat",
    val updatedAt: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList()
)

class ZeroChatHistoryStore(context: Context) {
    private val file = File(context.filesDir, "zero_chat_history.json")

    fun loadSessions(): List<ChatSession> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val msgsArr = obj.optJSONArray("messages") ?: JSONArray()
                    val msgs = buildList {
                        for (j in 0 until msgsArr.length()) {
                            val m = msgsArr.getJSONObject(j)
                            val pillsArr = m.optJSONArray("actionPills") ?: JSONArray()
                            val pills = buildList {
                                for (k in 0 until pillsArr.length()) {
                                    val p = pillsArr.getJSONObject(k)
                                    add(ActionPill(p.optString("label"), p.optString("type", "action")))
                                }
                            }
                            val attArr = m.optJSONArray("attachments") ?: JSONArray()
                            val atts = buildList {
                                for (k in 0 until attArr.length()) {
                                    val a = attArr.getJSONObject(k)
                                    add(
                                        ChatAttachment(
                                            path = a.optString("path"),
                                            name = a.optString("name"),
                                            mimeType = a.optString("mimeType", "*/*"),
                                            sizeBytes = a.optLong("sizeBytes", 0L)
                                        )
                                    )
                                }
                            }
                            add(
                                ChatMessage(
                                    id = m.optLong("id", System.currentTimeMillis() + j),
                                    text = m.optString("text"),
                                    isUser = m.optBoolean("isUser", false),
                                    actionPills = pills,
                                    attachments = atts,
                                    terminalLogs = run {
                                        val tlArr = m.optJSONArray("terminalLogs") ?: JSONArray()
                                        buildList {
                                            for (k in 0 until tlArr.length()) {
                                                val t = tlArr.getJSONObject(k)
                                                add(TerminalRunLog(t.optString("command"), t.optString("output"), t.optInt("exitCode", 0)))
                                            }
                                        }
                                    },
                                    latencyMs = if (m.has("latencyMs") && !m.isNull("latencyMs")) m.optLong("latencyMs") else null,
                                    animateTyping = false
                                )
                            )
                        }
                    }
                    add(
                        ChatSession(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            title = obj.optString("title", "New Chat"),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                            messages = msgs
                        )
                    )
                }
            }.sortedByDescending { it.updatedAt }
        }.getOrElse { emptyList() }
    }

    fun saveSession(session: ChatSession) {
        val current = loadSessions().filterNot { it.id == session.id }.toMutableList()
        val hasUserMsg = session.messages.any { it.isUser }
        if (!hasUserMsg) return
        val autoTitle = if (session.title == "New Chat" || session.title.isBlank()) {
            val firstUser = session.messages.firstOrNull { it.isUser }?.text?.trim().orEmpty()
            if (firstUser.length > 42) firstUser.take(42) + "..." else firstUser.ifEmpty { "New Chat" }
        } else session.title
        current.add(0, session.copy(title = autoTitle, updatedAt = System.currentTimeMillis()))
        writeAll(current.take(60))
    }

    fun deleteSession(sessionId: String): List<ChatSession> {
        val next = loadSessions().filterNot { it.id == sessionId }
        writeAll(next)
        return next
    }

    fun clearAll() {
        runCatching { if (file.exists()) file.delete() }
    }

    private fun writeAll(sessions: List<ChatSession>) {
        val arr = JSONArray()
        sessions.forEach { s ->
            val msgsArr = JSONArray()
            s.messages.forEach { m ->
                val pillsArr = JSONArray()
                m.actionPills.forEach { p ->
                    pillsArr.put(JSONObject().put("label", p.label).put("type", p.type))
                }
                val attArr = JSONArray()
                m.attachments.forEach { a ->
                    attArr.put(
                        JSONObject()
                            .put("path", a.path)
                            .put("name", a.name)
                            .put("mimeType", a.mimeType)
                            .put("sizeBytes", a.sizeBytes)
                    )
                }
                val tlArr = JSONArray()
                m.terminalLogs.forEach { t ->
                    tlArr.put(
                        JSONObject()
                            .put("command", t.command)
                            .put("output", t.output)
                            .put("exitCode", t.exitCode)
                    )
                }
                val mObj = JSONObject()
                    .put("id", m.id)
                    .put("text", m.text)
                    .put("isUser", m.isUser)
                    .put("actionPills", pillsArr)
                    .put("attachments", attArr)
                    .put("terminalLogs", tlArr)
                if (m.latencyMs != null) mObj.put("latencyMs", m.latencyMs)
                msgsArr.put(mObj)
            }
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("title", s.title)
                    .put("updatedAt", s.updatedAt)
                    .put("messages", msgsArr)
            )
        }
        runCatching { file.writeText(arr.toString(), Charsets.UTF_8) }
    }
}
