package com.zero.agent.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class CallsToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "dial_number" -> {
                    val num = args.optString("number").trim()
                    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$num")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened dialer with $num.")
                }

                "place_call" -> {
                    val num = args.optString("number").trim()
                    if (hasPerm(Manifest.permission.CALL_PHONE)) {
                        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$num")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        ok().put("calling", num)
                    } else {
                        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$num")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        ok().put("message", "CALL_PHONE permission not granted; opened dialer instead.")
                    }
                }

                "call_log" -> {
                    if (!hasPerm(Manifest.permission.READ_CALL_LOG)) {
                        return@runCatching err("READ_CALL_LOG permission not granted.")
                    }
                    val limit = args.optInt("limit", 10).coerceIn(1, 50)
                    val arr = JSONArray()
                    context.contentResolver.query(
                        CallLog.Calls.CONTENT_URI,
                        arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION),
                        null, null, "${CallLog.Calls.DATE} DESC"
                    )?.use { c ->
                        while (c.moveToNext() && arr.length() < limit) {
                            arr.put(JSONObject().apply {
                                put("name", c.getString(0) ?: "Unknown")
                                put("number", c.getString(1) ?: "")
                                put("duration_sec", c.getLong(3))
                            })
                        }
                    }
                    ok().put("calls", arr)
                }

                "end_call" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasPerm(Manifest.permission.ANSWER_PHONE_CALLS)) {
                        val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                        @Suppress("DEPRECATION")
                        val ended = tm.endCall()
                        ok().put("ended", ended)
                    } else {
                        err("Ending calls requires Android 9+ and ANSWER_PHONE_CALLS permission.")
                    }
                }

                "set_speaker", "mute_call" -> {
                    err("'$toolName' is restricted by Android unless Zero is set as the default Phone/Dialer app (ROLE_DIALER).")
                }

                else -> err("Unknown call tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Call action failed.") }
    }

    private fun hasPerm(perm: String) =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
