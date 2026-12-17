package com.zero.agent.device

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

class ZeroNotificationListener : NotificationListenerService() {

    private data class CachedNotif(
        val key: String,
        val pkg: String,
        val title: String,
        val text: String,
        val postTimeMs: Long
    )

    companion object {
        var instance: ZeroNotificationListener? = null
            private set

        private val otpRegex = Regex("\\b\\d{4,8}\\b")
        private val recentBuffer = CopyOnWriteArrayList<CachedNotif>()
        private const val MAX_CACHED = 60

        private fun redactSensitive(raw: String): String {
            val lower = raw.lowercase()
            val isLikelyCode = lower.contains("otp") ||
                lower.contains("verification") ||
                lower.contains("code") ||
                lower.contains("pin") ||
                lower.contains("cvv")
            return if (isLikelyCode) otpRegex.replace(raw, "[REDACTED]") else raw
        }

        private fun matchesFilter(pkg: String, title: String, filter: String): Boolean {
            val f = filter.trim().lowercase()
            if (f.isBlank() || f == "all" || f == "any") return true
            val p = pkg.lowercase()
            val t = title.lowercase()
            return when {
                f.contains("whatsapp") || f == "wa" -> p.contains("whatsapp")
                f.contains("gmail") || f == "mail" || f == "email" -> p.contains("android.gm") || p.contains("mail")
                f.contains("telegram") || f == "tg" -> p.contains("telegram")
                f.contains("insta") -> p.contains("instagram")
                f.contains("sms") || f == "message" -> p.contains("messaging") || p.contains("mms") || p.contains("sms")
                else -> p.contains(f) || t.contains(f)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        // Seed recent buffer with currently active notifications.
        runCatching {
            activeNotifications?.forEach { record(it) }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        record(sbn)
    }

    private fun record(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val rawText = if (!bigText.isNullOrBlank()) bigText else shortText
        if (title.isBlank() && rawText.isBlank()) return

        val entry = CachedNotif(
            key = sbn.key,
            pkg = sbn.packageName.orEmpty(),
            title = title,
            text = redactSensitive(rawText),
            postTimeMs = sbn.postTime
        )
        recentBuffer.add(0, entry)
        while (recentBuffer.size > MAX_CACHED) {
            recentBuffer.removeAt(recentBuffer.size - 1)
        }
    }

    fun getActiveNotificationsSummary(limit: Int = 15): JSONArray {
        return getRecentByApp(appFilter = "", limit = limit)
    }

    fun getRecentByApp(appFilter: String, limit: Int = 15): JSONArray {
        val arr = JSONArray()
        val seenKeys = mutableSetOf<String>()

        // Prefer live active notifications first (most up-to-date text)
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        for (sbn in active) {
            if (arr.length() >= limit) break
            val extras = sbn.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val rawText = if (!bigText.isNullOrBlank()) bigText else shortText
            if (!matchesFilter(sbn.packageName.orEmpty(), title, appFilter)) continue
            if (title.isBlank() && rawText.isBlank()) continue
            seenKeys.add(sbn.key)
            arr.put(JSONObject().apply {
                put("key", sbn.key)
                put("package", sbn.packageName)
                put("title", title)
                put("text", redactSensitive(rawText))
                put("time_ms", sbn.postTime)
                put("source", "active")
            })
        }

        // Fill remaining slots from recent cached notifications
        for (c in recentBuffer) {
            if (arr.length() >= limit) break
            if (c.key in seenKeys) continue
            if (!matchesFilter(c.pkg, c.title, appFilter)) continue
            arr.put(JSONObject().apply {
                put("key", c.key)
                put("package", c.pkg)
                put("title", c.title)
                put("text", c.text)
                put("time_ms", c.postTimeMs)
                put("source", "cached")
            })
        }
        return arr
    }

    fun dismissByKey(key: String): Boolean {
        return runCatching {
            cancelNotification(key)
            true
        }.getOrDefault(false)
    }
}
