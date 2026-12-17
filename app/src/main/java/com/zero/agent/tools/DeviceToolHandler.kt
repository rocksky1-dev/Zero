package com.zero.agent.tools

import android.app.NotificationManager
import android.app.WallpaperManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import com.zero.agent.agent.SafetyGuard
import com.zero.agent.device.ZeroNotificationListener
import org.json.JSONObject
import java.io.File

class DeviceToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "battery_status" -> {
                    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                    val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
                    ok().put("percent", pct).put("charging", charging)
                }

                "network_status" -> {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    val net = cm.activeNetwork
                    val caps = if (net != null) cm.getNetworkCapabilities(net) else null
                    val type = when {
                        caps == null -> "offline"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                        else -> "connected"
                    }
                    ok().put("connected", caps != null).put("type", type)
                }

                "device_info" -> {
                    val dm = context.resources.displayMetrics
                    ok().put("manufacturer", Build.MANUFACTURER)
                        .put("model", Build.MODEL)
                        .put("android_version", Build.VERSION.RELEASE)
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("resolution", "${dm.widthPixels}x${dm.heightPixels}")
                }

                "set_volume" -> {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val stream = when (args.optString("stream", "media").lowercase()) {
                        "ring" -> AudioManager.STREAM_RING
                        "alarm" -> AudioManager.STREAM_ALARM
                        else -> AudioManager.STREAM_MUSIC
                    }
                    val pct = args.optInt("percent", 50).coerceIn(0, 100)
                    val max = am.getStreamMaxVolume(stream)
                    val target = (max * pct) / 100
                    am.setStreamVolume(stream, target, 0)
                    ok().put("stream", args.optString("stream", "media")).put("percent", pct)
                }

                "set_brightness" -> {
                    val intent = Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Display settings (system brightness requires WRITE_SETTINGS permission).")
                }

                "toggle_flashlight" -> {
                    val enabled = args.optBoolean("enabled", true)
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val camId = cm.cameraIdList.firstOrNull() ?: return@runCatching err("No camera torch found.")
                    cm.setTorchMode(camId, enabled)
                    ok().put("flashlight", enabled)
                }

                "toggle_dnd" -> {
                    val enabled = args.optBoolean("enabled", true)
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (!nm.isNotificationPolicyAccessGranted) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        return@runCatching err("DND requires Notification Policy Access. Opened settings.")
                    }
                    nm.setInterruptionFilter(
                        if (enabled) NotificationManager.INTERRUPTION_FILTER_NONE
                        else NotificationManager.INTERRUPTION_FILTER_ALL
                    )
                    ok().put("dnd", enabled)
                }

                "open_wifi_settings" -> {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    ok().put("message", "Opened Wi-Fi settings.")
                }

                "open_bluetooth_settings" -> {
                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    ok().put("message", "Opened Bluetooth settings.")
                }

                "set_wallpaper" -> {
                    val f = File(args.optString("image_path"))
                    if (!f.exists()) return@runCatching err("Image not found: ${f.absolutePath}")
                    val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return@runCatching err("Could not decode image.")
                    WallpaperManager.getInstance(context).setBitmap(bmp)
                    bmp.recycle()
                    ok().put("message", "Wallpaper updated from ${f.name}.")
                }

                "read_notifications" -> {
                    val listener = ZeroNotificationListener.instance
                        ?: return@runCatching err("Notification access not enabled. Enable Zero in Settings -> Notification Access.")
                    val notifs = listener.getActiveNotificationsSummary()
                    ok().put("notifications", SafetyGuard.wrapUntrustedData("notifications", notifs.toString()))
                }

                "dismiss_notification" -> {
                    val listener = ZeroNotificationListener.instance
                        ?: return@runCatching err("Notification access not enabled.")
                    ok().put("dismissed", listener.dismissByKey(args.optString("key")))
                }

                "reply_notification" -> {
                    err("Inline notification reply requires PendingIntent RemoteInput from the active notification; open the app directly or use read_screen + type_text.")
                }

                "get_clipboard" -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    ok().put("clipboard", SafetyGuard.wrapUntrustedData("clipboard", text))
                }

                "set_clipboard" -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = args.optString("text")
                    cm.setPrimaryClip(ClipData.newPlainText("Zero", text))
                    ok().put("copied", true)
                }

                else -> err("Unknown device tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Device action failed.") }
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
