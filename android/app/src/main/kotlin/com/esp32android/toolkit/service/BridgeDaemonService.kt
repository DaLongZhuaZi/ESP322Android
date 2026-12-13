package com.esp32android.toolkit.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.esp32android.toolkit.Esp32Application
import com.esp32android.toolkit.ui.MainActivity

/**
 * 合规双态前台守护服务（BridgeDaemonService）：
 * - 仅远程隧道待命（未连 USB）时使用 FOREGROUND_SERVICE_TYPE_DATA_SYNC；
 * - 持有活跃 USB 连接后叠加 FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE，避免 Android 14+ SecurityException；
 * - 刷写期间持有带超时的 PARTIAL_WAKE_LOCK 防止息屏中断 USB 通信，并在通知栏展示实时进度。
 */
class BridgeDaemonService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EMERGENCY_STOP -> {
                val container = (application as? Esp32Application)?.container
                container?.flasherController?.cancelActiveJob()
                container?.bridgeController?.stopBridge()
                releaseWakeLock()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_FLASHING,
            ACTION_STOP_BRIDGE,
            -> {
                releaseWakeLock()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val hasActiveUsb = intent?.getBooleanExtra(EXTRA_USB_CONNECTED, false) ?: false
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "ESP32 C2C 工具箱"
        val message = intent?.getStringExtra(EXTRA_MESSAGE)
            ?: if (hasActiveUsb) "USB 刷写与传输保活中" else "远程转接网关待命（等待 USB 连接）"
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1

        if (intent?.action == ACTION_START_FLASHING || intent?.action == ACTION_UPDATE_PROGRESS) {
            acquireWakeLockIfNeeded()
        }

        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (hasActiveUsb && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        } else {
            0
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(title, message, progress),
            serviceType,
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLockIfNeeded() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "esp32toolkit:flashing_wakelock").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L) // 最长 30 分钟超时兜底
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                runCatching { it.release() }
            }
        }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "硬件转接与刷写保活服务",
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, message: String, progress: Int): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BridgeDaemonService::class.java).apply { action = ACTION_EMERGENCY_STOP },
            PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "中止并停止保活", stopIntent)

        if (progress in 0..100) {
            builder.setProgress(100, progress, false)
        } else if (progress == -2) {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "esp32_bridge_daemon"
        const val NOTIFICATION_ID = 48321
        const val EXTRA_USB_CONNECTED = "extra_usb_connected"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_PROGRESS = "extra_progress"

        const val ACTION_START_FLASHING = "com.esp32android.toolkit.action.START_FLASHING"
        const val ACTION_UPDATE_PROGRESS = "com.esp32android.toolkit.action.UPDATE_PROGRESS"
        const val ACTION_STOP_FLASHING = "com.esp32android.toolkit.action.STOP_FLASHING"
        const val ACTION_START_BRIDGE = "com.esp32android.toolkit.action.START_BRIDGE"
        const val ACTION_STOP_BRIDGE = "com.esp32android.toolkit.action.STOP_BRIDGE"
        const val ACTION_EMERGENCY_STOP = "com.esp32android.toolkit.action.EMERGENCY_STOP"

        fun startForBridge(context: Context, usbConnected: Boolean) {
            runCatching {
                val intent = Intent(context, BridgeDaemonService::class.java).apply {
                    action = ACTION_START_BRIDGE
                    putExtra(EXTRA_USB_CONNECTED, usbConnected)
                    putExtra(EXTRA_TITLE, "ESP32 远程硬件转接网关")
                    putExtra(
                        EXTRA_MESSAGE,
                        if (usbConnected) "网关运行中 · USB 设备在线" else "网关待命中 · 等待 USB 连接",
                    )
                    putExtra(EXTRA_PROGRESS, -1)
                }
                context.startService(intent)
            }
        }

        fun stopBridge(context: Context) {
            runCatching {
                val intent = Intent(context, BridgeDaemonService::class.java).apply {
                    action = ACTION_STOP_BRIDGE
                }
                context.startService(intent)
            }
        }

        fun startForFlashing(context: Context, message: String = "正在准备刷写...") {
            runCatching {
                val intent = Intent(context, BridgeDaemonService::class.java).apply {
                    action = ACTION_START_FLASHING
                    putExtra(EXTRA_USB_CONNECTED, true)
                    putExtra(EXTRA_TITLE, "ESP32 固件刷写进行中")
                    putExtra(EXTRA_MESSAGE, message)
                    putExtra(EXTRA_PROGRESS, -2)
                }
                context.startService(intent)
            }
        }

        fun updateProgress(context: Context, message: String, percent: Int) {
            runCatching {
                val intent = Intent(context, BridgeDaemonService::class.java).apply {
                    action = ACTION_UPDATE_PROGRESS
                    putExtra(EXTRA_USB_CONNECTED, true)
                    putExtra(EXTRA_TITLE, "ESP32 固件刷写进行中 ($percent%)")
                    putExtra(EXTRA_MESSAGE, message)
                    putExtra(EXTRA_PROGRESS, percent.coerceIn(0, 100))
                }
                context.startService(intent)
            }
        }

        fun stopFlashing(context: Context) {
            runCatching {
                val intent = Intent(context, BridgeDaemonService::class.java).apply {
                    action = ACTION_STOP_FLASHING
                }
                context.startService(intent)
            }
        }
    }
}
