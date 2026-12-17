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
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zero.agent.MainActivity
import com.zero.agent.R
import com.zero.agent.voice.ZeroVoiceController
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

        fun stop(context: Context) {
            context.stopService(Intent(context, ZeroFloatingService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var pillView: DynamicIslandPillView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isServiceListening = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundWithNotification("Zero Dynamic Island active")
        attachNotchOverlay()

        // Service owns Auto-Pilot microphone listening so it survives Home / YouTube switches!
        ZeroOverlayState.onAutoListenRequested = {
            mainHandler.post { triggerMicListening() }
        }

        scope.launch {
            ZeroOverlayState.status.collectLatest { status ->
                pillView?.updateStatus(status)
                updateNotification(if (status.isActive) status.text else "Zero ready on notch")
            }
        }
        scope.launch {
            ZeroOverlayState.audioLevel.collectLatest { level ->
                pillView?.updateAudioLevel(level)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always refresh foreground service type on Android 14+ in case RECORD_AUDIO was just granted!
        startForegroundWithNotification(
            if (isServiceListening) "Listening..." else "Zero Dynamic Island active"
        )
        when (intent?.action) {
            ACTION_STOP_TASK -> {
                isServiceListening = false
                ZeroVoiceController.stop()
                ZeroOverlayState.requestStop()
            }
            ACTION_HIDE_OVERLAY -> {
                isServiceListening = false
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
                // Slight delay ensures FGS microphone type upgrade is committed before SpeechRecognizer opens mic.
                mainHandler.postDelayed({ triggerMicListening() }, 180L)
            }
        }
        return START_STICKY
    }

    private fun triggerMicListening() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            isServiceListening = false
            ZeroOverlayState.setIdle()
            return
        }
        if (isServiceListening) return
        // Ensure Android 14+ knows this service currently holds microphone foreground type.
        startForegroundWithNotification("Listening...")
        isServiceListening = true
        ZeroOverlayState.setListening()

        ZeroVoiceController.startSilentListening(
            context = this,
            onStart = {
                isServiceListening = true
                ZeroOverlayState.setListening()
            },
            onResult = { spoken ->
                isServiceListening = false
                ZeroOverlayState.setActing("Thinking…")
                ZeroOverlayState.emitSpokenCommand(spoken)
            },
            onError = {
                isServiceListening = false
                ZeroOverlayState.setIdle()
            }
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        ZeroOverlayState.onAutoListenRequested = null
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
            (260 * density).toInt(),
            (96 * density).toInt(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (8 * density).toInt()
        }

        val view = DynamicIslandPillView(
            context = this,
            onStopClick = {
                isServiceListening = false
                ZeroVoiceController.stop()
                ZeroOverlayState.requestStop()
            },
            onOpenAppClick = {
                val launch = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
            },
            onDismissClick = {
                isServiceListening = false
                ZeroVoiceController.stop()
                getSharedPreferences("zero_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("overlay_enabled", false).apply()
                stopSelf()
            }
        )

        // Allow subtle drag to reposition if user holds & moves the notch pill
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
                        params.y = (startY + dy).coerceAtLeast((4 * density).toInt())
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

        layoutParams = params
        pillView = view
        runCatching { windowManager?.addView(view, params) }
    }

    private fun detachOverlay() {
        pillView?.let { v ->
            v.releaseResources()
            runCatching { windowManager?.removeView(v) }
        }
        pillView = null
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
