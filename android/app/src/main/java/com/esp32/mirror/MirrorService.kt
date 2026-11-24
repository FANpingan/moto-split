package com.esp32.mirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import android.util.Log
import android.view.WindowManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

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
        private const val TILE_RECORD_BYTES = 4 + TILE_DATA_BYTES
        private const val UDP_PROTOCOL_VERSION = 3
        private const val UDP_HEADER_SIZE = 20
        private const val UDP_MAX_PAYLOAD = 1280
        private const val DATAGRAM_PAUSE_MS = 2L
        private const val KEYFRAME_INTERVAL_FRAMES = 60
        private const val PIXEL_FORMAT_RGB565 = 1
        private const val PIXEL_FORMAT_RGB332 = 2
        private const val CAPTURE_WIDTH = 480
        private const val MIN_FRAME_INTERVAL_MS = 50L
        private const val VERTICAL_OFFSET_FRACTION = 0.02f
        @Volatile var running = false
            private set
        @Volatile var status = "未启动"
            private set
    }

    private val sender = Executors.newSingleThreadExecutor()
    private val sending = AtomicBoolean(false)
    private val retryHandler = Handler(Looper.getMainLooper())
    private val connectRetry = object : Runnable {
        override fun run() {
            if (!running) return
            sender.execute {
                if (!running) return@execute
                try {
                    if (ensureConnected()) forceKeyframe = true
                    status = "已连接 ESP32，等待第一帧"
                } catch (error: Exception) {
                    status = "连接失败：${error.message ?: error.javaClass.simpleName}"
                    retryHandler.postDelayed(this, 1000)
                }
            }
        }
    }
    private val pixels = IntArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val currentRgb565 = ShortArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val previousRgb565 = ShortArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val currentRgb332 = ByteArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val previousRgb332 = ByteArray(OUTPUT_SIZE * OUTPUT_SIZE)
    private val packet = ByteArray(4 + TILE_COUNT * TILE_RECORD_BYTES)
    private val udpPacket = ByteArray(UDP_HEADER_SIZE + UDP_MAX_PAYLOAD)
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
    private var captureBitmap: Bitmap? = null

    private lateinit var projection: MediaProjection
    private lateinit var projectionCallback: MediaProjection.Callback
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var udpSocket: DatagramSocket? = null
    private var udpAddress: InetAddress? = null
    private var resolvedHost: String? = null
    private var host = "192.168.4.1"
    private var port = 81
    private var centerCrop = false
    private var swapRedBlue = false
    private var fastMode = true
    private var sequence = 0
    private var lastFrameAt = 0L
    private var consecutiveFailures = 0
    private var hasPreviousFrame = false
    private var forceKeyframe = true
    private var processedFrames = 0L
    private var sentFrames = 0L
    private var totalProcessMs = 0L
    private var totalSendMs = 0L
    private var totalRecords = 0L
    private var framesSinceKeyframe = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY

        host = intent?.getStringExtra("host")?.trim().orEmpty().ifEmpty { "192.168.4.1" }
        port = intent?.getIntExtra("port", 81)?.coerceIn(1, 65535) ?: 81
        centerCrop = intent?.getBooleanExtra("crop", true) ?: true
        swapRedBlue = intent?.getBooleanExtra("swap_rb", false) ?: false
        fastMode = intent?.getBooleanExtra("fast_mode", true) ?: true
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>("resultData")
        if (resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundMirroring()
        running = true
        status = "正在启动屏幕采集..."
        consecutiveFailures = 0
        hasPreviousFrame = false
        forceKeyframe = true
        framesSinceKeyframe = 0

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "esp32mirror:capture").apply {
            acquire()
        }
        val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            "esp32mirror:wifi"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = projectionManager.getMediaProjection(resultCode, resultData)
            ?: run {
                stopSelf()
                return START_NOT_STICKY
            }
        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }
        projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

        try {
            startCapture()
        } catch (error: Exception) {
            status = "屏幕采集启动失败：${error.message ?: error.javaClass.simpleName}"
            stopSelf()
            return START_NOT_STICKY
        }

        startConnectionRetry()
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val metrics = if (Build.VERSION.SDK_INT >= 30) {
            val manager = getSystemService(WINDOW_SERVICE) as WindowManager
            val bounds = manager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val metrics = resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }
        val sourceWidth = CAPTURE_WIDTH.coerceAtMost(metrics.first)
        val sourceHeight = max(
            2,
            (metrics.second.toLong() * sourceWidth / metrics.first).toInt()
        )

        captureThread = HandlerThread("screen-capture").also { it.start() }
        captureHandler = Handler(requireNotNull(captureThread).looper)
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
            try {
                processImage(image)
            } catch (error: Exception) {
                sending.set(false)
                status = "画面处理失败：${error.message ?: error.javaClass.simpleName}"
            }
        }, captureHandler)

        virtualDisplay = projection.createVirtualDisplay(
            "ESP32Mirror",
            sourceWidth,
            sourceHeight,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
    }

    private fun processImage(image: Image) {
        val processStartedAt = android.os.SystemClock.elapsedRealtime()
        var handedOff = false
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!sending.compareAndSet(false, true)) return
            if (now - lastFrameAt < MIN_FRAME_INTERVAL_MS) {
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
            val padded = captureBitmap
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
            padded.copyPixelsFromBuffer(plane.buffer)

            outputCanvas.drawColor(Color.BLACK)
            val fitScale = min(
                OUTPUT_SIZE.toFloat() / width,
                OUTPUT_SIZE.toFloat() / height
            )
            val fillScale = max(
                OUTPUT_SIZE.toFloat() / width,
                OUTPUT_SIZE.toFloat() / height
            )
            val scale = if (centerCrop) fillScale else fitScale
            val drawWidth = (width * scale).toInt()
            val drawHeight = (height * scale).toInt()
            val left = (OUTPUT_SIZE - drawWidth) / 2
            val verticalOffset =
                (OUTPUT_SIZE * VERTICAL_OFFSET_FRACTION).toInt()
            val top = (OUTPUT_SIZE - drawHeight) / 2 + verticalOffset
            sourceRect.set(0, 0, width, height)
            destinationRect.set(left, top, left + drawWidth, top + drawHeight)
            outputCanvas.drawBitmap(
                padded,
                sourceRect,
                destinationRect,
                paint
            )

            outputBitmap.getPixels(
                pixels,
                0,
                OUTPUT_SIZE,
                0,
                0,
                OUTPUT_SIZE,
                OUTPUT_SIZE
            )
            if (swapRedBlue) {
                for (index in pixels.indices) {
                    val color = pixels[index]
                    val r = color and 0xFF
                    val g = (color shr 8) and 0xFF
                    val b = (color shr 16) and 0xFF
                    if (fastMode) {
                        currentRgb332[index] =
                            (((r shr 5) shl 5) or ((g shr 5) shl 2) or
                                (b shr 6)).toByte()
                    } else {
                        val value =
                            ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
                        currentRgb565[index] = value.toShort()
                    }
                }
            } else {
                for (index in pixels.indices) {
                    val color = pixels[index]
                    val r = (color shr 16) and 0xFF
                    val g = (color shr 8) and 0xFF
                    val b = color and 0xFF
                    if (fastMode) {
                        currentRgb332[index] =
                            (((r shr 5) shl 5) or ((g shr 5) shl 2) or
                                (b shr 6)).toByte()
                    } else {
                        val value =
                            ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
                        currentRgb565[index] = value.toShort()
                    }
                }
            }

            handedOff = true
            processedFrames++
            totalProcessMs +=
                android.os.SystemClock.elapsedRealtime() - processStartedAt
            sender.execute { sendFrame() }
        } finally {
            if (!handedOff) sending.set(false)
            image.close()
        }
    }

    private fun ensureConnected(): Boolean {
        var created = false
        val existing = udpSocket
        if (existing == null || existing.isClosed) {
            status = "正在建立 UDP 极速链路"
            udpSocket = DatagramSocket()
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
        val sendStartedAt = android.os.SystemClock.elapsedRealtime()
        try {
            if (ensureConnected()) forceKeyframe = true
            val fullFrame =
                forceKeyframe || !hasPreviousFrame ||
                    framesSinceKeyframe >= KEYFRAME_INTERVAL_FRAMES
            val pixelFormat =
                if (fastMode) PIXEL_FORMAT_RGB332 else PIXEL_FORMAT_RGB565
            var recordCount = 0
            var packetOffset = 4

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

                    packet[packetOffset++] = x.toByte()
                    packet[packetOffset++] = y.toByte()
                    packet[packetOffset++] = TILE_SIZE.toByte()
                    packet[packetOffset++] = TILE_SIZE.toByte()
                    if (fastMode) {
                        for (row in 0 until TILE_SIZE) {
                            val source = (y + row) * OUTPUT_SIZE + x
                            for (column in 0 until TILE_SIZE) {
                                packet[packetOffset++] =
                                    currentRgb332[source + column]
                            }
                        }
                    } else {
                        for (row in 0 until TILE_SIZE) {
                            val source = (y + row) * OUTPUT_SIZE + x
                            for (column in 0 until TILE_SIZE) {
                                val value =
                                    currentRgb565[source + column].toInt()
                                packet[packetOffset++] =
                                    (value ushr 8).toByte()
                                packet[packetOffset++] = value.toByte()
                            }
                        }
                    }
                    recordCount++
                }
            }

            if (recordCount == 0) {
                status = "传屏中，画面无变化"
                return
            }

            ByteBuffer.wrap(packet)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0, recordCount)
            val tileRecordBytes =
                if (fastMode) TILE_SIZE * TILE_SIZE + 4
                else TILE_SIZE * TILE_SIZE * 2 + 4
            val recordsPerDatagram =
                (UDP_MAX_PAYLOAD / tileRecordBytes).coerceAtLeast(1)
            val datagramCount =
                (recordCount + recordsPerDatagram - 1) / recordsPerDatagram
            val socket = requireNotNull(udpSocket)
            val address = requireNotNull(udpAddress)
            val datagram =
                DatagramPacket(udpPacket, UDP_HEADER_SIZE, address, port)

            for (datagramIndex in 0 until datagramCount) {
                val firstRecord = datagramIndex * recordsPerDatagram
                val recordsInDatagram =
                    min(recordsPerDatagram, recordCount - firstRecord)
                val payloadSize = recordsInDatagram * tileRecordBytes
                ByteBuffer.wrap(udpPacket)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(byteArrayOf(
                        'M'.code.toByte(), 'I'.code.toByte(),
                        'R'.code.toByte(), 'U'.code.toByte()
                    ))
                    .putShort(UDP_PROTOCOL_VERSION.toShort())
                    .putShort(pixelFormat.toShort())
                    .putInt(sequence)
                    .put(datagramIndex.toByte())
                    .put(datagramCount.toByte())
                    .putShort(recordsInDatagram.toShort())
                    .putInt(payloadSize)
                System.arraycopy(
                    packet,
                    4 + firstRecord * tileRecordBytes,
                    udpPacket,
                    UDP_HEADER_SIZE,
                    payloadSize
                )
                datagram.length = UDP_HEADER_SIZE + payloadSize
                socket.send(datagram)
                if (fullFrame) {
                    socket.send(datagram)
                }
                if (datagramIndex + 1 < datagramCount) {
                    android.os.SystemClock.sleep(DATAGRAM_PAUSE_MS)
                }
            }
            sequence++
            framesSinceKeyframe = if (fullFrame) 0 else framesSinceKeyframe + 1

            if (fastMode) {
                currentRgb332.copyInto(previousRgb332)
            } else {
                currentRgb565.copyInto(previousRgb565)
            }
            hasPreviousFrame = true
            forceKeyframe = false
            consecutiveFailures = 0
            sentFrames++
            totalRecords += recordCount
            totalSendMs +=
                android.os.SystemClock.elapsedRealtime() - sendStartedAt
            val mode = if (fastMode) "8位" else "16位"
            status = "UDP 聚合传屏，第 $sequence 帧，${recordCount} 块，$mode"
            if (sentFrames % 20L == 0L) {
                Log.i(
                    "ESP32MirrorStats",
                    "processed=$processedFrames sent=$sentFrames " +
                        "avgProcessMs=${totalProcessMs / processedFrames} " +
                        "avgSendMs=${totalSendMs / sentFrames} " +
                        "avgRecords=${totalRecords / sentFrames}"
                )
            }
        } catch (error: Exception) {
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

    private fun startForegroundMirroring() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Screen mirror", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("ESP32 Screen Mirror")
            .setContentText("Streaming to $host:$port")
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        running = false
        status = "已停止"
        retryHandler.removeCallbacks(connectRetry)
        try {
            virtualDisplay?.release()
            imageReader?.close()
            projection.unregisterCallback(projectionCallback)
            projection.stop()
        } catch (_: Exception) {
        }
        udpSocket?.close()
        udpSocket = null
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
        super.onDestroy()
    }
}
