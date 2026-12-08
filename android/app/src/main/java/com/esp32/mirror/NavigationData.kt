package com.esp32.mirror

import kotlin.math.ceil

enum class NavigationSource {
    AMAP_LINK,
    AMAP_BROADCAST,
    NOTIFICATION,
    NONE
}

enum class NavigationPhase {
    WAITING,
    CRUISE,
    ACTIVE,
    REROUTING,
    FINISHED
}

enum class TrafficLightColor {
    UNKNOWN,
    RED,
    YELLOW,
    GREEN
}

enum class TrafficLightDirection {
    UNKNOWN,
    LEFT,
    STRAIGHT,
    RIGHT,
    U_TURN
}

data class LaneGuidance(
    val directions: List<Int> = emptyList(),
    val laneDirections: List<List<Int>> = emptyList(),
    val laneIconIds: List<Int> = emptyList(),
    val selectedIndex: Int = -1,
    val recommendedIndices: List<Int> = emptyList(),
    val rawText: String = ""
)

data class TrafficLightState(
    val countdownSeconds: Int,
    val direction: TrafficLightDirection,
    val color: TrafficLightColor,
    val observedAtElapsedMs: Long
) {
    fun remainingSeconds(nowElapsedMs: Long): Int? {
        val ageMs = (nowElapsedMs - observedAtElapsedMs).coerceAtLeast(0L)
        if (ageMs > TRAFFIC_LIGHT_MAX_AGE_MS) return null
        return (countdownSeconds - ageMs / 1000L).toInt().coerceAtLeast(0)
    }

    companion object {
        const val TRAFFIC_LIGHT_MAX_AGE_MS = 3_000L
    }
}

data class NavigationState(
    val active: Boolean = false,
    val phase: NavigationPhase = NavigationPhase.WAITING,
    val currentRoad: String = "",
    val nextRoad: String = "",
    val maneuver: Int = NavigationUpdate.DIRECTION_UNKNOWN,
    val maneuverDistanceMeters: Int? = null,
    val remainingDistanceMeters: Int? = null,
    val remainingDurationSeconds: Int? = null,
    val etaText: String = "",
    val currentSpeedKph: Int? = null,
    val speedLimitKph: Int? = null,
    val laneGuidance: List<LaneGuidance> = emptyList(),
    val trafficLight: TrafficLightState? = null,
    val remainingTrafficLights: Int? = null,
    val rerouting: Boolean = false,
    val source: NavigationSource = NavigationSource.NONE,
    val updatedAtElapsedMs: Long = 0L,
    val dataValid: Boolean = false
) {
    fun contentSignature(): String = buildString(160) {
        append(active).append('|')
        append(phase).append('|')
        append(currentRoad).append('|')
        append(nextRoad).append('|')
        append(maneuver).append('|')
        append(maneuverDistanceMeters).append('|')
        append(remainingDistanceMeters).append('|')
        append(remainingDurationSeconds).append('|')
        append(etaText).append('|')
        append(currentSpeedKph).append('|')
        append(speedLimitKph).append('|')
        append(laneGuidance.joinToString(";") {
            "${it.directions.joinToString(",")}:${it.selectedIndex}:" +
                "${it.laneDirections.joinToString(";") { lane -> "[" +
                    lane.joinToString(",") + "]" }}:" +
                "icons=${it.laneIconIds.joinToString(",")}:" +
                it.recommendedIndices.joinToString(",")
        }).append('|')
        append(trafficLight?.color).append('|')
        append(trafficLight?.direction).append('|')
        append(trafficLight?.countdownSeconds).append('|')
        append(remainingTrafficLights).append('|')
        append(rerouting).append('|')
        append(source)
    }

    fun isStale(nowElapsedMs: Long): Boolean {
        if (!dataValid || updatedAtElapsedMs <= 0L) return true
        val maxAge = when (source) {
            NavigationSource.AMAP_LINK -> AMAP_LINK_MAX_AGE_MS
            NavigationSource.AMAP_BROADCAST -> AMAP_BROADCAST_MAX_AGE_MS
            NavigationSource.NOTIFICATION -> NOTIFICATION_MAX_AGE_MS
            NavigationSource.NONE -> 0L
        }
        return nowElapsedMs - updatedAtElapsedMs > maxAge
    }

    fun toNavigationUpdate(nowElapsedMs: Long): NavigationUpdate {
        val lightSeconds = trafficLight?.remainingSeconds(nowElapsedMs) ?: 0
        val lightState = when (trafficLight?.color) {
            TrafficLightColor.RED -> NavigationUpdate.LIGHT_RED
            TrafficLightColor.YELLOW -> NavigationUpdate.LIGHT_YELLOW
            TrafficLightColor.GREEN -> NavigationUpdate.LIGHT_GREEN
            else -> NavigationUpdate.LIGHT_NONE
        }
        return NavigationUpdate(
            active = active && !isStale(nowElapsedMs),
            direction = maneuver,
            distanceMeters = maneuverDistanceMeters
                ?.coerceIn(0, 999_000)
                ?: 0,
            etaMinutes = remainingDurationSeconds
                ?.let { ceil(it / 60.0).toInt().coerceIn(0, 999) }
                ?: 0,
            arrived = phase == NavigationPhase.FINISHED,
            road = nextRoad.ifBlank { currentRoad }.take(40),
            lightSeconds = lightSeconds,
            lightState = lightState
        )
    }

    companion object {
        const val AMAP_LINK_MAX_AGE_MS = 6_000L
        const val AMAP_BROADCAST_MAX_AGE_MS = 6_000L
        const val NOTIFICATION_MAX_AGE_MS = 30_000L
    }
}

fun NavigationUpdate.toNavigationState(
    nowElapsedMs: Long
): NavigationState {
    val phase = if (arrived) NavigationPhase.FINISHED else NavigationPhase.ACTIVE
    return NavigationState(
        active = active && !arrived,
        phase = phase,
        nextRoad = road,
        maneuver = direction,
        maneuverDistanceMeters = distanceMeters.takeIf { it > 0 },
        remainingDurationSeconds = etaMinutes.takeIf { it > 0 }
            ?.toLong()
            ?.times(60L)
            ?.toInt(),
        trafficLight = lightSeconds.takeIf { it > 0 }?.let {
            TrafficLightState(
                countdownSeconds = it,
                direction = TrafficLightDirection.UNKNOWN,
                color = when (lightState) {
                    NavigationUpdate.LIGHT_RED -> TrafficLightColor.RED
                    NavigationUpdate.LIGHT_GREEN -> TrafficLightColor.GREEN
                    NavigationUpdate.LIGHT_YELLOW -> TrafficLightColor.YELLOW
                    else -> TrafficLightColor.UNKNOWN
                },
                observedAtElapsedMs = nowElapsedMs
            )
        },
        source = NavigationSource.NOTIFICATION,
        updatedAtElapsedMs = nowElapsedMs,
        dataValid = true
    )
}

interface NavigationDataProvider {
    val source: NavigationSource

    fun start(listener: (NavigationState) -> Unit)

    fun stop()
}
