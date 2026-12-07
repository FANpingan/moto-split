package com.esp32.mirror

import android.os.Bundle
import java.util.ArrayDeque

enum class NavigationMonitorSource(val label: String) {
    AMAP_LINK("高德 LinkSDK"),
    AMAP_NOTIFICATION("高德通知"),
    AMAP_BROADCAST("高德广播"),
    NAVIGATION_NOTIFICATION("导航通知")
}

data class NavigationMonitorField(
    val key: String,
    val type: String,
    val value: String
)

data class NavigationMonitorEvent(
    val id: Long,
    val source: NavigationMonitorSource,
    val receivedAtWallMs: Long,
    val title: String,
    val text: String,
    val state: NavigationState?,
    val fields: List<NavigationMonitorField>
)

data class NavigationMonitorSnapshot(
    val listenerConnected: Boolean,
    val activeNotificationCount: Int,
    val visiblePackages: List<String>,
    val lastPollAtElapsedMs: Long,
    val listenerError: String,
    val events: List<NavigationMonitorEvent>
) {
    val latestEvent: NavigationMonitorEvent?
        get() = events.firstOrNull()
}

/**
 * Keeps a bounded in-memory view of navigation data received by the app.
 * Notification content is intentionally never persisted to disk.
 */
object NavigationMonitorRepository {
    private const val MAX_EVENTS = 30
    private const val MAX_FIELD_VALUE = 320
    private val lock = Any()
    private val events = ArrayDeque<NavigationMonitorEvent>()
    private var nextId = 1L
    private var listenerConnected = false
    private var activeNotificationCount = 0
    private var visiblePackages = emptyList<String>()
    private var lastPollAtElapsedMs = 0L
    private var listenerError = ""

    fun setListenerConnected(connected: Boolean, error: String = "") {
        synchronized(lock) {
            listenerConnected = connected
            listenerError = error.take(240)
        }
    }

    fun recordActiveSnapshot(
        count: Int,
        packages: List<String>,
        error: String = ""
    ) {
        synchronized(lock) {
            activeNotificationCount = count.coerceAtLeast(0)
            visiblePackages = packages
                .asSequence()
                .filter(String::isNotBlank)
                .distinct()
                .sorted()
                .take(32)
                .toList()
            lastPollAtElapsedMs = android.os.SystemClock.elapsedRealtime()
            listenerError = error.take(240)
        }
    }

    fun recordNotification(
        receivedAtWallMs: Long,
        title: String,
        text: String,
        state: NavigationState?,
        fields: List<NavigationMonitorField>,
        source: NavigationMonitorSource = NavigationMonitorSource.AMAP_NOTIFICATION
    ) {
        addEvent(
            NavigationMonitorEvent(
                id = nextEventId(),
                source = source,
                receivedAtWallMs = receivedAtWallMs,
                title = title.take(160),
                text = text.take(800),
                state = state,
                fields = fields.take(48)
            )
        )
    }

    fun recordBroadcast(
        receivedAtWallMs: Long,
        state: NavigationState,
        values: Map<String, Any?>,
        source: NavigationMonitorSource = NavigationMonitorSource.AMAP_BROADCAST
    ) {
        addEvent(
            NavigationMonitorEvent(
                id = nextEventId(),
                source = source,
                receivedAtWallMs = receivedAtWallMs,
                title = "KEY_TYPE=${values["KEY_TYPE"]?.toString().orEmpty()}",
                text = state.nextRoad.ifBlank { state.currentRoad },
                state = state,
                fields = describeValues(values)
            )
        )
    }

    fun recordAmapLink(
        receivedAtWallMs: Long,
        state: NavigationState,
        frameType: Int?,
        rawPayload: String
    ) {
        addEvent(
            NavigationMonitorEvent(
                id = nextEventId(),
                source = NavigationMonitorSource.AMAP_LINK,
                receivedAtWallMs = receivedAtWallMs,
                title = "高德 LinkSDK type=${frameType ?: "--"}",
                text = state.nextRoad.ifBlank {
                    state.currentRoad
                }.ifBlank { "导航状态更新" },
                state = state,
                fields = listOf(
                    NavigationMonitorField(
                        "帧类型",
                        "Int",
                        frameType?.toString() ?: "unknown"
                    ),
                    NavigationMonitorField(
                        "当前道路",
                        "String",
                        state.currentRoad
                    ),
                    NavigationMonitorField(
                        "下一道路",
                        "String",
                        state.nextRoad
                    ),
                    NavigationMonitorField(
                        "下一转向距离",
                        "Int",
                        state.maneuverDistanceMeters?.toString()
                            ?: "null"
                    ),
                    NavigationMonitorField(
                        "原始数据",
                        "JSON",
                        rawPayload.take(MAX_FIELD_VALUE)
                    )
                )
            )
        )
    }

    fun clearEvents() {
        synchronized(lock) {
            events.clear()
        }
    }

    fun resetForTest() {
        synchronized(lock) {
            events.clear()
            nextId = 1L
            listenerConnected = false
            activeNotificationCount = 0
            visiblePackages = emptyList()
            lastPollAtElapsedMs = 0L
            listenerError = ""
        }
    }

    fun snapshot(): NavigationMonitorSnapshot = synchronized(lock) {
        NavigationMonitorSnapshot(
            listenerConnected = listenerConnected,
            activeNotificationCount = activeNotificationCount,
            visiblePackages = visiblePackages,
            lastPollAtElapsedMs = lastPollAtElapsedMs,
            listenerError = listenerError,
            events = events.toList()
        )
    }

    fun describeValues(values: Map<String, Any?>): List<NavigationMonitorField> =
        values.entries
            .sortedBy { it.key }
            .mapNotNull { (key, value) ->
                describeValue(key, value)
            }

    fun describeBundle(bundle: Bundle): List<NavigationMonitorField> =
        describeValues(
            bundle.keySet().associateWith { key ->
                runCatching { bundle.get(key) }.getOrNull()
            }
        )

    private fun addEvent(event: NavigationMonitorEvent) {
        synchronized(lock) {
            events.addFirst(event)
            while (events.size > MAX_EVENTS) {
                events.removeLast()
            }
        }
    }

    private fun nextEventId(): Long = synchronized(lock) {
        nextId++
    }

    private fun describeValue(
        key: String,
        value: Any?
    ): NavigationMonitorField? {
        if (key.contains("Icon", true) || key.contains("bitmap", true)) {
            return null
        }
        val type = value?.javaClass?.simpleName ?: "null"
        val rendered = when (value) {
            null -> "null"
            is CharSequence -> value.toString()
            is Number, is Boolean -> value.toString()
            is Array<*> -> value.contentToString()
            is IntArray -> value.contentToString()
            is LongArray -> value.contentToString()
            is ByteArray -> value.contentToString()
            is Bundle -> value.keySet().sorted().joinToString("; ") {
                "$it=${value.get(it)}"
            }
            else -> return null
        }.replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(MAX_FIELD_VALUE)
        if (rendered.isEmpty()) return null
        return NavigationMonitorField(
            key = key.take(100),
            type = type,
            value = rendered
        )
    }
}
