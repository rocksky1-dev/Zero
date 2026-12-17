package com.zero.agent.tools

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.WallpaperManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import com.zero.agent.accessibility.ZeroAccessibilityService
import com.zero.agent.agent.SafetyGuard
import com.zero.agent.device.ZeroNotificationListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "battery_status" -> {
                    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
                    val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
                    val healthCode = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
                    val pluggedCode = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                    val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
                    val health = when (healthCode) {
                        BatteryManager.BATTERY_HEALTH_GOOD -> "good"
                        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
                        BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
                        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
                        BatteryManager.BATTERY_HEALTH_COLD -> "cold"
                        else -> "unknown"
                    }
                    val plugged = when (pluggedCode) {
                        BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                        BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                        else -> "unplugged"
                    }
                    ok().put("percent", pct)
                        .put("charging", charging)
                        .put("plugged", plugged)
                        .put("temperature_c", if (tempTenths >= 0) tempTenths / 10.0 else -1.0)
                        .put("voltage_mv", voltageMv)
                        .put("health", health)
                }

                "system_diagnostics" -> {
                    val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val tempTenths = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                    val batPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    val mem = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(mem)
                    val ramTotalMb = mem.totalMem / (1024L * 1024L)
                    val ramFreeMb = mem.availMem / (1024L * 1024L)
                    val ramUsedMb = (ramTotalMb - ramFreeMb).coerceAtLeast(0L)

                    val stat = StatFs(Environment.getDataDirectory().path)
                    val storageTotalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
                    val storageFreeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)

                    val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                        when (pm.currentThermalStatus) {
                            PowerManager.THERMAL_STATUS_NONE -> "normal"
                            PowerManager.THERMAL_STATUS_LIGHT -> "light"
                            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                            else -> "unknown"
                        }
                    } else "unavailable"

                    ok().put("manufacturer", Build.MANUFACTURER)
                        .put("model", Build.MODEL)
                        .put("android_version", Build.VERSION.RELEASE)
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("cpu_abis", Build.SUPPORTED_ABIS.joinToString(", "))
                        .put("battery_percent", batPct)
                        .put("battery_temp_c", if (tempTenths >= 0) tempTenths / 10.0 else -1.0)
                        .put("charging", charging)
                        .put("thermal_status", thermalStatus)
                        .put("ram_total_mb", ramTotalMb)
                        .put("ram_used_mb", ramUsedMb)
                        .put("ram_free_mb", ramFreeMb)
                        .put("ram_low_memory", mem.lowMemory)
                        .put("storage_total_gb", String.format("%.2f", storageTotalGb))
                        .put("storage_free_gb", String.format("%.2f", storageFreeGb))
                        .put("uptime_minutes", SystemClock.elapsedRealtime() / 60000L)
                }

                "get_app_full_details" -> {
                    val query = args.optString("app_name", args.optString("package_name")).trim()
                    if (query.isEmpty()) return@runCatching err("app_name or package_name is required.")
                    val pm = context.packageManager
                    val flags = PackageManager.GET_PERMISSIONS
                    val resolvedPkg = resolvePackageName(pm, query)
                        ?: return@runCatching err("No installed app found matching '$query'.")
                    val pi = pm.getPackageInfo(resolvedPkg, flags)
                    val ai = pi.applicationInfo
                    val label = ai?.let { pm.getApplicationLabel(it).toString() } ?: resolvedPkg
                    val apkFile = ai?.sourceDir?.let { File(it) }
                    val apkSizeMb = if (apkFile != null && apkFile.exists()) apkFile.length() / (1024.0 * 1024.0) else 0.0
                    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                    val launcher = pm.getLaunchIntentForPackage(resolvedPkg)?.component?.className ?: ""
                    val permsArr = JSONArray()
                    pi.requestedPermissions?.take(80)?.forEach { permsArr.put(it) }
                    val isSys = ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
                    ok().put("app_name", label)
                        .put("package_name", resolvedPkg)
                        .put("version_name", pi.versionName ?: "")
                        .put("version_code", vCode)
                        .put("target_sdk", ai?.targetSdkVersion ?: -1)
                        .put("min_sdk", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) ai?.minSdkVersion ?: -1 else -1)
                        .put("enabled", ai?.enabled ?: true)
                        .put("is_system_app", isSys)
                        .put("apk_size_mb", String.format("%.2f", apkSizeMb))
                        .put("install_time", fmt.format(Date(pi.firstInstallTime)))
                        .put("update_time", fmt.format(Date(pi.lastUpdateTime)))
                        .put("data_dir", ai?.dataDir ?: "")
                        .put("launcher_activity", launcher)
                        .put("permissions_count", pi.requestedPermissions?.size ?: 0)
                        .put("permissions", permsArr)
                }

                "open_app_settings" -> {
                    val query = args.optString("package_name", args.optString("app_name")).trim()
                    if (query.isEmpty()) return@runCatching err("package_name or app_name is required.")
                    val pkg = resolvePackageName(context.packageManager, query)
                        ?: return@runCatching err("No installed app found matching '$query'.")
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("package_name", pkg).put("message", "Opened app settings for $pkg.")
                }

                "open_camera" -> {
                    val mode = args.optString("mode", "photo").lowercase()
                    val front = args.optBoolean("front", false)
                    val action = if (mode == "video") MediaStore.INTENT_ACTION_VIDEO_CAMERA
                    else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
                    val intent = Intent(action).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (front) {
                            putExtra("android.intent.extras.CAMERA_FACING", 1)
                            putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                            putExtra("camerafacing", "front")
                        }
                    }
                    context.startActivity(intent)
                    ok().put("mode", mode).put("front", front).put("message", "Opened camera.")
                }

                "camera_click" -> {
                    val service = ZeroAccessibilityService.instance
                        ?: return@runCatching err("Accessibility service is not connected. Enable Zero Accessibility to press the shutter button.")
                    val snap = service.captureScreenTree(maxNodes = 120)
                    val shutterKeywords = listOf("shutter", "take photo", "take picture", "capture", "record", "shoot", "click photo")
                    var targetNodeId: String? = null
                    val lines = snap.treeText.lines()
                    for (line in lines) {
                        val low = line.lowercase()
                        if (shutterKeywords.any { low.contains(it) }) {
                            val match = Regex("\\[(n\\d+)\\]").find(line)
                            if (match != null) {
                                targetNodeId = match.groupValues[1]
                                break
                            }
                        }
                    }
                    if (targetNodeId != null && service.tap(targetNodeId, null, null)) {
                        ok().put("method", "shutter_node").put("node_id", targetNodeId).put("message", "Shutter clicked!")
                    } else {
                        val dm = context.resources.displayMetrics
                        val cx = dm.widthPixels * 0.5f
                        val cy = dm.heightPixels * 0.85f
                        val tapped = service.tapAt(cx, cy)
                        ok().put("method", "fallback_center_bottom")
                            .put("tapped", tapped)
                            .put("x", cx.toInt())
                            .put("y", cy.toInt())
                            .put("message", if (tapped) "Shutter tapped at bottom center." else "Tap failed.")
                    }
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

    private fun resolvePackageName(pm: PackageManager, query: String): String? {
        runCatching { pm.getPackageInfo(query, 0); return query }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val exact = apps.firstOrNull { it.loadLabel(pm).toString().equals(query, ignoreCase = true) }
        if (exact != null) return exact.activityInfo.packageName
        val partial = apps.firstOrNull { it.loadLabel(pm).toString().contains(query, ignoreCase = true) }
        return partial?.activityInfo?.packageName
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
