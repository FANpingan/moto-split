package com.esp32.mirror

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Captures LinkSDK payload types that may represent live traffic signal data.
 * This is diagnostic-only and never changes navigation state.
 */
internal object AmapLinkTrafficDiagnostics {
    private val knownTypes = setOf(4, 12, 14, 16, 21, 23, 100, 200)
    private val lastLoggedAt = HashMap<Int, Long>()
    private val lastSignature = HashMap<Int, String>()
    private var loggedTypeSet = ""

    private val trafficTerms = listOf(
        "traffic",
        "signal",
        "redlight",
        "greenlight",
        "yellowlight",
        "countdown",
        "remain_light",
        "红绿灯",
        "信号灯",
        "红灯",
        "绿灯",
        "黄灯",
        "倒计时"
    )

    @Synchronized
    fun inspect(raw: String) {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (root.optInt("bizType", -1) != AmapLinkFrameParser.BIZ_NAVIGATION) {
            return
        }
        val items = when (val value = root.opt("datas")) {
            is JSONArray -> value
            is String -> runCatching { JSONArray(value) }.getOrNull()
            else -> null
        } ?: return

        val types = buildList {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val type = item.optionalIntForDiagnostics("type") ?: continue
                add(type)
                inspectItem(type, item.opt("data"))
            }
        }
        val signature = types.distinct().sorted().joinToString(",")
        if (signature != loggedTypeSet) {
            loggedTypeSet = signature
            Log.i("AmapTrafficDiag", "LinkSDK frame types=$signature")
        }
    }

    private fun inspectItem(type: Int, rawValue: Any?) {
        val body = when (rawValue) {
            null -> ""
            is JSONObject -> rawValue.toString()
            is JSONArray -> rawValue.toString()
            else -> rawValue.toString()
        }
        val normalized = body.lowercase(Locale.ROOT)
        val unknown = type !in knownTypes
        val trafficRelated = trafficTerms.any(normalized::contains)
        if (!unknown && !trafficRelated) {
            return
        }

        val signature = "$unknown|$trafficRelated|${body.hashCode()}"
        val now = SystemClock.elapsedRealtime()
        val previousAt = lastLoggedAt[type] ?: 0L
        if (lastSignature[type] == signature && now - previousAt < 1_000L) {
            return
        }
        lastSignature[type] = signature
        lastLoggedAt[type] = now
        Log.i(
            "AmapTrafficDiag",
            "type=$type unknown=$unknown trafficRelated=$trafficRelated " +
                "data=${body.take(4_000)}"
        )
    }
}

private fun JSONObject.optionalIntForDiagnostics(name: String): Int? =
    if (!has(name) || isNull(name)) null else optInt(name)
