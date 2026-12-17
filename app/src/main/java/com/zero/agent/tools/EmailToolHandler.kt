package com.zero.agent.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject

class EmailToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "draft_email", "send_email" -> {
                    val to = args.optString("to")
                    val subject = args.optString("subject")
                    val body = args.optString("body")
                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:$to")
                        putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                        putExtra(Intent.EXTRA_SUBJECT, subject)
                        putExtra(Intent.EXTRA_TEXT, body)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened email composer pre-filled for '$to'. Android apps cannot silently send email without OAuth/IMAP.")
                }

                "search_email", "read_email", "summarize_inbox", "reply_email",
                "forward_email", "archive_email", "label_email", "delete_email", "get_attachment" -> {
                    JSONObject().apply {
                        put("ok", false)
                        put("android_limitation", true)
                        put("error", "Android has no system-wide email database. To run '$toolName', open Gmail with open_app('Gmail') and use read_screen + tap.")
                    }
                }

                else -> err("Unknown email tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Email action failed.") }
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
