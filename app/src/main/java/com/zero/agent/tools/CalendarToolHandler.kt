package com.zero.agent.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class CalendarToolHandler(private val context: Context) {

    private val prefs = context.getSharedPreferences("zero_local_planner", Context.MODE_PRIVATE)

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "set_alarm" -> {
                    val hour = args.optInt("hour", 7)
                    val minute = args.optInt("minute", 0)
                    val label = args.optString("label", "Zero Alarm")
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Requested alarm for %02d:%02d (%s).".format(hour, minute, label))
                }

                "set_timer" -> {
                    val seconds = args.optInt("seconds", 60)
                    val label = args.optString("label", "Zero Timer")
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Requested timer for ${seconds}s ($label).")
                }

                "list_events" -> {
                    if (!hasPerm(Manifest.permission.READ_CALENDAR)) {
                        return@runCatching err("READ_CALENDAR permission not granted.")
                    }
                    val days = args.optInt("days", 7).coerceIn(1, 30)
                    val now = System.currentTimeMillis()
                    val end = now + days * 86_400_000L
                    val arr = JSONArray()
                    context.contentResolver.query(
                        CalendarContract.Events.CONTENT_URI,
                        arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART),
                        "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?",
                        arrayOf(now.toString(), end.toString()),
                        "${CalendarContract.Events.DTSTART} ASC"
                    )?.use { c ->
                        while (c.moveToNext() && arr.length() < 25) {
                            arr.put(JSONObject().apply {
                                put("id", c.getString(0))
                                put("title", c.getString(1) ?: "")
                                put("start_ms", c.getLong(2))
                            })
                        }
                    }
                    ok().put("events", arr)
                }

                "create_event" -> {
                    val title = args.optString("title")
                    val startMs = runCatching { Instant.parse(args.optString("start_iso")).toEpochMilli() }.getOrDefault(System.currentTimeMillis() + 3_600_000L)
                    val endMs = runCatching { Instant.parse(args.optString("end_iso")).toEpochMilli() }.getOrDefault(startMs + 3_600_000L)
                    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
                        putExtra(CalendarContract.Events.TITLE, title)
                        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Calendar event creator for '$title'.")
                }

                "update_event", "delete_event" -> {
                    val id = args.optString("event_id")
                    val uri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(id).build()
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened event $id in Calendar app.")
                }

                "set_reminder" -> {
                    val arr = getList("reminders")
                    val item = JSONObject().put("id", "rem_${System.currentTimeMillis()}")
                        .put("title", args.optString("title"))
                        .put("time_iso", args.optString("time_iso"))
                    arr.put(item)
                    saveList("reminders", arr)
                    ok().put("saved", item)
                }

                "add_note" -> {
                    val arr = getList("notes")
                    val item = JSONObject().put("id", "note_${System.currentTimeMillis()}")
                        .put("title", args.optString("title"))
                        .put("body", args.optString("body"))
                    arr.put(item)
                    saveList("notes", arr)
                    ok().put("saved", item)
                }

                "search_notes" -> {
                    val q = args.optString("query").lowercase()
                    val arr = getList("notes")
                    val hits = JSONArray()
                    for (i in 0 until arr.length()) {
                        val n = arr.getJSONObject(i)
                        if (n.optString("title").lowercase().contains(q) || n.optString("body").lowercase().contains(q)) {
                            hits.put(n)
                        }
                    }
                    ok().put("notes", hits)
                }

                "add_todo" -> {
                    val arr = getList("todos")
                    val item = JSONObject().put("id", "todo_${System.currentTimeMillis()}")
                        .put("title", args.optString("title"))
                        .put("done", false)
                    arr.put(item)
                    saveList("todos", arr)
                    ok().put("saved", item)
                }

                "complete_todo" -> {
                    val targetId = args.optString("todo_id")
                    val arr = getList("todos")
                    var found = false
                    for (i in 0 until arr.length()) {
                        val t = arr.getJSONObject(i)
                        if (t.optString("id") == targetId) {
                            t.put("done", true)
                            found = true
                        }
                    }
                    saveList("todos", arr)
                    ok().put("completed", found).put("todo_id", targetId)
                }

                else -> err("Unknown calendar tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Calendar action failed.") }
    }

    private fun getList(key: String): JSONArray =
        runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())

    private fun saveList(key: String, arr: JSONArray) {
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private fun hasPerm(perm: String) =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
