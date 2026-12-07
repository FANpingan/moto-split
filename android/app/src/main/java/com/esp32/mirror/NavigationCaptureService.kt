package com.esp32.mirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * Keeps the first-stage navigation data collector alive without requiring
 * screen projection. This service is independent of the ESP32 transport.
 */
class NavigationCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.esp32.mirror.NAVIGATION_CAPTURE_START"
        const val ACTION_STOP = "com.esp32.mirror.NAVIGATION_CAPTURE_STOP"

        private const val CHANNEL = "navigation_capture"
        private const val NOTIFICATION_ID = 4211
        private const val PREFS = "navigation_capture"
        private const val KEY_ENABLED = "enabled"
        private const val POLL_INTERVAL_MS = 6_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        @Volatile
        var running = false
            private set

        @Volatile
        var status = "未启动"
            private set

        @Volatile
        var linkStatus = "高德 LinkSDK 未启动"
            private set

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)

        private fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var broadcastProvider: AmapBroadcastNavigationProvider? = null
    private var linkProvider: AmapLinkNavigationProvider? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenInteractive = true
    private var lastState = NavigationState()
    private var lastNavigationAt = 0L
    private var screenReceiverRegistered = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            MirrorNotificationListenerService.requestReconnect(this@NavigationCaptureService)
            MirrorNotificationListenerService.refreshSnapshot()
            acquireWakeLock()
            requestAmapSnapshots()
            linkStatus = linkProvider?.status ?: "高德 LinkSDK 未启动"
            updateNotification()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenInteractive = false
                Intent.ACTION_SCREEN_ON -> screenInteractive = true
                else -> return
            }
            status = if (screenInteractive) "采集运行中" else "熄屏采集中"
            updateNotification()
        }
    }

    override fun onCreate() {
        super.onCreate()
        setEnabled(this, true)
        running = true
        screenInteractive = powerManager()?.isInteractive != false
        status = if (screenInteractive) "采集运行中" else "熄屏采集中"
        createNotificationChannel()
        startCaptureForeground()
        acquireWakeLock()
        registerScreenReceiver()
        broadcastProvider = AmapBroadcastNavigationProvider(applicationContext).also {
            it.start(::onNavigationState)
        }
        linkProvider = AmapLinkNavigationProvider(applicationContext).also {
            it.start(::onNavigationState)
        }
        handler.post(pollRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            setEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        setEnabled(this, true)
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        broadcastProvider?.stop()
        broadcastProvider = null
        linkProvider?.stop()
        linkProvider = null
        linkStatus = "高德 LinkSDK 未启动"
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        releaseWakeLock()
        running = false
        status = "已停止"
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onNavigationState(state: NavigationState) {
        lastState = state
        lastNavigationAt = SystemClock.elapsedRealtime()
        MirrorService.offerNavigationState(state)
        updateNotification()
        Log.i(
            "NavigationCapture",
            "source=${state.source} phase=${state.phase} " +
                "direction=${state.maneuver} " +
                "distance=${state.maneuverDistanceMeters} " +
                "remaining=${state.remainingDistanceMeters} " +
                "speed=${state.currentSpeedKph} road=${state.nextRoad}"
        )
    }

    private fun requestAmapSnapshots() {
        requestAmapSnapshot(AmapBroadcastParser.LANE_INFO_KEY_TYPE)
        requestAmapSnapshot(AmapBroadcastParser.TRAFFIC_LIGHT_KEY_TYPE)
        requestAmapSnapshot(AmapBroadcastParser.TMC_KEY_TYPE)
    }

    private fun requestAmapSnapshot(keyType: Int) {
        AmapBroadcastParser.AMAP_PACKAGES.forEach { packageName ->
            runCatching {
                sendBroadcast(
                    Intent(AmapBroadcastParser.ACTION_RECV).apply {
                        setPackage(packageName)
                        putExtra(AmapBroadcastParser.KEY_TYPE, keyType)
                    }
                )
            }
        }
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun acquireWakeLock() {
        val power = powerManager() ?: return
        val lock = wakeLock ?: power.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:navigation-capture"
        ).also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
        wakeLock = null
    }

    private fun powerManager(): PowerManager? =
        getSystemService(Context.POWER_SERVICE) as? PowerManager

    private fun startCaptureForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "熄屏导航采集",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "持续读取高德导航数据，不采集手机屏幕"
                setShowBadge(false)
            }
        )
    }

    private fun updateNotification() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NavigationCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(
                if (screenInteractive) "导航采集运行中" else "熄屏导航采集运行中"
            )
            .setContentText(notificationText())
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "停止采集",
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun notificationText(): String {
        val ageSeconds = if (lastNavigationAt <= 0L) {
            Long.MAX_VALUE
        } else {
            (SystemClock.elapsedRealtime() - lastNavigationAt) / 1_000L
        }
        if (!lastState.dataValid || ageSeconds > 30L) {
            return "正在等待高德 LinkSDK、广播或导航通知"
        }
        val road = lastState.nextRoad.ifBlank {
            lastState.currentRoad.ifBlank { "导航进行中" }
        }
        return "${road.take(24)} · ${lastState.source.name.lowercase()}"
    }

}
