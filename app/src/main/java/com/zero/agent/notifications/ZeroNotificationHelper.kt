package com.zero.agent.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.zero.agent.MainActivity
import com.zero.agent.R

object ZeroNotificationHelper {

    private const val LEGACY_CHANNEL_ID = "zero_task_complete_channel"
    private const val CHANNEL_BASE = "zero_task_complete_channel_v"
    private const val PREFS_NAME = "zero_prefs"
    private const val PREF_SOUND_URI = "custom_notif_sound_uri"
    private const val PREF_CHANNEL_VER = "notif_channel_version"
    private fun channelId(context: Context): String {
        val ver = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(PREF_CHANNEL_VER, 2)
        return "$CHANNEL_BASE$ver"
    }
    private const val CHANNEL_NAME = "Zero Task Updates"
    private const val CORAL_ORANGE = 0xFFFF5A36.toInt()
    private var notifIdCounter = 2000

    /**
     * Updated by MainActivity lifecycle (onStart/onStop) so task-completion
     * notifications only trigger when the user has minimized/left Zero or
     * locked the screen (Gemini-style behavior).
     */
    @Volatile
    var isAppInForeground: Boolean = false

    private fun soundUri(context: Context): Uri {
        val custom = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_SOUND_URI, null)
        return if (!custom.isNullOrBlank()) Uri.parse(custom)
        else Uri.parse("android.resource://${context.packageName}/${R.raw.zero_task_complete}")
    }

    fun setCustomSoundUri(context: Context, uri: Uri) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oldVer = prefs.getInt(PREF_CHANNEL_VER, 2)
        val newVer = oldVer + 1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.deleteNotificationChannel("$CHANNEL_BASE$oldVer") }
        }
        prefs.edit()
            .putString(PREF_SOUND_URI, uri.toString())
            .putInt(PREF_CHANNEL_VER, newVer)
            .apply()
        ensureChannel(context)
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Remove older channel without custom sound so devices pick up the new audio.
            runCatching {
                if (nm.getNotificationChannel(LEGACY_CHANNEL_ID) != null) {
                    nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
                }
            }
            if (nm.getNotificationChannel(channelId(context)) == null) {
                val audioAttrs = AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .build()

                val channel = NotificationChannel(
                    channelId(context),
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Shows sleek completion alerts when Zero finishes an automated task"
                    enableLights(true)
                    lightColor = Color.parseColor("#FF5A36")
                    setSound(soundUri(context), audioAttrs)
                    setShowBadge(true)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    fun showTaskCompleteNotification(
        context: Context,
        title: String,
        summary: String,
        latencyMs: Long? = null
    ) {
        // Gemini-style: never pop a notification while the user is viewing Zero.
        if (isAppInForeground) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)

        val openIntent = PendingIntent.getActivity(
            context,
            notifIdCounter,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val largeIcon = runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.zero_logo_transparent)
        }.getOrNull()

        val timeNote = latencyMs?.let { ms ->
            val sec = ms / 1000f
            if (sec >= 1f) String.format(" • Done in %.1fs", sec) else " • Done in ${ms}ms"
        }.orEmpty()

        val cleanBody = summary.trim().ifBlank { "Your task is finished." }
        val previewLine = if (cleanBody.length > 90) cleanBody.take(88) + "…" else cleanBody

        val builder = NotificationCompat.Builder(context, channelId(context))
            .setSmallIcon(R.drawable.zero_logo_transparent)
            .setLargeIcon(largeIcon)
            .setColor(CORAL_ORANGE)
            .setColorized(false)
            .setContentTitle(title)
            .setContentText(previewLine)
            .setSubText("Auto-Pilot$timeNote")
            .setSound(soundUri(context))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(title)
                    .bigText(cleanBody)
                    .setSummaryText("Zero • Task Complete$timeNote")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "View", openIntent)

        runCatching {
            NotificationManagerCompat.from(context).notify(notifIdCounter++, builder.build())
        }
    }
}
