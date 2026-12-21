package com.zero.agent.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.zero.agent.R
import com.zero.agent.overlay.ZeroFloatingService

class ZeroTvNodeService : Service() {

    companion object {
        private const val CHANNEL_ID = "zero_tv_node"
        private const val NOTIF_ID = 4401

        fun start(context: Context) {
            val intent = Intent(context, ZeroTvNodeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            ZeroFloatingService.start(context)
        }

        fun stop(context: Context) {
            ZeroTvNodeServer.stop()
            context.stopService(Intent(context, ZeroTvNodeService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.zero_logo_orange)
            .setContentTitle("Zero TV Node Active")
            .setContentText("Ready for Mobile control on port ${ZeroTvConfig.DEFAULT_PORT}")
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
        ZeroTvNodeServer.start(this, ZeroTvConfig.DEFAULT_PORT)
        return START_STICKY
    }

    override fun onDestroy() {
        ZeroTvNodeServer.stop()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Zero TV Node", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }
}
