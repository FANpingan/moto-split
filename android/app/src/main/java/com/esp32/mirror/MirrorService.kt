package com.esp32.mirror

import android.accessibilityservice.GestureDescription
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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.WindowManager
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.viewport.SmartViewportController
import com.esp32.mirror.viewport.ViewportGestureMapper
import com.esp32.mirror.viewport.ViewportLayout
import com.esp32.mirror.viewport.ViewportLayoutSnapshot
import com.esp32.mirror.viewport.ViewportRenderer
import com.esp32.mirror.viewport.ViewportVersionGuard
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.io.FileDescriptor
import java.io.PrintWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Arrays
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MirrorService : Service() {
    companion object {
        const val ACTION_START = "com.esp32.mirror.START"
        const val ACTION_STOP = "com.esp32.mirror.STOP"
        private const val CHANNEL = "mirror"
        private const val NOTIFICATION_ID = 1
        private const val OUTPUT_SIZE = 240
        private const val TILE_SIZE = 20
        private const val TILE_GRID = OUTPUT_SIZE / TILE_SIZE
        private const val TILE_COUNT = TILE_GRID * TILE_GRID
        private const val TILE_DATA_BYTES = TILE_SIZE * TILE_SIZE * 2
        private const val TILE_RECORD_HEADER_BYTES = 5
        private const val UDP_PROTOCOL_VERSION = 5
        private const val UDP_HEADER_SIZE = 32
        private const val UDP_MAX_PAYLOAD = 1280
        private const val UDP_DATAGRAM_CAPACITY = UDP_HEADER_SIZE + UDP_MAX_PAYLOAD
        private const val MAX_DATAGRAMS_PER_FRAME = 144
        private const val RETAINED_FRAME_COUNT = 2
        private const val MAX_RECORDS_PER_DATAGRAM = 16
        private const val NAVIGATION_DASHBOARD_VIEWPORT_VERSION = 0x4E415600
        private const val DATAGRAM_PAUSE_NANOS = 1_250_000L
        private const val REPAIR_DATAGRAM_PAUSE_NANOS = 1_500_000L
        private const val KEYFRAME_INTERVAL_FRAMES = 60
        private const val PIXEL_FORMAT_RGB565 = 1
        private const val PIXEL_FORMAT_RGB332 = 2
        private const val CAPTURE_WIDTH = 480
        private const val MIN_FRAME_INTERVAL_MS = 33L
        private const val IDLE_KEYFRAME_INTERVAL_MS = 1500L
        private const val LARGE_FRAME_RECORD_THRESHOLD = TILE_COUNT * 2 / 3
        private const val VERTICAL_OFFSET_PX = 5
        private const val ENCODING_RAW = 0
        private const val ENCODING_SOLID = 1
        private const val ENCODING_PALETTE_2 = 2
        private const val ENCODING_PALETTE_4 = 3
        private const val ENCODING_PALETTE_8 = 4
        private const val ENCODING_PALETTE_16 = 5

        private const val CONTROL_PROTOCOL_VERSION = 1
        private const val CONTROL_PACKET_SIZE = 64
        private const val CONTROL_LEGACY_PACKET_SIZE = 40
        private const val CONTROL_PAN = 1
        private const val CONTROL_ZOOM = 2
        private const val CONTROL_RESET = 3
        private const val CONTROL_TAP = 4
        private const val CONTROL_SWIPE = 5
        private const val CONTROL_LONG_PRESS = 6
        private const val CONTROL_MODE_SWITCH = 7
        private const val CONTROL_REQUEST_KEYFRAME = 8
        private const val CONTROL_REQUEST_DATAGRAMS = 9
        private const val CONTROL_STREAM_TELEMETRY = 10
        private const val CONTROL_MISSING_BITMAP_BYTES = 28
        private const val NAVIGATION_STALE_TIMEOUT_MS = 30_000L
        private val UDP_MAGIC =
            byteArrayOf('M'.code.toByte(), 'I'.code.toByte(),
                'R'.code.toByte(), 'U'.code.toByte())

        @Volatile
        var running = false
            private set
        @Volatile
        var navigationDashboardActive = false
            private set
        @Volatile
        var navigationDashboardEnabled = false
            private set
        @Volatile
        var navigationDashboardForced = false
            private set
        @Volatile
        var status = "未启动"
            private set
        @Volatile
        private var activeService: MirrorService? = null

        fun offerNavigationState(state: NavigationState) {
            activeService?.receiveNavigationState(state)
        }

        fun offerNotificationNavigation(update: NavigationUpdate) {
            activeService?.receiveNotificationNavigation(update)
        }

        fun clearNavigation() {
            activeService?.receiveNavigationState(
                NavigationState(
                    active = false,
                    phase = NavigationPhase.FINISHED,
                    source = NavigationSource.NOTIFICATION,
                    updatedAtElapsedMs = SystemClock.elapsedRealtime(),
                    dataValid = true
                )
            )
        }

        fun offerPhoneNotification(item: PhoneNotificationItem) {
            activeService?.receivePhoneNotification(item)
        }

        fun removePhoneNotification(key: String) {
            activeService?.receivePhoneNotificationRemoval(key)
        }

        fun offerMediaState(state: PhoneMediaState) {
            activeService?.receiveMediaState(state)
        }

        fun setNavigationDashboardEnabled(enabled: Boolean) {
            activeService?.setNavigationDashboardAutoEnabledNow(enabled)
        }

        fun enterNavigationDashboardMode() {
            activeService?.setNavigationDashboardForcedNow(true)
        }

        fun resumeScreenMirroring() {
            activeService?.setNavigationDashboardForcedNow(false)
        }

        fun navigationDashboardStatus(): String =
            activeService?.navigationDashboardStatus ?: "未启用"

        fun latestPreview(): Bitmap? = activeService?.copyLatestPreview()

        fun copyLatestTransmittedPreviewInto(target: Bitmap): Boolean =
            activeService?.copyLatestTransmittedPreviewInto(target) == true

        fun captureSourceSize(): Pair<Int, Int>? {
            val service = activeService ?: return null
            if (!running || service.captureImageWidth <= 0 ||
                service.captureImageHeight <= 0
            ) {
                return null
            }
            return service.captureImageWidth to service.captureImageHeight
        }

        fun currentSmartLayout(): ViewportLayoutSnapshot? =
            activeService?.smartController?.snapshot()

        fun currentProfileLabel(): String {
            val service = activeService ?: return ""
            return service.currentProfileName
        }

        fun applySmartLayout(layout: ViewportLayout, profileName: String? = null) {
            activeService?.applySmartLayoutNow(layout, profileName)
        }

        fun refreshSmartSettings() {
            activeService?.reloadSmartSettings()
        }

        fun applyForegroundProfile(packageName: String, orientation: Int) {
            activeService?.applyForegroundProfileNow(packageName, orientation)
        }

        fun setSmartEditorActive(active: Boolean) {
            activeService?.setSmartEditorPaused(active)
        }
    }

    private class RetainedFrame {
        val data = ByteArray(MAX_DATAGRAMS_PER_FRAME * UDP_DATAGRAM_CAPACITY)
        val lengths = IntArray(MAX_DATAGRAMS_PER_FRAME)
        var valid = false
        var sequence = -1L
        var datagramCount = 0
        var session = 0
    }

    private val sender = Executors.newSingleThreadExecutor()
    private val controlExecutor = Executors.newSingleThreadExecutor()
    private val heartbeatExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor()
    private val sending = AtomicBoolean(false)
    private val repairRequested = AtomicBoolean(false)
    private val retryHandler = Handler(Looper.getMainLooper())
    private val connectRetry = object : Runnable {
        override fun run() {
            if (!running) return
            sender.execute {
                if (!running) return@execute
                try {
                    if (ensureConnected()) forceKeyframe = true
                    status = "视频目标已设为 ESP32，等待手机采集首帧"
                } catch (error: Exception) {
                    status = "连接失败：${error.message ?: error.javaClass.simpleName}"
                    retryHandler.postDelayed(this, 1000)
                }
            }
        }
    }
    private val navigationDashboardRefresh = object : Runnable {
        override fun run() {
            if (!navigationDashboardActive) return
            navigationDashboardPresentation?.updateNavigation(
                navigationCoordinator.snapshot(SystemClock.elapsedRealtime())
            )
            retryHandler.postDelayed(this, 1_000L)
        }
    }

    private val pixels = IntArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val currentRgb565 = ShortArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val previousRgb565 = ShortArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val currentRgb332 = ByteArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val previousRgb332 = ByteArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val packet = ByteArray(
        4 + TILE_COUNT * (TILE_RECORD_HEADER_BYTES + TILE_DATA_BYTES)
    )
    private val udpPacket = ByteArray(UDP_DATAGRAM_CAPACITY)
    private val udpBuffer =
        ByteBuffer.wrap(udpPacket).order(ByteOrder.LITTLE_ENDIAN)
    private val retainedFrames =
        Array(RETAINED_FRAME_COUNT) { RetainedFrame() }
    private val recordOffsets = IntArray(TILE_COUNT)
    private val recordLengths = IntArray(TILE_COUNT)
    private val datagramBoundaries = IntArray(TILE_COUNT + 1)
    private val paletteColors = IntArray(16)
    private val paletteSeenAt = IntArray(256)
    private val paletteLookup = IntArray(256)
    private val outputBitmap = Bitmap.createBitmap(
        OUTPUT_SIZE,
        OUTPUT_SIZE,
        Bitmap.Config.ARGB_8888
    )
    private val outputCanvas = Canvas(outputBitmap)
    private val sourceRect = Rect()
    private val destinationRect = Rect()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        isDither = true
    }
    private val viewport = ViewportController(OUTPUT_SIZE, VERTICAL_OFFSET_PX)
    private val smartController = SmartViewportController()
    private val smartRenderer = ViewportRenderer()
    private val captureLock = Any()
    private var captureBitmap: Bitmap? = null
    private val transmittedPreviewLock = Any()
    private val transmittedPreviewPixels = IntArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private var transmittedPreviewBitmap: Bitmap? = null
    private var lastTransmittedPreviewAt = 0L
    private lateinit var profileRepository: AppProfileRepository
    @Volatile
    private var smartEnabled = false
    @Volatile
    private var smartEditorPaused = false
    @Volatile
    private var currentProfileName = ""

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var displayManager: DisplayManager? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var captureRestartScheduled = false
    private var captureFormatLogged = false
    private var screenStateReceiverRegistered = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var powerManager: PowerManager? = null
    private val navigationLock = Any()
    private val navigationPacket = ByteArray(80)
    private val navigationBuffer =
        ByteBuffer.wrap(navigationPacket).order(ByteOrder.LITTLE_ENDIAN)
    private var navigationSocket: DatagramSocket? = null
    private var navigationSequence = 0
    @Volatile
    private var navigationModeActive = false
    private var manualNavigationUntil = 0L
    @Volatile
    private var lastNavigationUpdateAt = 0L
    private var latestNavigation = NavigationUpdate.inactive()
    private val navigationCoordinator = NavigationStateCoordinator()
    private var amapBroadcastProvider: AmapBroadcastNavigationProvider? = null
    @Volatile
    private var navigationDashboardStatus = "未启用"
    private var navigationDashboardVirtualDisplay: VirtualDisplay? = null
    private var navigationDashboardReader: ImageReader? = null
    private var navigationDashboardPresentation: NavigationDashboardPresentation? = null
    private var navigationFrameBitmap: Bitmap? = null
    @Volatile
    private var lastNavigationDashboardFrameAt = 0L
    private val companionDataLock = Any()
    private val companionNotifications = mutableListOf<PhoneNotificationItem>()
    @Volatile
    private var latestMediaState = PhoneMediaState()
    private var udpSocket: DatagramSocket? = null
    private var controlSocket: DatagramSocket? = null
    private var udpAddress: InetAddress? = null
    private var resolvedHost: String? = null
    private var host = "192.168.4.1"
    private var port = 81
    private var centerCrop = true
    private var swapRedBlue = false
    private var fastMode = true
    private var sequence = 0
    private var lastFrameAt = 0L
    @Volatile
    private var lastSuccessfulSendAt = 0L
    private var consecutiveFailures = 0
    @Volatile
    private var hasPreviousFrame = false
    @Volatile
    private var forceKeyframe = true
    private var processedFrames = 0L
    private var sentFrames = 0L
    private var totalProcessMs = 0L
    private var totalSendMs = 0L
    private var totalRecords = 0L
    private var totalSourceBytes = 0L
    private var totalWireBytes = 0L
    private var totalRawTiles = 0L
    private var totalSolidTiles = 0L
    private var totalPaletteTiles = 0L
    private var paletteGeneration = 0
    private var frameRawTiles = 0
    private var frameSolidTiles = 0
    private var framePaletteTiles = 0
    @Volatile
    private var adaptiveDatagramPauseNanos = DATAGRAM_PAUSE_NANOS
    @Volatile
    private var adaptiveFrameIntervalMs = MIN_FRAME_INTERVAL_MS
    private var healthyTelemetryFrames = 0
    private var totalTelemetryFrames = 0L
    private var totalTelemetryFrameUs = 0L
    private var totalTelemetryMissing = 0L
    private var extendedControlMessages = 0L
    private var framesSinceKeyframe = 0
    @Volatile
    private var encodedViewportVersion = 1
    private var sentViewportVersion = -1
    @Volatile
    private var captureImageWidth = 0
    @Volatile
    private var captureImageHeight = 0
    private var sessionToken = 1
    private var lastControlSequence = -1L

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            scheduleCaptureRestart()
        }
    }
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF ->
                    applyNavigationDashboardForScreenState(screenOff = true)
                Intent.ACTION_SCREEN_ON ->
                    applyNavigationDashboardForScreenState(screenOff = false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching {
                startForegroundService(
                    Intent(this, NavigationCaptureService::class.java)
                        .setAction(NavigationCaptureService.ACTION_START)
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY

        host = intent?.getStringExtra("host")?.trim().orEmpty()
            .ifEmpty { "192.168.4.1" }
        port = intent?.getIntExtra("port", 81)?.coerceIn(1, 65535) ?: 81
        centerCrop = intent?.getBooleanExtra("crop", true) ?: true
        swapRedBlue = intent?.getBooleanExtra("swap_rb", false) ?: false
        fastMode = intent?.getBooleanExtra("fast_mode", true) ?: true
        viewport.setCoverMode(centerCrop)
        sessionToken = SecureRandom().nextInt().let { if (it == 0) 1 else it }
        retainedFrames.forEach { it.valid = false }
        adaptiveDatagramPauseNanos = DATAGRAM_PAUSE_NANOS
        adaptiveFrameIntervalMs = MIN_FRAME_INTERVAL_MS
        healthyTelemetryFrames = 0
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>("resultData")
        if (resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundMirroring()
        running = true
        activeService = this
        navigationDashboardActive = false
        navigationDashboardEnabled = false
        navigationDashboardForced = false
        navigationDashboardStatus = "未启用"
        status = "正在启动屏幕采集..."
        consecutiveFailures = 0
        hasPreviousFrame = false
        forceKeyframe = true
        framesSinceKeyframe = 0
        profileRepository = AppProfileRepository(this)
        smartEditorPaused = false
        reloadSmartSettings()

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        powerManager = power
        registerScreenStateReceiver()
        wakeLock = power.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "esp32mirror:capture"
        ).apply {
            acquire()
        }
        val wifiManager =
            applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            "esp32mirror:wifi"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }

        try {
            controlSocket = DatagramSocket(0).apply {
                soTimeout = 500
            }
            navigationSocket = DatagramSocket().apply {
                try {
                    sendBufferSize = 16 * 1024
                } catch (_: Exception) {
                }
            }
        } catch (error: Exception) {
            status = "控制通道创建失败：${error.message}"
            stopSelf()
            return START_NOT_STICKY
        }
        startControlReceiver()
        startIdleHeartbeat()
        amapBroadcastProvider = AmapBroadcastNavigationProvider(
            applicationContext
        ).also {
            it.start(::receiveNavigationState)
        }
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = projectionManager.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (navigationDashboardActive) {
                    navigationDashboardStatus = "主屏采集已结束，熄屏导航继续运行"
                    projection = null
                } else {
                    stopSelf()
                }
            }
        }.also {
            projection?.registerCallback(it, Handler(Looper.getMainLooper()))
        }

        try {
            startCapture()
        } catch (error: Exception) {
            status = "屏幕采集启动失败：${error.message ?: error.javaClass.simpleName}"
            stopSelf()
            return START_NOT_STICKY
        }

        startConnectionRetry()
        if (intent.getBooleanExtra("navigation_dashboard", false)) {
            setNavigationDashboardAutoEnabledNow(true)
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        captureThread = HandlerThread("screen-capture").also { it.start() }
        captureHandler = Handler(requireNotNull(captureThread).looper)
        displayManager =
            getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager?.registerDisplayListener(displayListener, captureHandler)
        createCaptureSurface()
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val manager = getSystemService(WINDOW_SERVICE) as WindowManager
            val bounds = manager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val metrics = resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun createCaptureSurface() {
        val (screenWidth, screenHeight) = currentScreenSize()
        val sourceWidth = CAPTURE_WIDTH.coerceAtMost(screenWidth)
        val sourceHeight = max(
            2,
            (screenHeight.toLong() * sourceWidth / screenWidth).toInt()
        )

        virtualDisplay?.release()
        imageReader?.close()

        imageReader = ImageReader.newInstance(
            sourceWidth,
            sourceHeight,
            android.graphics.PixelFormat.RGBA_8888,
            2
        )
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = try {
                reader.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener
            if (navigationDashboardActive) {
                image.close()
                return@setOnImageAvailableListener
            }
            try {
                processImage(image)
            } catch (error: Exception) {
                sending.set(false)
                status = "画面处理失败：${error.message ?: error.javaClass.simpleName}"
            }
        }, captureHandler)

        virtualDisplay = projection?.createVirtualDisplay(
            "ESP32Mirror",
            sourceWidth,
            sourceHeight,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
        forceKeyframe = true
    }

    private fun scheduleCaptureRestart() {
        if (navigationDashboardActive) return
        if (captureRestartScheduled) return
        captureRestartScheduled = true
        captureHandler?.postDelayed({
            captureRestartScheduled = false
            if (!running || navigationDashboardActive) return@postDelayed
            val (screenWidth, screenHeight) = currentScreenSize()
            val expectedHeight = max(
                2,
                (screenHeight.toLong() * CAPTURE_WIDTH.coerceAtMost(screenWidth) /
                    screenWidth).toInt()
            )
            if (captureImageWidth != CAPTURE_WIDTH.coerceAtMost(screenWidth) ||
                captureImageHeight != expectedHeight ||
                (captureImageWidth > captureImageHeight) !=
                (screenWidth > screenHeight)
            ) {
                createCaptureSurface()
                reloadSmartSettings()
            }
        }, 300)
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                screenStateReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            registerReceiver(screenStateReceiver, filter)
        }
        screenStateReceiverRegistered = true
    }

    private fun setNavigationDashboardAutoEnabledNow(enabled: Boolean) {
        retryHandler.post {
            if (!running) return@post
            navigationDashboardEnabled = enabled
            if (!enabled) {
                navigationDashboardForced = false
                navigationDashboardStatus = "已关闭"
                disableNavigationDashboardNow()
                return@post
            }
            navigationDashboardStatus = "亮屏投屏中 · 熄屏后自动切换"
            applyNavigationDashboardForScreenState()
        }
    }

    private fun setNavigationDashboardForcedNow(forced: Boolean) {
        retryHandler.post {
            if (!running) return@post
            navigationDashboardForced = forced
            navigationDashboardEnabled = true
            if (forced) {
                navigationDashboardStatus = "正在启动导航副屏"
                status = "已停止手机画面投屏，正在启动导航副屏"
                enableNavigationDashboardNow()
            } else {
                navigationDashboardStatus = "正在恢复手机画面传屏"
                status = "正在恢复手机画面传屏"
                applyNavigationDashboardForScreenState()
            }
        }
    }

    private fun applyNavigationDashboardForScreenState(
        screenOff: Boolean? = null
    ) {
        retryHandler.post {
            if (!running || !navigationDashboardEnabled) return@post
            if (navigationDashboardForced) {
                enableNavigationDashboardNow()
                return@post
            }
            val shouldShowDashboard =
                screenOff ?: (powerManager?.isInteractive == false)
            if (shouldShowDashboard) {
                enableNavigationDashboardNow()
            } else {
                disableNavigationDashboardNow()
            }
        }
    }

    private fun enableNavigationDashboardNow() {
        if (!navigationDashboardEnabled || navigationDashboardActive) return

        // Keep the MediaProjection mirror alive after the screen turns off.
        // Android 14+ treats a new projection virtual display as a new capture
        // session, so rebuilding it on every wake is both slower and unreliable.
        // The normal reader keeps draining frames and drops them while the
        // dashboard has exclusive output.
        navigationDashboardActive = true
        navigationDashboardStatus = "正在启动自绘副屏"
        forceKeyframe = true

        try {
            val reader = ImageReader.newInstance(
                OUTPUT_SIZE,
                OUTPUT_SIZE,
                PixelFormat.RGBA_8888,
                2
            )
            navigationDashboardReader = reader
            reader.setOnImageAvailableListener({ source ->
                val image = try {
                    source.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener
                processNavigationDashboardImage(image)
            }, captureHandler)

            val manager =
                getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = manager.createVirtualDisplay(
                "ESP32Navigation",
                OUTPUT_SIZE,
                OUTPUT_SIZE,
                resources.displayMetrics.densityDpi,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            ) ?: error("无法创建熄屏导航虚拟屏")
            navigationDashboardVirtualDisplay = display
            val presentation = NavigationDashboardPresentation(
                createDisplayContext(display.display),
                display.display
            )
            navigationDashboardPresentation = presentation
            presentation.updateNavigation(
                navigationCoordinator.snapshot(SystemClock.elapsedRealtime())
            )
            presentation.updateNotifications(notificationSnapshot())
            presentation.updateMedia(latestMediaState)
            presentation.show()
            MirrorNotificationListenerService.refreshSnapshot()
            retryHandler.removeCallbacks(navigationDashboardRefresh)
            retryHandler.post(navigationDashboardRefresh)
            startNavigationForeground()

            navigationDashboardStatus = if (navigationDashboardForced) {
                "导航副屏运行中"
            } else {
                "熄屏副屏运行中"
            }
            status = if (navigationDashboardForced) {
                "手机画面投屏已暂停，正在传输导航副屏"
            } else {
                "手机已熄屏，正在显示自绘副屏"
            }

            // Firmware-side structured navigation rendering must be disabled so
            // it does not discard the self-rendered video frames.
            sendNavigation(NavigationUpdate.inactive())
        } catch (error: Exception) {
            navigationDashboardActive = false
            if (navigationDashboardForced) {
                navigationDashboardForced = false
            }
            releaseNavigationDashboardResources()
            status = "导航副屏启动失败：${error.message ?: error.javaClass.simpleName}"
            navigationDashboardStatus = "启动失败"
            Log.e("ESP32Navigation", "failed to create dashboard display", error)
            if (projection != null) {
                runCatching { createCaptureSurface() }
            }
        }
    }

    private fun disableNavigationDashboardNow() {
        if (!navigationDashboardActive) return
        navigationDashboardActive = false
        releaseNavigationDashboardResources()
        if (projection != null) {
            runCatching {
                startForegroundMirroring()
                status = "已恢复普通屏幕传屏"
            }.onFailure { error ->
                Log.e("ESP32Navigation", "failed to restore mirror", error)
                status = "恢复屏幕传屏失败：${error.message ?: error.javaClass.simpleName}"
            }
        } else {
            status = "主屏采集已结束，请重新开始传屏"
        }
        navigationDashboardStatus = if (navigationDashboardForced) {
            "导航副屏运行中"
        } else if (navigationDashboardEnabled) {
            "亮屏投屏中 · 熄屏后自动切换"
        } else {
            "已关闭"
        }
        sendNavigation(NavigationUpdate.inactive())
        forceKeyframe = true
        scheduleCaptureRestart()
    }

    private fun releaseNavigationDashboardResources() {
        retryHandler.removeCallbacks(navigationDashboardRefresh)
        navigationDashboardPresentation?.let { presentation ->
            runCatching { presentation.dismiss() }
        }
        navigationDashboardPresentation = null
        navigationDashboardVirtualDisplay?.release()
        navigationDashboardVirtualDisplay = null
        navigationDashboardReader?.setOnImageAvailableListener(null, null)
        navigationDashboardReader?.close()
        navigationDashboardReader = null
        navigationFrameBitmap?.recycle()
        navigationFrameBitmap = null
        lastNavigationDashboardFrameAt = 0L
        navigationDashboardActive = false
    }

    private fun processNavigationDashboardImage(image: Image) {
        val processStartedAt = SystemClock.elapsedRealtime()
        var handedOff = false
        try {
            if (!navigationDashboardActive) return
            if (!sending.compareAndSet(false, true)) return
            if (processStartedAt - lastNavigationDashboardFrameAt < 100L) return
            lastNavigationDashboardFrameAt = processStartedAt
            val plane = image.planes.firstOrNull() ?: return
            if (plane.pixelStride != 4) return
            val paddedWidth = plane.rowStride / 4
            val bitmap = navigationFrameBitmap
                ?.takeIf { it.width == paddedWidth && it.height == image.height }
                ?: Bitmap.createBitmap(
                    paddedWidth,
                    image.height,
                    Bitmap.Config.ARGB_8888
                ).also {
                    navigationFrameBitmap?.recycle()
                    navigationFrameBitmap = it
                }
            plane.buffer.rewind()
            bitmap.copyPixelsFromBuffer(plane.buffer)

            outputCanvas.drawColor(Color.BLACK)
            destinationRect.set(0, 0, OUTPUT_SIZE, OUTPUT_SIZE)
            sourceRect.set(0, 0, image.width, image.height)
            outputCanvas.drawBitmap(bitmap, sourceRect, destinationRect, paint)
            encodedViewportVersion = NAVIGATION_DASHBOARD_VIEWPORT_VERSION
            outputBitmap.getPixels(
                pixels,
                0,
                OUTPUT_SIZE,
                0,
                0,
                OUTPUT_SIZE,
                OUTPUT_SIZE
            )
            encodePixels()
            handedOff = true
            processedFrames++
            totalProcessMs += SystemClock.elapsedRealtime() - processStartedAt
            sender.execute { sendFrame() }
        } catch (error: Exception) {
            status = "熄屏导航画面处理失败：${error.message ?: error.javaClass.simpleName}"
            Log.e("ESP32Navigation", "dashboard frame failed", error)
        } finally {
            if (!handedOff) sending.set(false)
            image.close()
        }
    }

    private fun processImage(image: Image) {
        val processStartedAt = SystemClock.elapsedRealtime()
        var handedOff = false
        try {
            if (navigationDashboardActive) {
                sending.set(false)
                return
            }
            if (navigationModeActive) {
                val now = SystemClock.elapsedRealtime()
                val navigationExpired =
                    if (manualNavigationUntil > 0L) {
                        now >= manualNavigationUntil
                    } else {
                        now - lastNavigationUpdateAt >
                            NAVIGATION_STALE_TIMEOUT_MS
                    }
                if (navigationExpired) {
                    sendNavigation(NavigationUpdate.inactive())
                }
            }
            if (powerManager?.isInteractive == false) {
                sending.set(false)
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (!sending.compareAndSet(false, true)) return
            if (now - lastFrameAt < adaptiveFrameIntervalMs) {
                sending.set(false)
                return
            }
            lastFrameAt = now

            val plane = image.planes.firstOrNull()
            if (plane == null) {
                sending.set(false)
                return
            }
            val width = image.width
            val height = image.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            if (pixelStride != 4) {
                sending.set(false)
                return
            }
            val paddedWidth = rowStride / 4
            val requiredCapacity =
                paddedWidth.toLong() * height * pixelStride
            val bufferCapacity = plane.buffer.capacity().toLong()
            if (!captureFormatLogged) {
                captureFormatLogged = true
                Log.i(
                    "ESP32MirrorCapture",
                    "image=${width}x$height rowStride=$rowStride " +
                        "pixelStride=$pixelStride bufferCapacity=$bufferCapacity " +
                        "requiredCapacity=$requiredCapacity"
                )
            }
            if (bufferCapacity < requiredCapacity) {
                status =
                    "屏幕缓冲区格式不兼容：需要 $requiredCapacity，实际 $bufferCapacity"
                Log.e(
                    "ESP32MirrorCapture",
                    "buffer too small for padded bitmap: " +
                        "rowStride=$rowStride height=$height " +
                        "capacity=$bufferCapacity required=$requiredCapacity"
                )
                sending.set(false)
                return
            }
            captureImageWidth = width
            captureImageHeight = height
            val padded = synchronized(captureLock) {
                val bitmap = captureBitmap
                    ?.takeIf { it.width == paddedWidth && it.height == height }
                    ?: Bitmap.createBitmap(
                        paddedWidth,
                        height,
                        Bitmap.Config.ARGB_8888
                    ).also {
                        captureBitmap?.recycle()
                        captureBitmap = it
                    }
                plane.buffer.rewind()
                bitmap.copyPixelsFromBuffer(plane.buffer)
                bitmap
            }

            if (smartEditorPaused) {
                sending.set(false)
                return
            }

            if (smartEnabled) {
                val smartSnapshot = smartController.snapshot()
                smartRenderer.render(
                    padded,
                    width,
                    height,
                    smartSnapshot,
                    outputCanvas,
                    paint
                )
                encodedViewportVersion = smartSnapshot.version
            } else {
                val view = viewport.snapshot(width, height)
                encodedViewportVersion = view.version
                outputCanvas.drawColor(Color.BLACK)
                sourceRect.set(
                    view.sourceLeft,
                    view.sourceTop,
                    view.sourceRight,
                    view.sourceBottom
                )
                destinationRect.set(
                    view.destinationLeft,
                    view.destinationTop,
                    view.destinationRight,
                    view.destinationBottom
                )
                outputCanvas.drawBitmap(padded, sourceRect, destinationRect, paint)
            }

            outputBitmap.getPixels(
                pixels,
                0,
                OUTPUT_SIZE,
                0,
                0,
                OUTPUT_SIZE,
                OUTPUT_SIZE
            )
            encodePixels()

            handedOff = true
            processedFrames++
            totalProcessMs += SystemClock.elapsedRealtime() - processStartedAt
            sender.execute { sendFrame() }
        } finally {
            if (!handedOff) sending.set(false)
            image.close()
        }
    }

    private fun encodePixels() {
        publishTransmittedPreview(SystemClock.elapsedRealtime())
        for (index in pixels.indices) {
            val color = pixels[index]
            if (swapRedBlue) {
                val r = color and 0xFF
                val g = (color shr 8) and 0xFF
                val b = (color shr 16) and 0xFF
                encodeColor(index, r, g, b)
            } else {
                encodeColor(
                    index,
                    (color shr 16) and 0xFF,
                    (color shr 8) and 0xFF,
                    color and 0xFF
                )
            }
        }
    }

    private fun publishTransmittedPreview(now: Long) {
        if (now - lastTransmittedPreviewAt < 200L) return
        synchronized(transmittedPreviewLock) {
            for (index in pixels.indices) {
                val color = pixels[index]
                var r = Color.red(color)
                var g = Color.green(color)
                var b = Color.blue(color)
                if (swapRedBlue) {
                    val red = r
                    r = b
                    b = red
                }
                if (fastMode) {
                    r = (r shr 5) * 255 / 31
                    g = (g shr 5) * 255 / 31
                    b = (b shr 6) * 255 / 3
                } else {
                    r = (r shr 3) * 255 / 31
                    g = (g shr 2) * 255 / 63
                    b = (b shr 3) * 255 / 31
                }
                transmittedPreviewPixels[index] = Color.rgb(
                    r.coerceIn(0, 255),
                    g.coerceIn(0, 255),
                    b.coerceIn(0, 255)
                )
            }
            val bitmap = transmittedPreviewBitmap
                ?: Bitmap.createBitmap(
                    OUTPUT_SIZE,
                    OUTPUT_SIZE,
                    Bitmap.Config.ARGB_8888
                ).also { transmittedPreviewBitmap = it }
            bitmap.setPixels(
                transmittedPreviewPixels,
                0,
                OUTPUT_SIZE,
                0,
                0,
                OUTPUT_SIZE,
                OUTPUT_SIZE
            )
            lastTransmittedPreviewAt = now
        }
    }

    private fun encodeColor(index: Int, r: Int, g: Int, b: Int) {
        if (fastMode) {
            currentRgb332[index] =
                (((r shr 5) shl 5) or ((g shr 5) shl 2) or (b shr 6)).toByte()
        } else {
            val value =
                ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
            currentRgb565[index] = value.toShort()
        }
    }

    private fun appendRgb332Tile(x: Int, y: Int, start: Int): Int {
        packet[start] = x.toByte()
        packet[start + 1] = y.toByte()
        packet[start + 2] = TILE_SIZE.toByte()
        packet[start + 3] = TILE_SIZE.toByte()

        paletteGeneration++
        if (paletteGeneration == 0) {
            paletteSeenAt.fill(0)
            paletteGeneration = 1
        }
        val generation = paletteGeneration
        val dataStart = start + TILE_RECORD_HEADER_BYTES
        var cursor = dataStart
        var distinctColors = 0

        for (row in 0 until TILE_SIZE) {
            val source = (y + row) * OUTPUT_SIZE + x
            for (column in 0 until TILE_SIZE) {
                val color = currentRgb332[source + column].toInt() and 0xFF
                if (paletteSeenAt[color] != generation) {
                    paletteSeenAt[color] = generation
                    if (distinctColors < paletteColors.size) {
                        paletteColors[distinctColors] = color
                    }
                    distinctColors++
                }
                packet[cursor++] = color.toByte()
            }
        }

        if (distinctColors == 1) {
            packet[start + 4] = ENCODING_SOLID.toByte()
            packet[dataStart] = paletteColors[0].toByte()
            frameSolidTiles++
            return dataStart + 1
        }
        if (distinctColors <= 16) {
            val bitsPerPixel = when {
                distinctColors <= 2 -> 1
                distinctColors <= 8 -> 3
                else -> 4
            }
            val encoding = when (bitsPerPixel) {
                1 -> ENCODING_PALETTE_2
                2 -> ENCODING_PALETTE_4
                3 -> ENCODING_PALETTE_8
                else -> ENCODING_PALETTE_16
            }
            val paletteSize = 1 shl bitsPerPixel
            packet[start + 4] = encoding.toByte()
            for (index in 0 until paletteSize) {
                packet[dataStart + index] =
                    if (index < distinctColors) paletteColors[index].toByte()
                    else 0
            }
            for (index in 0 until distinctColors) {
                paletteLookup[paletteColors[index]] = index
            }

            val packedStart = dataStart + paletteSize
            val packedBytes =
                (TILE_SIZE * TILE_SIZE * bitsPerPixel + 7) / 8
            Arrays.fill(packet, packedStart, packedStart + packedBytes, 0)
            var bitIndex = 0
            for (row in 0 until TILE_SIZE) {
                val source = (y + row) * OUTPUT_SIZE + x
                for (column in 0 until TILE_SIZE) {
                    val color =
                        currentRgb332[source + column].toInt() and 0xFF
                    val paletteIndex = paletteLookup[color]
                    val byteIndex = packedStart + bitIndex / 8
                    val bitOffset = bitIndex and 7
                    packet[byteIndex] =
                        (packet[byteIndex].toInt() or
                            (paletteIndex shl bitOffset)).toByte()
                    if (bitOffset + bitsPerPixel > 8) {
                        packet[byteIndex + 1] =
                            (paletteIndex ushr (8 - bitOffset)).toByte()
                    }
                    bitIndex += bitsPerPixel
                }
            }
            framePaletteTiles++
            return packedStart + packedBytes
        }

        packet[start + 4] = ENCODING_RAW.toByte()
        frameRawTiles++
        return dataStart + TILE_SIZE * TILE_SIZE
    }

    private fun appendRgb565Tile(x: Int, y: Int, start: Int): Int {
        packet[start] = x.toByte()
        packet[start + 1] = y.toByte()
        packet[start + 2] = TILE_SIZE.toByte()
        packet[start + 3] = TILE_SIZE.toByte()
        packet[start + 4] = ENCODING_RAW.toByte()
        var cursor = start + TILE_RECORD_HEADER_BYTES
        for (row in 0 until TILE_SIZE) {
            val source = (y + row) * OUTPUT_SIZE + x
            for (column in 0 until TILE_SIZE) {
                val value = currentRgb565[source + column].toInt()
                packet[cursor++] = (value ushr 8).toByte()
                packet[cursor++] = value.toByte()
            }
        }
        frameRawTiles++
        return cursor
    }

    private fun ensureConnected(): Boolean {
        var created = false
        val existing = udpSocket
        if (existing == null || existing.isClosed) {
            status = "正在建立 UDP 极速链路"
            udpSocket = DatagramSocket().apply {
                try {
                    sendBufferSize = 256 * 1024
                    trafficClass = 0x10
                } catch (_: Exception) {
                }
            }
            created = true
        }
        if (udpAddress == null || resolvedHost != host) {
            udpAddress = InetAddress.getByName(host)
            resolvedHost = host
            created = true
        }
        return created
    }

    private fun startConnectionRetry() {
        retryHandler.removeCallbacks(connectRetry)
        retryHandler.post(connectRetry)
    }

    private fun sendFrame() {
        val sendStartedAt = SystemClock.elapsedRealtime()
        var repairThisFrame = false
        try {
            if (ensureConnected()) forceKeyframe = true
            val now = SystemClock.elapsedRealtime()
            repairThisFrame = repairRequested.getAndSet(false)
            val viewportChanged = ViewportVersionGuard.requiresKeyframe(
                sentViewportVersion,
                encodedViewportVersion
            )
            val idleKeyframe =
                lastSuccessfulSendAt == 0L ||
                now - lastSuccessfulSendAt >= IDLE_KEYFRAME_INTERVAL_MS
            val fullFrame = forceKeyframe || !hasPreviousFrame ||
                framesSinceKeyframe >= KEYFRAME_INTERVAL_FRAMES ||
                viewportChanged || idleKeyframe || repairThisFrame
            val pixelFormat =
                if (fastMode) PIXEL_FORMAT_RGB332 else PIXEL_FORMAT_RGB565
            var recordCount = 0
            var packetOffset = 4
            frameRawTiles = 0
            frameSolidTiles = 0
            framePaletteTiles = 0

            if (!viewportChanged) {
                for (tileY in 0 until TILE_GRID) {
                    for (tileX in 0 until TILE_GRID) {
                        val x = tileX * TILE_SIZE
                        val y = tileY * TILE_SIZE
                        var changed = fullFrame
                        if (!changed) {
                            compare@ for (row in 0 until TILE_SIZE) {
                                val source = (y + row) * OUTPUT_SIZE + x
                                for (column in 0 until TILE_SIZE) {
                                    val different = if (fastMode) {
                                        currentRgb332[source + column] !=
                                            previousRgb332[source + column]
                                    } else {
                                        currentRgb565[source + column] !=
                                            previousRgb565[source + column]
                                    }
                                    if (different) {
                                        changed = true
                                        break@compare
                                    }
                                }
                            }
                        }
                        if (!changed) continue
                        val recordStart = packetOffset
                        packetOffset =
                            if (fastMode) {
                                appendRgb332Tile(x, y, recordStart)
                            } else {
                                appendRgb565Tile(x, y, recordStart)
                            }
                        recordOffsets[recordCount] = recordStart
                        recordLengths[recordCount] =
                            packetOffset - recordStart
                        recordCount++
                    }
                }
            } else {
                for (tileY in 0 until TILE_GRID) {
                    for (tileX in 0 until TILE_GRID) {
                        val x = tileX * TILE_SIZE
                        val y = tileY * TILE_SIZE
                        val recordStart = packetOffset
                        packetOffset =
                            if (fastMode) {
                                appendRgb332Tile(x, y, recordStart)
                            } else {
                                appendRgb565Tile(x, y, recordStart)
                            }
                        recordOffsets[recordCount] = recordStart
                        recordLengths[recordCount] =
                            packetOffset - recordStart
                        recordCount++
                    }
                }
            }

            if (recordCount == 0 && !viewportChanged) {
                status = "传屏中，画面无变化"
                return
            }
            val largeRedraw = recordCount >= LARGE_FRAME_RECORD_THRESHOLD
            val reliableFrame = repairThisFrame || largeRedraw
            val wireBytes = packetOffset - 4
            val sourceBytes =
                recordCount * if (fastMode) TILE_SIZE * TILE_SIZE
                else TILE_SIZE * TILE_SIZE * 2
            val duplicateDatagrams =
                forceKeyframe || viewportChanged || repairThisFrame

            var datagramCount = 0
            var groupStart = 0
            while (groupStart < recordCount) {
                datagramBoundaries[datagramCount++] = groupStart
                var payloadBytes = 0
                var recordsInDatagram = 0
                while (groupStart + recordsInDatagram < recordCount &&
                    recordsInDatagram < MAX_RECORDS_PER_DATAGRAM
                ) {
                    val recordLength =
                        recordLengths[groupStart + recordsInDatagram]
                    if (recordsInDatagram > 0 &&
                        payloadBytes + recordLength > UDP_MAX_PAYLOAD
                    ) {
                        break
                    }
                    payloadBytes += recordLength
                    recordsInDatagram++
                }
                groupStart += recordsInDatagram
            }
            datagramBoundaries[datagramCount] = recordCount
            if (datagramCount > MAX_DATAGRAMS_PER_FRAME) {
                throw IllegalStateException(
                    "frame needs $datagramCount datagrams; " +
                        "limit is $MAX_DATAGRAMS_PER_FRAME"
                )
            }
            val retainedFrame =
                retainedFrames[Math.floorMod(sequence, RETAINED_FRAME_COUNT)]
            retainedFrame.valid = false
            val socket = requireNotNull(udpSocket)
            val address = requireNotNull(udpAddress)
            val ctrlPort = requireNotNull(controlSocket).localPort
            val datagram =
                DatagramPacket(udpPacket, UDP_HEADER_SIZE, address, port)

            for (datagramIndex in 0 until datagramCount) {
                val datagramFirstRecord = datagramBoundaries[datagramIndex]
                val nextRecord = datagramBoundaries[datagramIndex + 1]
                val recordsInDatagram = nextRecord - datagramFirstRecord
                val payloadStart = recordOffsets[datagramFirstRecord]
                val payloadEnd =
                    if (nextRecord < recordCount) recordOffsets[nextRecord]
                    else packetOffset
                val payloadSize = payloadEnd - payloadStart
                udpBuffer.clear()
                udpBuffer.put(UDP_MAGIC)
                    .putShort(UDP_PROTOCOL_VERSION.toShort())
                    .putShort(pixelFormat.toShort())
                    .putInt(sequence)
                    .put(datagramIndex.toByte())
                    .put(datagramCount.toByte())
                    .putShort(recordsInDatagram.toShort())
                    .putInt(payloadSize)
                    .putInt(encodedViewportVersion)
                    .putInt(sessionToken)
                    .putShort(ctrlPort.toShort())
                    .putShort(0)
                if (payloadSize > 0) {
                    System.arraycopy(
                        packet,
                        payloadStart,
                        udpPacket,
                        UDP_HEADER_SIZE,
                        payloadSize
                    )
                }
                val datagramLength = UDP_HEADER_SIZE + payloadSize
                datagram.length = datagramLength
                val retainedOffset = datagramIndex * UDP_DATAGRAM_CAPACITY
                System.arraycopy(
                    udpPacket,
                    0,
                    retainedFrame.data,
                    retainedOffset,
                    datagramLength
                )
                retainedFrame.lengths[datagramIndex] = datagramLength
                socket.send(datagram)
                if (duplicateDatagrams) {
                    socket.send(datagram)
                }
                if (datagramIndex + 1 < datagramCount) {
                    LockSupport.parkNanos(
                        if (reliableFrame) {
                            max(
                                adaptiveDatagramPauseNanos,
                                REPAIR_DATAGRAM_PAUSE_NANOS
                            )
                        } else {
                            adaptiveDatagramPauseNanos
                        }
                    )
                }
            }
            retainedFrame.sequence = sequence.toLong() and 0xFFFFFFFFL
            retainedFrame.datagramCount = datagramCount
            retainedFrame.session = sessionToken
            retainedFrame.valid = true
            sequence++
            framesSinceKeyframe = if (fullFrame) 0 else framesSinceKeyframe + 1
            sentViewportVersion = encodedViewportVersion

            if (fastMode) {
                currentRgb332.copyInto(previousRgb332)
            } else {
                currentRgb565.copyInto(previousRgb565)
            }
            hasPreviousFrame = true
            forceKeyframe = false
            lastSuccessfulSendAt = SystemClock.elapsedRealtime()
            consecutiveFailures = 0
            sentFrames++
            totalRecords += recordCount
            totalSourceBytes += sourceBytes
            totalWireBytes += wireBytes
            totalRawTiles += frameRawTiles
            totalSolidTiles += frameSolidTiles
            totalPaletteTiles += framePaletteTiles
            totalSendMs += SystemClock.elapsedRealtime() - sendStartedAt
            val mode = if (fastMode) "8位" else "16位"
            val savingPercent =
                if (sourceBytes > 0) {
                    max(0, 100 - wireBytes * 100 / sourceBytes)
                } else {
                    0
                }
            status =
                "UDP v5 传屏，${recordCount} 块，${wireBytes / 1024} KB，" +
                    "省 $savingPercent%，$mode"
            if (sentFrames % 20L == 0L) {
                val averageSource =
                    if (totalSourceBytes > 0) totalSourceBytes else 1
                val averageSaving =
                    max(0, 100 - totalWireBytes * 100 / averageSource)
                Log.i(
                    "ESP32MirrorStats",
                    "processed=$processedFrames sent=$sentFrames " +
                        "avgProcessMs=${totalProcessMs / processedFrames} " +
                        "avgSendMs=${totalSendMs / sentFrames} " +
                        "avgRecords=${totalRecords / sentFrames} " +
                        "avgWireBytes=${totalWireBytes / sentFrames} " +
                        "savingPercent=$averageSaving " +
                        "raw=$totalRawTiles solid=$totalSolidTiles " +
                        "palette=$totalPaletteTiles"
                )
            }
            if (repairThisFrame) {
                Log.i(
                    "ESP32MirrorRepair",
                    "repair keyframe sent seq=${sequence - 1} " +
                        "records=$recordCount datagrams=$datagramCount " +
                        "wireBytes=$wireBytes"
                )
            } else if (largeRedraw) {
                Log.i(
                    "ESP32MirrorRepair",
                    "large redraw paced seq=${sequence - 1} " +
                        "records=$recordCount datagrams=$datagramCount " +
                        "wireBytes=$wireBytes repeat=$duplicateDatagrams"
                )
            }
        } catch (error: Exception) {
            Log.e(
                "ESP32MirrorSend",
                "frame send failed seq=$sequence",
                error
            )
            if (repairThisFrame) {
                repairRequested.set(true)
            }
            udpSocket?.close()
            udpSocket = null
            udpAddress = null
            resolvedHost = null
            consecutiveFailures++
            forceKeyframe = true
            status = "发送失败，正在重试：${error.message ?: error.javaClass.simpleName}"
            startConnectionRetry()
        } finally {
            sending.set(false)
        }
    }

    private fun startControlReceiver() {
        controlExecutor.execute {
            val buffer = ByteArray(128)
            while (running) {
                val socket = controlSocket
                if (socket == null || socket.isClosed) {
                    SystemClock.sleep(200)
                    continue
                }
                val datagram = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(datagram)
                    handleControlPacket(datagram)
                } catch (_: SocketTimeoutException) {
                } catch (error: Exception) {
                    if (running) {
                        Log.w(
                            "ESP32MirrorControl",
                            "control receive failed: ${error.message}"
                        )
                        SystemClock.sleep(200)
                    }
                }
            }
        }
    }

    private fun startIdleHeartbeat() {
        heartbeatExecutor.scheduleAtFixedRate({
            if (!running || !hasPreviousFrame || sending.get()) return@scheduleAtFixedRate
            val now = SystemClock.elapsedRealtime()
            if (!forceKeyframe && !repairRequested.get() &&
                now - lastSuccessfulSendAt < IDLE_KEYFRAME_INTERVAL_MS) {
                return@scheduleAtFixedRate
            }
            if (!sending.compareAndSet(false, true)) {
                return@scheduleAtFixedRate
            }
            try {
                sender.execute { sendFrame() }
            } catch (_: Exception) {
                sending.set(false)
            }
        }, 500L, 500L, TimeUnit.MILLISECONDS)
    }

    private fun reloadSmartSettings() {
        if (!::profileRepository.isInitialized) return
        smartEnabled = profileRepository.isSmartEnabled()
        if (!smartEnabled) {
            currentProfileName = ""
            forceKeyframe = true
            return
        }
        val packageName = profileRepository.lastForegroundPackage()
        val orientation = profileRepository.lastForegroundOrientation()
            .takeIf { it != 0 }
            ?: resources.configuration.orientation
        val profile = profileRepository.findFor(packageName, orientation)
            ?: profileRepository.globalDefault()
        currentProfileName = profile.profileName
        profileRepository.setActiveProfile(profile.profileId)
        smartController.setLayout(profile.layout)
        forceKeyframe = true
        status = "智能取景：${profile.profileName}"
    }

    private fun applyForegroundProfileNow(packageName: String, orientation: Int) {
        if (!smartEnabled || !profileRepository.isAutoApplyEnabled() ||
            profileRepository.isManualLocked()
        ) {
            return
        }
        val profile = profileRepository.findFor(packageName, orientation)
            ?: return
        currentProfileName = profile.profileName
        profileRepository.setActiveProfile(profile.profileId)
        smartController.setLayout(profile.layout)
        forceKeyframe = true
        status = "已应用配置：${profile.profileName}"
        Log.i(
            "ESP32SmartViewport",
            "auto profile package=$packageName orientation=$orientation"
        )
    }

    private fun applySmartLayoutNow(layout: ViewportLayout, profileName: String? = null) {
        if (!::profileRepository.isInitialized) return
        profileRepository.setSmartEnabled(true)
        smartEnabled = true
        smartController.setLayout(layout)
        forceKeyframe = true
        currentProfileName = profileName.orEmpty()
        status = profileName?.let { "已应用配置：$it" } ?: "智能取景布局已更新"
    }

    private fun setSmartEditorPaused(paused: Boolean) {
        smartEditorPaused = paused
        forceKeyframe = true
        status = if (paused) {
            "智能取景编辑中，画面发送已暂停"
        } else {
            "智能取景编辑结束，恢复传屏"
        }
    }

    private fun copyLatestPreview(): Bitmap? {
        if (!running) return null
        return synchronized(captureLock) {
            val bitmap = captureBitmap ?: return@synchronized null
            val width = captureImageWidth
            val height = captureImageHeight
            if (width <= 0 || height <= 0 ||
                width > bitmap.width || height > bitmap.height
            ) {
                return@synchronized null
            }
            Bitmap.createBitmap(bitmap, 0, 0, width, height)
        }
    }

    private fun copyLatestTransmittedPreviewInto(target: Bitmap): Boolean {
        if (!running) return false
        return synchronized(transmittedPreviewLock) {
            val bitmap = transmittedPreviewBitmap ?: return@synchronized false
            if (target.width != bitmap.width || target.height != bitmap.height) {
                return@synchronized false
            }
            Canvas(target).drawBitmap(bitmap, 0f, 0f, null)
            true
        }
    }

    private fun receiveNotificationNavigation(update: NavigationUpdate) {
        val now = SystemClock.elapsedRealtime()
        receiveNavigationState(update.toNavigationState(now))
    }

    private fun receiveNavigationState(state: NavigationState) {
        val now = SystemClock.elapsedRealtime()
        val accepted = navigationCoordinator.offer(state, now) ?: return
        val converted = accepted.toNavigationUpdate(now)
        latestNavigation = converted
        lastNavigationUpdateAt = accepted.updatedAtElapsedMs
        if (navigationDashboardActive) {
            navigationDashboardStatus = when (accepted.phase) {
                NavigationPhase.ACTIVE -> accepted.nextRoad
                    .ifBlank { accepted.currentRoad }
                    .ifBlank { "导航运行中" }
                NavigationPhase.CRUISE -> "巡航模式 · " +
                    accepted.currentRoad.ifBlank { "道路未知" }
                NavigationPhase.REROUTING -> "路线重新规划中"
                NavigationPhase.FINISHED -> "导航已结束"
                NavigationPhase.WAITING -> "等待导航数据"
            }
            refreshDashboardPresentation()
        }
    }

    private fun receivePhoneNotification(item: PhoneNotificationItem) {
        synchronized(companionDataLock) {
            companionNotifications.removeAll { it.key == item.key }
            companionNotifications.add(0, item)
            while (companionNotifications.size > 6) {
                companionNotifications.removeAt(companionNotifications.lastIndex)
            }
        }
        if (navigationDashboardActive) {
            navigationDashboardStatus = "通知已同步 · ${item.appName}"
            Log.i(
                "ESP32Companion",
                "notification app=${item.packageName} title=${item.title}"
            )
            refreshDashboardPresentation()
        }
    }

    private fun receivePhoneNotificationRemoval(key: String) {
        val changed = synchronized(companionDataLock) {
            companionNotifications.removeAll { it.key == key }
        }
        if (changed && navigationDashboardActive) {
            refreshDashboardPresentation()
        }
    }

    private fun receiveMediaState(state: PhoneMediaState) {
        latestMediaState = state
        if (navigationDashboardActive) {
            navigationDashboardStatus = if (state.active) {
                "${state.title} · ${if (state.playing) "播放中" else "已暂停"}"
            } else {
                "等待媒体播放"
            }
            Log.i(
                "ESP32Companion",
                "media active=${state.active} playing=${state.playing} title=${state.title}"
            )
            refreshDashboardPresentation()
        }
    }

    private fun notificationSnapshot(): List<PhoneNotificationItem> =
        synchronized(companionDataLock) {
            companionNotifications.toList()
        }

    private fun refreshDashboardPresentation() {
        val notifications = notificationSnapshot()
        val media = latestMediaState
        retryHandler.post {
            navigationDashboardPresentation?.updateNavigation(
                navigationCoordinator.snapshot(SystemClock.elapsedRealtime())
            )
            navigationDashboardPresentation?.updateNotifications(notifications)
            navigationDashboardPresentation?.updateMedia(media)
        }
        forceKeyframe = true
    }

    private fun sendNavigation(update: NavigationUpdate, manual: Boolean = false) {
        synchronized(navigationLock) {
            val socket = navigationSocket ?: return
            if (socket.isClosed) return
            val address = udpAddress
                ?: try {
                    InetAddress.getByName(host)
                } catch (_: Exception) {
                    return
                }

            navigationPacket.fill(0)
            navigationBuffer.clear()
            navigationBuffer.put('M'.code.toByte())
                .put('I'.code.toByte())
                .put('R'.code.toByte())
                .put('N'.code.toByte())
                .putShort(2.toShort())
                .put(update.direction.toByte())
                .put(
                    ((if (update.active) 1 else 0) or
                        (if (update.arrived) 2 else 0)).toByte()
                )
                .putInt(update.distanceMeters)
                .putInt(navigationSequence++)
                .putShort(update.etaMinutes.toShort())
                .put(update.lightState.toByte())
                .put(update.lightSeconds.coerceIn(0, 300).toByte())
            val roadBytes = update.road.toByteArray(Charsets.US_ASCII)
            System.arraycopy(
                roadBytes,
                0,
                navigationPacket,
                20,
                min(roadBytes.size, 44)
            )
            try {
                socket.send(
                    DatagramPacket(
                        navigationPacket,
                        navigationPacket.size,
                        address,
                        83
                    )
                )
                navigationModeActive = update.active
                if (update.active) {
                    lastNavigationUpdateAt = SystemClock.elapsedRealtime()
                }
                manualNavigationUntil =
                    if (manual && update.active) {
                        SystemClock.elapsedRealtime() + 15_000L
                    } else {
                        0L
                    }
                Log.i(
                    "ESP32MirrorNav",
                    "sent active=${update.active} direction=${update.direction} " +
                        "distance=${update.distanceMeters} eta=${update.etaMinutes} " +
                        "light=${update.lightSeconds}/${update.lightState}"
                )
            } catch (error: Exception) {
                Log.w(
                    "ESP32MirrorNav",
                    "send failed: ${error.message}"
                )
            }
        }
    }

    private fun requestDatagramRepair(
        frameSequence: Long,
        datagramCount: Int,
        missingCount: Int,
        missingBitmap: ByteArray
    ) {
        if (datagramCount <= 0 || datagramCount > MAX_DATAGRAMS_PER_FRAME ||
            missingCount <= 0
        ) {
            return
        }
        try {
            sender.execute {
                retransmitDatagrams(
                    frameSequence,
                    datagramCount,
                    missingCount,
                    missingBitmap
                )
            }
        } catch (error: Exception) {
            Log.w(
                "ESP32MirrorRepair",
                "could not queue datagram repair: ${error.message}"
            )
        }
    }

    private fun retransmitDatagrams(
        frameSequence: Long,
        datagramCount: Int,
        missingCount: Int,
        missingBitmap: ByteArray
    ) {
        val socket = udpSocket
        val address = udpAddress
        if (socket == null || socket.isClosed || address == null) return
        val retained =
            retainedFrames[
                Math.floorMod(frameSequence, RETAINED_FRAME_COUNT.toLong()).toInt()
            ]
        if (!retained.valid ||
            retained.sequence != frameSequence ||
            retained.session != sessionToken ||
            retained.datagramCount != datagramCount
        ) {
            Log.i(
                "ESP32MirrorRepair",
                "retained frame unavailable seq=$frameSequence"
            )
            return
        }

        var resent = 0
        for (index in 0 until datagramCount) {
            val mask = 1 shl (index and 7)
            if ((missingBitmap[index ushr 3].toInt() and mask) == 0) continue
            val offset = index * UDP_DATAGRAM_CAPACITY
            val length = retained.lengths[index]
            if (length <= 0) continue
            try {
                socket.send(
                    DatagramPacket(
                        retained.data,
                        offset,
                        length,
                        address,
                        port
                    )
                )
                resent++
                if (resent < missingCount) {
                    LockSupport.parkNanos(adaptiveDatagramPauseNanos)
                }
            } catch (error: Exception) {
                Log.w(
                    "ESP32MirrorRepair",
                    "datagram repair failed seq=$frameSequence " +
                        "index=$index: ${error.message}"
                )
                break
            }
        }
        if (resent > 0) {
            Log.i(
                "ESP32MirrorRepair",
                "selective repair seq=$frameSequence " +
                    "datagrams=$resent/$datagramCount"
            )
        }
    }

    private fun handleStreamTelemetry(
        frameSequence: Long,
        datagramCount: Int,
        missingCount: Int,
        frameUs: Long
    ) {
        if (datagramCount <= 0 || datagramCount > MAX_DATAGRAMS_PER_FRAME ||
            frameUs <= 0 || frameUs > 5_000_000L
        ) {
            return
        }
        totalTelemetryFrames++
        totalTelemetryFrameUs += frameUs
        totalTelemetryMissing += missingCount

        val underPressure = missingCount > 0 || frameUs > 65_000L
        if (underPressure) {
            healthyTelemetryFrames = 0
            adaptiveDatagramPauseNanos = min(
                2_500_000L,
                adaptiveDatagramPauseNanos + 150_000L
            )
            adaptiveFrameIntervalMs = min(
                55L,
                adaptiveFrameIntervalMs + 2L
            )
        } else if (frameUs <= 42_000L) {
            healthyTelemetryFrames++
            if (healthyTelemetryFrames >= 6) {
                healthyTelemetryFrames = 0
                adaptiveDatagramPauseNanos = max(
                    1_000_000L,
                    adaptiveDatagramPauseNanos - 50_000L
                )
                adaptiveFrameIntervalMs = max(
                    MIN_FRAME_INTERVAL_MS,
                    adaptiveFrameIntervalMs - 1L
                )
            }
        } else {
            healthyTelemetryFrames = 0
        }

        status =
            "传屏中，设备 ${frameUs / 1000} ms，缺包 $missingCount/" +
                "$datagramCount，节拍 ${adaptiveFrameIntervalMs} ms"
        if (totalTelemetryFrames % 30L == 0L) {
            Log.i(
                "ESP32MirrorFlow",
                "seq=$frameSequence telemetry=$totalTelemetryFrames " +
                    "avgFrameUs=${totalTelemetryFrameUs / totalTelemetryFrames} " +
                    "avgMissing=${totalTelemetryMissing / totalTelemetryFrames} " +
                    "pauseUs=${adaptiveDatagramPauseNanos / 1000} " +
                    "frameMs=$adaptiveFrameIntervalMs"
            )
        }
    }

    private fun handleControlPacket(datagram: DatagramPacket) {
        if (datagram.length < CONTROL_LEGACY_PACKET_SIZE) return
        val buffer = ByteBuffer.wrap(
            datagram.data,
            datagram.offset,
            datagram.length
        ).order(ByteOrder.LITTLE_ENDIAN)
        val magic0 = buffer.get()
        val magic1 = buffer.get()
        val magic2 = buffer.get()
        val magic3 = buffer.get()
        if (magic0 != 'M'.code.toByte() ||
            magic1 != 'I'.code.toByte() ||
            magic2 != 'R'.code.toByte() ||
            magic3 != 'C'.code.toByte()
        ) {
            return
        }
        if (buffer.short.toInt() and 0xFFFF != CONTROL_PROTOCOL_VERSION) return
        val type = buffer.short.toInt() and 0xFFFF
        val controlSequence = buffer.int.toLong() and 0xFFFFFFFFL
        val viewportVersion = buffer.int
        val token = buffer.int
        if (type == CONTROL_REQUEST_DATAGRAMS ||
            type == CONTROL_STREAM_TELEMETRY
        ) {
            extendedControlMessages++
            if (extendedControlMessages <= 3L ||
                extendedControlMessages % 60L == 0L
            ) {
                Log.i(
                    "ESP32MirrorFlow",
                    "control rx type=$type len=${datagram.length} " +
                        "seq=$controlSequence tokenMatch=${token == sessionToken}"
                )
            }
        }
        if (token != sessionToken) return
        if (lastControlSequence >= 0) {
            if (controlSequence == lastControlSequence) {
                return
            }
            // Small backwards movement is UDP reordering. A large reset means
            // the ESP32 restarted and began numbering control messages at zero.
            if (controlSequence < lastControlSequence &&
                lastControlSequence - controlSequence < 32) {
                return
            }
        }
        lastControlSequence = controlSequence

        if (type == CONTROL_REQUEST_DATAGRAMS ||
            type == CONTROL_STREAM_TELEMETRY
        ) {
            if (datagram.length < CONTROL_PACKET_SIZE) return
            val frameSequence = buffer.int.toLong() and 0xFFFFFFFFL
            val datagramCount = buffer.short.toInt() and 0xFFFF
            val missingCount = buffer.short.toInt() and 0xFFFF
            val frameUs = buffer.int.toLong() and 0xFFFFFFFFL
            buffer.int
            val missingBitmap = ByteArray(CONTROL_MISSING_BITMAP_BYTES)
            buffer.get(missingBitmap)
            if (type == CONTROL_REQUEST_DATAGRAMS) {
                requestDatagramRepair(
                    frameSequence,
                    datagramCount,
                    missingCount,
                    missingBitmap
                )
            } else {
                handleStreamTelemetry(
                    frameSequence,
                    datagramCount,
                    missingCount,
                    frameUs
                )
            }
            return
        }
        val args = FloatArray(5) { buffer.float }
        if (navigationDashboardActive &&
            (type == CONTROL_TAP || type == CONTROL_SWIPE ||
                type == CONTROL_LONG_PRESS)
        ) {
            handleDashboardControl(type, args)
            return
        }

        when (type) {
            CONTROL_PAN -> {
                if (smartEnabled) {
                    smartController.panByLcdPixels(args[0], args[1])
                } else {
                    viewport.panByLcdPixels(args[0], args[1])
                }
                forceKeyframe = true
            }
            CONTROL_ZOOM -> {
                if (smartEnabled) {
                    smartController.zoomBy(args[0])
                } else {
                    viewport.zoomBy(args[0], args[1], args[2])
                }
                forceKeyframe = true
            }
            CONTROL_RESET -> {
                if (smartEnabled) smartController.reset() else viewport.reset()
                forceKeyframe = true
                status = "视野已复位"
            }
            CONTROL_TAP -> dispatchRemoteGesture(
                type = "单击",
                viewportVersion = viewportVersion,
                startX = args[0],
                startY = args[1],
                endX = args[0],
                endY = args[1],
                durationMs = 60L
            )
            CONTROL_SWIPE -> dispatchRemoteGesture(
                type = "滑动",
                viewportVersion = viewportVersion,
                startX = args[0],
                startY = args[1],
                endX = args[2],
                endY = args[3],
                durationMs = args[4].roundToInt().toLong().coerceIn(120L, 2000L)
            )
            CONTROL_LONG_PRESS -> dispatchRemoteGesture(
                type = "长按",
                viewportVersion = viewportVersion,
                startX = args[0],
                startY = args[1],
                endX = args[0],
                endY = args[1],
                durationMs = args[2].roundToInt().toLong().coerceIn(600L, 1500L)
            )
            CONTROL_MODE_SWITCH -> {
                vibrateModeSwitch()
                status = if (args[0] >= 0.5f) "控制模式：手势直接操作手机"
                else "视野模式：拖动查看画面"
            }
            CONTROL_REQUEST_KEYFRAME -> {
                repairRequested.set(true)
                forceKeyframe = true
                Log.i(
                    "ESP32MirrorRepair",
                    "repair request received seq=$controlSequence"
                )
                if (sending.compareAndSet(false, true)) {
                    status = "检测到缺块，正在修复画面"
                    sender.execute { sendFrame() }
                }
            }
        }
    }

    private fun handleDashboardControl(type: Int, args: FloatArray) {
        val presentation = navigationDashboardPresentation ?: return
        when (type) {
            CONTROL_SWIPE -> {
                val dx = args[2] - args[0]
                if (dx > 18f) {
                    presentation.previousPage()
                } else if (dx < -18f) {
                    presentation.nextPage()
                } else {
                    return
                }
                Log.i("ESP32Companion", "dashboard page=${presentation.currentPage}")
                vibrateModeSwitch()
                forceKeyframe = true
            }
            CONTROL_TAP -> {
                if (presentation.currentPage == CompanionPage.MEDIA) {
                    val action =
                        CompanionDashboardControlGeometry.mediaControlAt(
                            args[0],
                            args[1]
                        )
                    val handled = when (action) {
                        CompanionMediaControl.PREVIOUS ->
                            MirrorNotificationListenerService.skipMediaPrevious()
                        CompanionMediaControl.PLAY_PAUSE ->
                            MirrorNotificationListenerService.toggleMediaPlayback()
                        CompanionMediaControl.NEXT ->
                            MirrorNotificationListenerService.skipMediaNext()
                        CompanionMediaControl.NONE -> false
                    }
                    if (handled) {
                        vibrateModeSwitch()
                    }
                }
            }
            CONTROL_LONG_PRESS -> {
                if (presentation.currentPage == CompanionPage.MEDIA) {
                    if (MirrorNotificationListenerService.skipMediaNext()) {
                        vibrateModeSwitch()
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateModeSwitch() {
        try {
            val vibrator =
                if (Build.VERSION.SDK_INT >= 31) {
                    val manager = getSystemService(
                        Context.VIBRATOR_MANAGER_SERVICE
                    ) as VibratorManager
                    manager.defaultVibrator
                } else {
                    getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        90L,
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )
            } else {
                vibrator.vibrate(90L)
            }
        } catch (error: Exception) {
            Log.w(
                "ESP32MirrorControl",
                "mode switch vibration failed: ${error.message}"
            )
        }
    }

    private fun dispatchRemoteGesture(
        type: String,
        viewportVersion: Int,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ) {
        val currentVersion =
            if (smartEnabled) smartController.snapshot().version
            else viewport.currentVersion()
        if (!ViewportVersionGuard.accepts(viewportVersion, currentVersion)) {
            Log.w(
                "ESP32MirrorControl",
                "drop stale $type gesture: packet_v=$viewportVersion current_v=$currentVersion"
            )
            return
        }
        val sourceWidth = captureImageWidth
        val sourceHeight = captureImageHeight
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        val sourceStart: Float
        val sourceStartY: Float
        val sourceEnd: Float
        val sourceEndY: Float
        if (smartEnabled) {
            val mapped = ViewportGestureMapper.map(
                smartController.snapshot(),
                startX,
                startY,
                endX,
                endY,
                sourceWidth,
                sourceHeight
            )
            if (mapped == null) {
                status = "忽略智能取景圆外或跨区域手势"
                return
            }
            sourceStart = mapped.start.x
            sourceStartY = mapped.start.y
            sourceEnd = mapped.end.x
            sourceEndY = mapped.end.y
        } else {
            val snapshot = viewport.snapshot(sourceWidth, sourceHeight)
            val start = snapshot.sourcePointForLcd(startX, startY) ?: return
            val end = snapshot.sourcePointForLcd(endX, endY) ?: start
            sourceStart = start.x
            sourceStartY = start.y
            sourceEnd = end.x
            sourceEndY = end.y
        }
        val (screenWidth, screenHeight) = currentScreenSize()
        val scaleX = screenWidth.toFloat() / sourceWidth
        val scaleY = screenHeight.toFloat() / sourceHeight
        val sx = (sourceStart * scaleX).coerceIn(0.0f, screenWidth - 1.0f)
        val sy = (sourceStartY * scaleY).coerceIn(0.0f, screenHeight - 1.0f)
        val ex = (sourceEnd * scaleX).coerceIn(0.0f, screenWidth - 1.0f)
        val ey = (sourceEndY * scaleY).coerceIn(0.0f, screenHeight - 1.0f)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex + 0.1f, ey + 0.1f)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(40L, 2000L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        if (!MirrorAccessibilityService.dispatch(gesture)) {
            status = "远程${type}失败：请在手机开启无障碍权限"
            return
        }
        status = "手机$type (${sx.roundToInt()}, ${sy.roundToInt()})"
    }

    private fun startForegroundMirroring() {
        startForegroundWith(
            "Streaming to $host:$port",
            streamingForegroundType()
        )
    }

    private fun startNavigationForeground() {
        startForegroundWith(
            "导航副屏运行中",
            streamingForegroundType()
        )
    }

    private fun streamingForegroundType(): Int =
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }

    private fun startForegroundWith(text: String, foregroundType: Int) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    "Screen mirror",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder =
            if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder
            .setContentTitle("moto助手")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "停止", stopIntent).build())
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, foregroundType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        val wasRunning = running
        running = false
        navigationDashboardEnabled = false
        navigationDashboardForced = false
        amapBroadcastProvider?.stop()
        amapBroadcastProvider = null
        releaseNavigationDashboardResources()
        navigationDashboardStatus = "未启用"
        if (navigationModeActive) {
            sendNavigation(NavigationUpdate.inactive())
        }
        if (wasRunning) {
            status = "已停止"
        }
        retryHandler.removeCallbacks(connectRetry)
        try {
            displayManager?.unregisterDisplayListener(displayListener)
            if (screenStateReceiverRegistered) {
                unregisterReceiver(screenStateReceiver)
                screenStateReceiverRegistered = false
            }
            virtualDisplay?.release()
            imageReader?.close()
            projectionCallback?.let { projection?.unregisterCallback(it) }
            projection?.stop()
        } catch (_: Exception) {
        }
        udpSocket?.close()
        udpSocket = null
        controlSocket?.close()
        controlSocket = null
        navigationSocket?.close()
        navigationSocket = null
        udpAddress = null
        resolvedHost = null
        captureThread?.quitSafely()
        captureHandler = null
        captureThread = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        sender.shutdownNow()
        controlExecutor.shutdownNow()
        heartbeatExecutor.shutdownNow()
        synchronized(transmittedPreviewLock) {
            transmittedPreviewBitmap?.recycle()
            transmittedPreviewBitmap = null
            lastTransmittedPreviewAt = 0L
        }
        if (activeService === this) {
            activeService = null
        }
        super.onDestroy()
    }

    override fun dump(
        fd: FileDescriptor,
        writer: PrintWriter,
        args: Array<out String>?
    ) {
        val now = SystemClock.elapsedRealtime()
        val navigation = navigationCoordinator.snapshot(now)
        writer.println(
            "navigation.active=${navigation.active && !navigation.isStale(now)} " +
                "source=${navigation.source} phase=${navigation.phase} " +
                "maneuver=${navigation.maneuver} " +
                "nextDistance=${navigation.maneuverDistanceMeters} " +
                "remainingDistance=${navigation.remainingDistanceMeters} " +
                "remainingSeconds=${navigation.remainingDurationSeconds} " +
                "speed=${navigation.currentSpeedKph} " +
                "road=${navigation.currentRoad} nextRoad=${navigation.nextRoad} " +
                "updatedAt=${navigation.updatedAtElapsedMs} now=$now " +
                "stale=${navigation.isStale(now)}"
        )
        writer.println(
            "dashboard.active=$navigationDashboardActive " +
                "dashboard.enabled=$navigationDashboardEnabled " +
                "dashboard.forced=$navigationDashboardForced " +
                "dashboard.status=$navigationDashboardStatus"
        )
        navigation.laneGuidance.firstOrNull()?.let { lane ->
            writer.println(
                "lanes.count=${lane.laneDirections.size} " +
                    "lanes.icons=${lane.laneIconIds} " +
                    "lanes.directions=${lane.laneDirections} " +
                    "lanes.recommended=${lane.recommendedIndices} " +
                    "lanes.raw=${lane.rawText}"
            )
        }
        writer.println(MirrorNotificationListenerService.diagnostics())
        super.dump(fd, writer, args)
    }
}
