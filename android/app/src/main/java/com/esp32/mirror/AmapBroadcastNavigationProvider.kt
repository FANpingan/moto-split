package com.esp32.mirror

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log

class AmapBroadcastNavigationProvider(
    private val context: Context
) : BroadcastReceiver(), NavigationDataProvider {
    override val source: NavigationSource = NavigationSource.AMAP_BROADCAST

    private var listener: ((NavigationState) -> Unit)? = null
    private var registered = false
    private var current = NavigationState()
    private var packetCount = 0L
    private var lastSignature = ""
    private var lastDeliveredAt = 0L
    private val debugLogging =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    override fun start(listener: (NavigationState) -> Unit) {
        this.listener = listener
        if (registered) return
        val filter = IntentFilter().apply {
            AmapBroadcastParser.AMAP_ACTIONS.forEach(::addAction)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(this, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(this, filter)
        }
        registered = true
    }

    override fun stop() {
        listener = null
        if (!registered) return
        runCatching { context.unregisterReceiver(this) }
        registered = false
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in AmapBroadcastParser.AMAP_ACTIONS) return
        val extras = runCatching { intent.extras }.getOrNull() ?: return
        val rawValues = runCatching {
            extras.keySet().associateWith { key ->
                runCatching { extras.get(key) }.getOrNull()
            }
        }.getOrNull() ?: return
        val values = if (rawValues.containsKey(AmapBroadcastParser.KEY_TYPE)) {
            rawValues
        } else {
            val inferred = AmapBroadcastParser.inferKeyType(action) ?: return
            rawValues + (AmapBroadcastParser.KEY_TYPE to inferred)
        }
        val now = SystemClock.elapsedRealtime()
        val parsed = AmapBroadcastParser.parse(values, current, now) ?: return
        current = parsed.state
        logPacket(parsed.keyType, values)

        val signature = parsed.state.contentSignature()
        if (signature != lastSignature ||
            now - lastDeliveredAt >= MAX_DELIVERY_INTERVAL_MS
        ) {
            if (signature != lastSignature) {
                NavigationMonitorRepository.recordBroadcast(
                    System.currentTimeMillis(),
                    parsed.state,
                    values
                )
            }
            lastSignature = signature
            lastDeliveredAt = now
            listener?.invoke(parsed.state)
        }
    }

    private fun logPacket(keyType: Int, values: Map<String, Any?>) {
        if (!debugLogging) return
        packetCount++
        if (packetCount > 8 && packetCount % 30L != 0L) return
        val summary = values.entries.joinToString(" | ") { (key, value) ->
            val type = value?.javaClass?.simpleName ?: "null"
            val text = when (value) {
                is Array<*> -> value.contentToString()
                is IntArray -> value.contentToString()
                is ByteArray -> value.contentToString()
                else -> value.toString()
            }.take(160)
            "$key=$text($type)"
        }
        Log.i("AmapBroadcast", "keyType=$keyType $summary")
    }

    companion object {
        private const val MAX_DELIVERY_INTERVAL_MS = 2_000L
    }
}
