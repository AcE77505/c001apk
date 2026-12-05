package com.zailinn.c001apk.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zailinn.c001apk.C001apkApplication
import com.zailinn.c001apk.MainActivity
import com.zailinn.c001apk.R
import java.io.IOException

class McpForegroundService : Service() {
    private val app get() = (application as C001apkApplication).container

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!app.settings.current.mcpEnabled) {
            app.mcpServer.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, notification("正在启动局域网 MCP 服务"))
        try {
            app.mcpServer.start()
            updateNotification("局域网 MCP 服务运行中 · 端口 $MCP_PORT")
        } catch (e: IOException) {
            Log.e(TAG, "Unable to start MCP server", e)
            app.toast("MCP 服务启动失败：${e.message ?: "端口不可用"}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        app.mcpServer.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(message: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("c001apk MCP")
            .setContentText(message)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MCP 服务", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val TAG = "McpForegroundService"
        private const val CHANNEL_ID = "mcp_service"
        private const val NOTIFICATION_ID = 8765
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, McpForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, McpForegroundService::class.java))
        }
    }
}
