package com.esp32.mirror

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

enum class AmapLinkState {
    IDLE,
    BINDING,
    AUTHENTICATING,
    REGISTERED,
    FAILED
}

class AmapLinkNavigationProvider(
    private val context: Context
) : NavigationDataProvider {
    override val source: NavigationSource = NavigationSource.AMAP_LINK

    private var listener: ((NavigationState) -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private val reconnectCount = AtomicInteger()
    private var bound = false
    private var bindRequested = false
    private var retryScheduled = false
    private var attempts = 0
    private var stopping = false
    private var remote: IBinder? = null
    private var callback: LinkCallback? = null
    private var token = ""
    private var current = NavigationState()

    @Volatile
    var state: AmapLinkState = AmapLinkState.IDLE
        private set

    @Volatile
    var status: String = "高德 LinkSDK 未启动"
        private set

    @Volatile
    var lastFrameType: Int? = null
        private set

    val frameCount: Long get() = frames.get()
    private val frames = AtomicLong()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (stopping || service == null) return
            remote = service
            bound = true
            handshake(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            lost("高德导航服务断开")
        }

        override fun onBindingDied(name: ComponentName?) {
            lost("高德导航服务绑定失效")
        }

        override fun onNullBinding(name: ComponentName?) {
            lost("高德导航服务返回空绑定")
        }
    }

    override fun start(listener: (NavigationState) -> Unit) {
        this.listener = listener
        if (bindRequested && !stopping) return
        stopping = false
        val version = runCatching {
            context.packageManager.getPackageInfo(PACKAGE, 0).versionName
        }.getOrNull()
        if (version == null) {
            fail("未安装高德地图")
            return
        }
        frames.set(0)
        lastFrameType = null
        current = NavigationState()
        setState(
            AmapLinkState.BINDING,
            "正在绑定高德导航服务 $version"
        )
        bind()
    }

    override fun stop() {
        stopping = true
        generation.incrementAndGet()
        handler.removeCallbacksAndMessages(null)
        retryScheduled = false
        callback?.let { cb ->
            remote?.let { service ->
                runCatching { callBinder(service, TX_UNREGISTER, cb) }
            }
        }
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        bindRequested = false
        remote = null
        callback = null
        token = ""
        listener = null
        setState(AmapLinkState.IDLE, "高德 LinkSDK 已停止")
    }

    private fun bind() {
        if (bindRequested || stopping) return
        generation.incrementAndGet()
        val intent = Intent(ACTION).setComponent(
            ComponentName(PACKAGE, SERVICE)
        )
        val ok = runCatching {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrElse {
            fail("绑定失败：${it.javaClass.simpleName}")
            false
        }
        bindRequested = ok
        if (!ok && state != AmapLinkState.FAILED) {
            fail("系统拒绝绑定高德导航服务")
        }
    }

    private fun handshake(service: IBinder) {
        val runGeneration = generation.get()
        Thread({
            try {
                if (stopping || runGeneration != generation.get()) {
                    return@Thread
                }
                setState(
                    AmapLinkState.AUTHENTICATING,
                    "已连接高德服务，正在认证"
                )
                val auth = JSONObject(
                    callString(service, TX_AUTHENTICATE, null) ?: "{}"
                )
                if (auth.optString("status") != "success") {
                    fail(
                        "认证失败：" +
                            auth.optString("status", "unknown")
                    )
                    return@Thread
                }
                token = auth.optJSONObject("data")
                    ?.optString("token")
                    .orEmpty()
                val nextCallback = LinkCallback(runGeneration)
                callback = nextCallback
                if (!callBinder(service, TX_REGISTER, nextCallback)) {
                    fail("高德服务拒绝注册导航回调")
                    return@Thread
                }
                if (stopping || runGeneration != generation.get()) {
                    return@Thread
                }
                attempts = 0
                reconnectCount.set(0)
                retryScheduled = false
                setState(
                    AmapLinkState.REGISTERED,
                    "高德 LinkSDK 已注册 · 等待真实导航"
                )
                for (command in intArrayOf(7, 5)) {
                    val request = JSONObject()
                        .put("cmd", command)
                        .put(
                            "requestId",
                            (System.nanoTime() % 900_000 + 100_000)
                                .toInt()
                        )
                        .put("token", token)
                        .put(
                            "sessionId",
                            "moto-$command-${System.nanoTime()}"
                        )
                    callString(
                        service,
                        TX_EXECUTE,
                        request.toString()
                    )
                }
            } catch (error: Throwable) {
                fail(
                    "握手失败：${error.javaClass.simpleName}"
                )
            }
        }, "moto-amap-link").start()
    }

    private fun lost(reason: String) {
        if (stopping) return
        generation.incrementAndGet()
        bound = false
        bindRequested = false
        remote = null
        callback = null
        token = ""
        reconnectCount.incrementAndGet()
        fail(reason)
    }

    private fun fail(message: String) {
        setState(AmapLinkState.FAILED, message)
        scheduleRetry()
    }

    private fun scheduleRetry() {
        if (stopping || retryScheduled) return
        retryScheduled = true
        attempts++
        val delay = when (attempts.coerceAtLeast(1)) {
            1 -> 3_000L
            2 -> 6_000L
            3 -> 12_000L
            else -> 60_000L
        }
        handler.postDelayed({
            retryScheduled = false
            if (!stopping) {
                bindRequested = false
                if (bound) runCatching {
                    context.unbindService(connection)
                }
                bound = false
                bind()
            }
        }, delay)
    }

    private fun onPayload(raw: String) {
        AmapLinkTrafficDiagnostics.inspect(raw)
        val parsed = runCatching {
            AmapLinkFrameParser.parse(raw)
        }.onFailure {
            Log.w(
                "AmapTrafficDiag",
                "LinkSDK payload parse failed raw=${raw.take(2_000)}",
                it
            )
        }.getOrNull() ?: return
        lastFrameType = parsed.frameTypes.firstOrNull()
        frames.incrementAndGet()
        var changed = false
        for (frame in parsed.frames) {
            val now = SystemClock.elapsedRealtime()
            current = when (frame) {
                is AmapLinkFrame.Navigation ->
                    AmapLinkFrameParser.stateForNavigation(
                        frame.value,
                        current,
                        now
                    )
                is AmapLinkFrame.Lanes ->
                    AmapLinkFrameParser.stateForLanes(
                        frame.value,
                        current,
                        now
                    ).also {
                        val lanes = it.laneGuidance.firstOrNull()
                        Log.i(
                            "AmapLaneRaw",
                            "laneCount=${frame.value.laneCount} " +
                                "backLane=${frame.value.backLane} " +
                                "backLaneType=${frame.value.backLaneType} " +
                                "frontLane=${frame.value.frontLane} " +
                                "frontLaneType=${frame.value.frontLaneType} " +
                                "optimalLane=${frame.value.optimalLane}"
                        )
                        Log.i(
                            "AmapLaneMap",
                            "lanes=${lanes?.laneDirections} " +
                                "recommended=${lanes?.recommendedIndices}"
                        )
                    }
                is AmapLinkFrame.LocationSpeed ->
                    AmapLinkFrameParser.stateForLocationSpeed(
                        frame.speedKph,
                        current,
                        now
                    )
                is AmapLinkFrame.TrafficLight ->
                    AmapLinkFrameParser.stateForTrafficLight(
                        frame.value,
                        current,
                        now
                    ).also {
                        Log.i(
                            "AmapTrafficLight",
                            "status=${frame.value.rawStatus} " +
                                "seconds=${frame.value.remainSeconds} " +
                                "mainAction=${frame.value.mainAction} " +
                                "showType=${frame.value.showType} " +
                                "remainDis=${frame.value.remainDistanceMeters} " +
                                "color=${it.trafficLight?.color}"
                        )
                    }
                is AmapLinkFrame.TrafficSummary ->
                    AmapLinkFrameParser.stateForTrafficSummary(
                        frame.remaining,
                        current,
                        now
                    )
                AmapLinkFrame.Stopped ->
                    AmapLinkFrameParser.stoppedState(current, now)
            }
            changed = true
            NavigationMonitorRepository.recordAmapLink(
                receivedAtWallMs = System.currentTimeMillis(),
                state = current,
                frameType = parsed.frameTypes.firstOrNull(),
                rawPayload = raw
            )
            listener?.invoke(current)
        }
        if (changed) {
            status = when {
                !current.active -> "高德导航已结束"
                current.nextRoad.isNotBlank() ->
                    "${current.nextRoad} · ${frameCount} 帧"
                else -> "已收到高德导航帧 ${frameCount}"
            }
        }
    }

    private fun callString(
        service: IBinder,
        code: Int,
        argument: String?
    ): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(CONTROL)
            if (argument != null) data.writeString(argument)
            service.transact(code, data, reply, 0)
            reply.readException()
            reply.readString()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun callBinder(
        service: IBinder,
        code: Int,
        callback: IBinder
    ): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(CONTROL)
            data.writeStrongBinder(callback)
            service.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt() != 0
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private inner class LinkCallback(
        private val callbackGeneration: Int
    ) : Binder(), IInterface {
        init {
            attachInterface(this, CALLBACK)
        }

        override fun asBinder(): IBinder = this

        override fun onTransact(
            code: Int,
            data: Parcel,
            reply: Parcel?,
            flags: Int
        ): Boolean {
            if (stopping || callbackGeneration != generation.get()) {
                return true
            }
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(CALLBACK)
                return true
            }
            if (code != 1 && code != 2) return false
            try {
                data.enforceInterface(CALLBACK)
                val payload = if (code == 1) {
                    data.readString()
                } else {
                    val metadata = data.readString()
                    val hasFd = data.readInt() != 0
                    val fd = if (hasFd) {
                        ParcelFileDescriptor.CREATOR
                            .createFromParcel(data)
                    } else {
                        null
                    }
                    try {
                        fd?.let(::readFd) ?: metadata
                    } finally {
                        runCatching { fd?.close() }
                    }
                }
                if (!payload.isNullOrBlank()) {
                    onPayload(decodeEnvelope(payload))
                }
            } catch (_: Throwable) {
                // Keep malformed Binder payloads from crashing the callback thread.
            }
            return true
        }
    }

    private fun readFd(fd: ParcelFileDescriptor): String? =
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > MAX_BYTES) return null
                output.write(buffer, 0, read)
            }
            output.toByteArray().toString(StandardCharsets.UTF_8)
        }

    private fun decodeEnvelope(raw: String): String {
        if (!raw.startsWith("{") || !raw.contains("\"encrypted\"")) {
            return raw
        }
        val envelope = JSONObject(raw)
        if (!envelope.optBoolean("encrypted", false)) return raw
        val bytes = Base64.decode(
            envelope.getString("content"),
            Base64.DEFAULT
        )
        val buffer = ByteBuffer.wrap(bytes)
        val aadLength = buffer.int
        if (aadLength < 0 || aadLength > 1024 ||
            buffer.remaining() < aadLength + 4
        ) {
            throw IllegalArgumentException("invalid AAD length")
        }
        val aad = ByteArray(aadLength).also(buffer::get)
        val keyLength = buffer.int
        if ((keyLength != 16 && keyLength != 24 &&
                keyLength != 32) ||
            buffer.remaining() < keyLength + 28
        ) {
            throw IllegalArgumentException("invalid key length")
        }
        val key = ByteArray(keyLength).also(buffer::get)
        val nonce = ByteArray(12).also(buffer::get)
        val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, nonce)
        )
        cipher.updateAAD(aad)
        return String(
            cipher.doFinal(encrypted),
            StandardCharsets.UTF_8
        )
    }

    private fun setState(
        next: AmapLinkState,
        detail: String
    ) {
        state = next
        status = detail.take(240)
        Log.i("AmapLink", "$next: $status")
    }

    companion object {
        private const val PACKAGE = "com.autonavi.minimap"
        private const val SERVICE =
            "com.amap.bundle.wearable.connect.glass.AmapLinkService"
        private const val ACTION =
            "com.autonavi.minimap.service.NAVIGATION_SERVICE"
        private const val CONTROL =
            "com.amap.linksdk.aidldefine.ILinkSdkControl"
        private const val CALLBACK =
            "com.amap.linksdk.aidldefine.ILinkSdkCallback"
        private const val TX_AUTHENTICATE = 1
        private const val TX_EXECUTE = 2
        private const val TX_REGISTER = 3
        private const val TX_UNREGISTER = 4
        private const val MAX_BYTES = 4 * 1024 * 1024
    }
}
