package com.zero.agent.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class MessagingToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "find_contact" -> {
                    if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
                        return@runCatching err("READ_CONTACTS permission not granted.")
                    }
                    val query = args.optString("query").lowercase()
                    val arr = JSONArray()
                    context.contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                        ),
                        null, null, null
                    )?.use { c ->
                        while (c.moveToNext() && arr.length() < 20) {
                            val id = c.getString(0) ?: ""
                            val name = c.getString(1) ?: ""
                            val num = c.getString(2) ?: ""
                            if (name.lowercase().contains(query) || num.contains(query)) {
                                arr.put(JSONObject().put("id", id).put("name", name).put("phone", num))
                            }
                        }
                    }
                    ok().put("contacts", arr)
                }

                "add_contact" -> {
                    val intent = Intent(Intent.ACTION_INSERT).apply {
                        type = ContactsContract.RawContacts.CONTENT_TYPE
                        putExtra(ContactsContract.Intents.Insert.NAME, args.optString("name"))
                        putExtra(ContactsContract.Intents.Insert.PHONE, args.optString("phone"))
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Contacts editor to save contact.")
                }

                "edit_contact" -> {
                    val id = args.optString("contact_id")
                    val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, id)
                    val intent = Intent(Intent.ACTION_EDIT, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened contact editor.")
                }

                "delete_contact" -> {
                    val id = args.optString("contact_id")
                    val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, id)
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened contact for manual deletion (Android requires WRITE_CONTACTS + user confirmation).")
                }

                "search_messages", "read_messages" -> {
                    if (!hasPerm(Manifest.permission.READ_SMS)) {
                        return@runCatching err("READ_SMS permission not granted.")
                    }
                    val query = args.optString("query", "").lowercase()
                    val limit = args.optInt("limit", 15).coerceIn(1, 50)
                    val arr = JSONArray()
                    context.contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                        null, null, "${Telephony.Sms.DATE} DESC"
                    )?.use { c ->
                        while (c.moveToNext() && arr.length() < limit) {
                            val addr = c.getString(0) ?: ""
                            val body = c.getString(1) ?: ""
                            if (query.isEmpty() || body.lowercase().contains(query) || addr.contains(query)) {
                                arr.put(JSONObject().put("from", addr).put("body", body))
                            }
                        }
                    }
                    ok().put("messages", arr)
                }

                "compose_sms" -> {
                    val num = args.optString("number")
                    val text = args.optString("text")
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$num")).apply {
                        putExtra("sms_body", text)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened SMS composer pre-filled for $num.")
                }

                "send_sms" -> {
                    val num = args.optString("number")
                    val text = args.optString("text")
                    if (hasPerm(Manifest.permission.SEND_SMS)) {
                        @Suppress("DEPRECATION")
                        SmsManager.getDefault().sendTextMessage(num, null, text, null, null)
                        ok().put("sent", true).put("to", num)
                    } else {
                        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$num")).apply {
                            putExtra("sms_body", text)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        ok().put("sent", false).put("message", "SEND_SMS not granted; opened SMS composer instead.")
                    }
                }

                "send_whatsapp" -> {
                    val phone = args.optString("phone").replace(Regex("[^0-9+]"), "")
                    val text = URLEncoder.encode(args.optString("text"), "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$phone?text=$text")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened WhatsApp chat with pre-filled text. Tap Send (or use screen tool after verifying).")
                }

                "send_telegram" -> {
                    val content = args.optString("username_or_text")
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        setPackage("org.telegram.messenger")
                        putExtra(Intent.EXTRA_TEXT, content)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Telegram share sheet.")
                }

                else -> err("Unknown messaging tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Messaging action failed.") }
    }

    private fun hasPerm(perm: String) =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
