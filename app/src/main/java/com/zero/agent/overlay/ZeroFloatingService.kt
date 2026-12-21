package com.zero.agent.overlay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zero.agent.MainActivity
import com.zero.agent.R
import com.zero.agent.accessibility.ZeroAccessibilityService
import com.zero.agent.voice.ZeroVoiceController
import com.zero.agent.tv.ZeroTvConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ZeroFloatingService : Service() {

    companion object {
        const val CHANNEL_ID = "zero_dynamic_island_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP_TASK = "com.zero.agent.STOP_TASK"
        const val ACTION_HIDE_OVERLAY = "com.zero.agent.HIDE_OVERLAY"
        const val ACTION_REFRESH_FGS_TYPE = "com.zero.agent.REFRESH_FGS_TYPE"
        const val ACTION_START_AUTO_LISTEN = "com.zero.agent.START_AUTO_LISTEN"
        const val ACTION_STOP_AUTOPILOT = "com.zero.agent.STOP_AUTOPILOT"

        @Volatile
        var isAttached: Boolean = false
            private set

        private val WAKE_REGEX = Regex("(?i)\\b(zero|ziro)\\b[,.:!?\\s]*")
        private const val ARMED_WINDOW_MS = 10_000L

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, ZeroFloatingService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun refreshForegroundType(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, ZeroFloatingService::class.java).apply {
                action = ACTION_REFRESH_FGS_TYPE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startAndListen(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, ZeroFloatingService::class.java).apply {
                action = ACTION_START_AUTO_LISTEN
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopAutoPilot(context: Context) {
            val intent = Intent(context, ZeroFloatingService::class.java).apply {
                action = ACTION_STOP_AUTOPILOT
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ZeroFloatingService::class.java))
        }
    }

    private sealed class WakeResult {
        data object Ignored : WakeResult()
        data object ArmedOnly : WakeResult()
        data class Command(val text: String) : WakeResult()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var pillView: DynamicIslandPillView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    @Volatile
    private var autoPilotLoopActive = false
    @Volatile
    private var isServiceListening = false
    @Volatile
    private var armedUntilMs = 0L

    private val nextListenRunnable = Runnable {
        if (autoPilotLoopActive) {
            startWakeWordCycle()
        }
    }

    private val micWatchdogRunnable = Runnable {
        if (autoPilotLoopActive && isServiceListening) {
            isServiceListening = false
            ZeroVoiceController.stop()
            scheduleNextWakeCycle(150L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundWithNotification("Zero ready on notch")
        attachNotchOverlay()

        // Service owns continuous Auto-Pilot wake-word listening so it survives Home / YouTube switches.
        ZeroOverlayState.onAutoListenRequested = {
            mainHandler.post {
                if (autoPilotLoopActive) {
                    scheduleNextWakeCycle(350L)
                }
            }
        }

        scope.launch {
            ZeroOverlayState.status.collectLatest { status ->
                val isTvMode = ZeroTvConfig.getRole(this@ZeroFloatingService) == "tv"
                pillView?.updateStatus(status)
                val pvVis = pillView
                val lpVis = layoutParams
                if (pvVis != null) {
                    if (isTvMode) {
                        val showOnTv = status.isActive && !status.isAccessibilityOff
                        pvVis.alpha = if (showOnTv) 1f else 0f
                        pvVis.visibility = if (showOnTv) View.VISIBLE else View.INVISIBLE
                        if (showOnTv) {
                            pvVis.requestLayout()
                            pvVis.invalidate()
                            if (lpVis != null) runCatching { windowManager?.updateViewLayout(pvVis, lpVis) }
                        }
                    } else {
                        pvVis.alpha = 1f
                        pvVis.visibility = View.VISIBLE
                    }
                }
                val keepAwake = status.isActive && !status.isListening && !status.isAccessibilityOff
                val pv = pillView
                val lp = layoutParams
                if (pv != null && lp != null) {
                    val hasFlag = (lp.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
                    if (keepAwake != hasFlag) {
                        lp.flags = if (keepAwake) {
                            lp.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        } else {
                            lp.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                        }
                        runCatching { windowManager?.updateViewLayout(pv, lp) }
                    }
                }
                updateNotification(if (status.isActive) status.text else if (autoPilotLoopActive) "Mic on — say \"Zero\"" else "Zero ready on notch")
            }
        }
        scope.launch {
            ZeroOverlayState.audioLevel.collectLatest { level ->
                pillView?.updateAudioLevel(level)
            }
        }
        // Live monitor: if Accessibility turns off while Zero/Auto-Pilot is running, alert immediately on the notch.
        scope.launch {
            ZeroAccessibilityService.isConnected.collectLatest { connected ->
                val isTvMode = ZeroTvConfig.getRole(this@ZeroFloatingService) == "tv"
                if (!connected && !isTvMode) {
                    ZeroOverlayState.setAccessibilityOff()
                } else if (connected && ZeroOverlayState.status.value.isAccessibilityOff) {
                    ZeroOverlayState.setIdle()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (pillView == null && Settings.canDrawOverlays(this)) {
            attachNotchOverlay()
        }
        startForegroundWithNotification(
            when {
                isServiceListening && isWakeArmed() -> "Listening..."
                autoPilotLoopActive -> "Mic on — say \"Zero\""
                else -> "Zero ready on notch"
            }
        )
        when (intent?.action) {
            ACTION_STOP_TASK -> {
                armedUntilMs = 0L
                isServiceListening = false
                mainHandler.removeCallbacks(nextListenRunnable)
                ZeroVoiceController.stop()
                ZeroOverlayState.requestStop()
                if (autoPilotLoopActive) {
                    // Keep mic alive in passive wake-word standby after cancelling current task.
                    scheduleNextWakeCycle(700L)
                }
            }
            ACTION_STOP_AUTOPILOT -> {
                autoPilotLoopActive = false
                armedUntilMs = 0L
                isServiceListening = false
                mainHandler.removeCallbacks(nextListenRunnable)
                ZeroVoiceController.stop()
                ZeroOverlayState.setIdle()
            }
            ACTION_HIDE_OVERLAY -> {
                autoPilotLoopActive = false
                armedUntilMs = 0L
                isServiceListening = false
                mainHandler.removeCallbacks(nextListenRunnable)
                ZeroVoiceController.stop()
                getSharedPreferences("zero_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("overlay_enabled", false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_FGS_TYPE -> {
                // FGS type already refreshed above.
            }
            ACTION_START_AUTO_LISTEN -> {
                autoPilotLoopActive = true
                // Start in standby right away (user can say "Zero <command>" anytime).
                armedUntilMs = 0L
                scheduleNextWakeCycle(220L)
            }
        }
        return START_STICKY
    }

    private fun isWakeArmed(): Boolean = System.currentTimeMillis() < armedUntilMs

    private fun scheduleNextWakeCycle(delayMs: Long) {
        mainHandler.removeCallbacks(nextListenRunnable)
        if (!autoPilotLoopActive) return
        mainHandler.postDelayed(nextListenRunnable, delayMs)
    }

    private fun startWakeWordCycle() {
        if (!autoPilotLoopActive) return
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            autoPilotLoopActive = false
            isServiceListening = false
            ZeroOverlayState.setIdle()
            return
        }
        if (isServiceListening) return

        // Don't interrupt an active thinking/acting step with the mic loop.
        val cur = ZeroOverlayState.status.value
        if (cur.isActive && !cur.isListening && !cur.isAccessibilityOff) {
            scheduleNextWakeCycle(800L)
            return
        }

        startForegroundWithNotification(
            if (isWakeArmed()) "Listening..." else "Mic on — say \"Zero\""
        )
        isServiceListening = true

        mainHandler.removeCallbacks(micWatchdogRunnable)
        mainHandler.postDelayed(micWatchdogRunnable, 12_000L)

        ZeroVoiceController.startSilentListening(
            context = this,
            passiveMode = !isWakeArmed(),
            onStart = {
                isServiceListening = true
                if (isWakeArmed()) {
                    ZeroOverlayState.setListening()
                }
            },
            onResult = { spoken ->
                mainHandler.removeCallbacks(micWatchdogRunnable)
                isServiceListening = false
                when (val wake = parseWakeCommand(spoken)) {
                    is WakeResult.Command -> {
                        armedUntilMs = 0L
                        ZeroOverlayState.setActing("Thinking…")
                        ZeroOverlayState.emitSpokenCommand(wake.text)
                        // Resume passive standby after task settles.
                        scheduleNextWakeCycle(350L)
                    }
                    is WakeResult.ArmedOnly -> {
                        armedUntilMs = System.currentTimeMillis() + ARMED_WINDOW_MS
                        ZeroOverlayState.setListening()
                        scheduleNextWakeCycle(80L)
                    }
                    is WakeResult.Ignored -> {
                        // Ignore speech without "Zero" wake word and keep mic running silently.
                        if (!isWakeArmed() && !ZeroOverlayState.status.value.isAccessibilityOff) {
                            ZeroOverlayState.setIdle()
                        }
                        scheduleNextWakeCycle(80L)
                    }
                }
            },
            onError = {
                mainHandler.removeCallbacks(micWatchdogRunnable)
                isServiceListening = false
                if (!isWakeArmed() && !ZeroOverlayState.status.value.isAccessibilityOff) {
                    ZeroOverlayState.setIdle()
                }
                // Fast auto-restart so the Auto-Pilot microphone stays alive.
                if (autoPilotLoopActive) {
                    scheduleNextWakeCycle(180L)
                }
            }
        )
    }

    private fun parseWakeCommand(spoken: String): WakeResult {
        val trimmed = spoken.trim()
        if (trimmed.isEmpty()) return WakeResult.Ignored

        val match = WAKE_REGEX.find(trimmed)
        if (match != null) {
            val afterWake = trimmed.substring(match.range.last + 1).trim()
            return if (afterWake.isNotEmpty()) {
                WakeResult.Command(afterWake)
            } else {
                WakeResult.ArmedOnly
            }
        }

        // If user just said "Zero" alone in the previous turn, accept the follow-up command immediately.
        if (isWakeArmed()) {
            return WakeResult.Command(trimmed)
        }

        return WakeResult.Ignored
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        autoPilotLoopActive = false
        armedUntilMs = 0L
        ZeroOverlayState.onAutoListenRequested = null
        mainHandler.removeCallbacks(nextListenRunnable)
        mainHandler.removeCallbacks(micWatchdogRunnable)
        isServiceListening = false
        ZeroVoiceController.stop()
        scope.cancel()
        ZeroCursorOverlay.hide()
        detachOverlay()
    }

    private fun attachNotchOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        if (pillView != null) return

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            (208 * density).toInt(),
            (80 * density).toInt(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            val isTvMode = ZeroTvConfig.getRole(this@ZeroFloatingService) == "tv"
            y = if (isTvMode) (14 * density).toInt() else (34 * density).toInt()
        }

        val view = DynamicIslandPillView(
            context = this,
            onOffClick = {
                autoPilotLoopActive = false
                armedUntilMs = 0L
                isServiceListening = false
                mainHandler.removeCallbacks(nextListenRunnable)
                ZeroVoiceController.stop()
                ZeroOverlayState.requestStop()
                ZeroOverlayState.notifyAutoPilotOff()
                getSharedPreferences("zero_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("overlay_enabled", false).apply()
                stopSelf()
            },
            onOpenAppClick = {
                val launch = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
            },
            onAccessibilityClick = {
                val accIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(accIntent)
            }
        )

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var dragged = false
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragged = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) {
                        dragged = true
                        params.x = startX + dx
                        params.y = (startY + dy).coerceAtLeast((24 * density).toInt())
                        windowManager?.updateViewLayout(v, params)
                        true
                    } else false
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) v.performClick()
                    dragged
                }
                else -> false
            }
        }

        if (ZeroTvConfig.getRole(this) == "tv") {
            val st = ZeroOverlayState.status.value
            val showNow = st.isActive && !st.isAccessibilityOff
            view.alpha = if (showNow) 1f else 0f
            view.visibility = if (showNow) View.VISIBLE else View.INVISIBLE
        }
        layoutParams = params
        pillView = view
        val added = runCatching { windowManager?.addView(view, params); true }.getOrDefault(false)
        isAttached = added
    }

    private fun detachOverlay() {
        pillView?.let { v ->
            v.releaseResources()
            runCatching { windowManager?.removeView(v) }
        }
        pillView = null
        isAttached = false
    }

    private fun startForegroundWithNotification(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val fgType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            runCatching { startForeground(NOTIFICATION_ID, notif, fgType) }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notif) }
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ZeroFloatingService::class.java).apply { action = ACTION_STOP_TASK },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.zero_logo_transparent)
            .setContentTitle("Zero")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Zero Dynamic Island",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Zero's Dynamic Island floating notch pill active"
                setShowBadge(false)
            }
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }
}
