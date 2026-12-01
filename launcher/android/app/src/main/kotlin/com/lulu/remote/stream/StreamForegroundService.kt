// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Foreground keep-alive service preventing Android from terminating the active
 * remote desktop stream when the user briefly switches apps or picks a file.
 */
class StreamForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "lulu_remote_stream"
        private const val NOTIFICATION_ID = 47989
        const val ACTION_START = "com.lulu.remote.stream.START"
        const val ACTION_STOP = "com.lulu.remote.stream.STOP"
        const val EXTRA_DEVICE_NAME = "deviceName"

        fun start(context: Context, deviceName: String) {
            val intent = Intent(context, StreamForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DEVICE_NAME, deviceName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, StreamForegroundService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME).orEmpty().ifEmpty { "远程电脑" }
        ensureChannel()
        val returnIntent = Intent(this, StreamActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentIntent = PendingIntent.getActivity(this, 1, returnIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("强哥远程 · 已连接 $deviceName")
            .setContentText("点击返回远程桌面")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "远程桌面连接",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持远程桌面连接在后台运行"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
