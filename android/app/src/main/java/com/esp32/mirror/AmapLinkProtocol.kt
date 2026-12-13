package com.esp32.mirror

import org.json.JSONArray
import org.json.JSONObject

data class AmapLinkNavigation(
    val maneuverId: Int,
    val currentRoad: String,
    val nextRoad: String,
    val segmentRemainMeters: Int,
    val routeRemainMeters: Int?,
    val routeRemainSeconds: Int?,
    val routeRemainTrafficLights: Int?,
    val currentSpeedKph: Int?
)

data class AmapLinkLaneInfo(
    val laneCount: Int,
    val backLane: List<Int>,
    val backLaneType: List<Int>,
    val frontLane: List<Int>,
    val frontLaneType: List<Int>,
    val optimalLane: List<Int>
)

data class AmapLinkTrafficLightInfo(
    val rawStatus: Int,
    val remainSeconds: Int,
    val mainAction: Int,
    val showType: Int,
    val remainDistanceMeters: Int?,
    val linkId: String
)

sealed interface AmapLinkFrame {
    data class Navigation(val value: AmapLinkNavigation) : AmapLinkFrame
    data class Lanes(val value: AmapLinkLaneInfo) : AmapLinkFrame
    data class LocationSpeed(val speedKph: Int) : AmapLinkFrame
    data class TrafficLight(
        val value: AmapLinkTrafficLightInfo
    ) : AmapLinkFrame
    data class TrafficSummary(val remaining: Int) : AmapLinkFrame
    data object Stopped : AmapLinkFrame
}

data class ParsedAmapLinkPayload(
    val bizType: Int?,
    val frameTypes: List<Int>,
    val frames: List<AmapLinkFrame>
)

/**
 * Decodes the plain JSON returned by Amap's exported LinkSDK navigation
 * service. Type 4 is live guidance; 100/200 are the only stop signals.
 */
object AmapLinkFrameParser {
    const val BIZ_NAVIGATION = 113
    const val TYPE_GUIDANCE = 4
    const val TYPE_TRAFFIC_LIGHT = 12
    const val TYPE_LANES = 14
    const val TYPE_LOCATION = 16
    const val TYPE_TRAFFIC_SUMMARY = 21
    const val TYPE_STOPPED = 100
    const val TYPE_ARRIVED = 200

    fun parse(raw: String): ParsedAmapLinkPayload {
        val root = JSONObject(raw)
        val bizType = root.optionalInt("bizType")
        if (bizType != BIZ_NAVIGATION) {
            return ParsedAmapLinkPayload(bizType, emptyList(), emptyList())
        }
        val items = when (val datas = root.opt("datas")) {
            is JSONArray -> datas
            is String -> runCatching { JSONArray(datas) }.getOrNull()
            else -> null
        } ?: return ParsedAmapLinkPayload(
            bizType,
            emptyList(),
            emptyList()
        )

        val types = ArrayList<Int>(items.length())
        val frames = ArrayList<AmapLinkFrame>()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val type = item.optionalInt("type") ?: continue
            types += type
            when (type) {
                TYPE_GUIDANCE -> parseGuidance(item.opt("data"))?.let {
                    frames += AmapLinkFrame.Navigation(it)
                }
                TYPE_TRAFFIC_LIGHT -> parseTrafficLight(item.opt("data"))
                    ?.let { frames += AmapLinkFrame.TrafficLight(it) }
                TYPE_LANES -> parseLanes(item.opt("data"))?.let {
                    frames += AmapLinkFrame.Lanes(it)
                }
                TYPE_LOCATION -> parseLocationSpeed(item.opt("data"))
                    ?.let { frames += AmapLinkFrame.LocationSpeed(it) }
                TYPE_TRAFFIC_SUMMARY -> parseTrafficSummary(item.opt("data"))
                    ?.let { frames += AmapLinkFrame.TrafficSummary(it) }
                TYPE_STOPPED, TYPE_ARRIVED -> frames += AmapLinkFrame.Stopped
            }
        }
        return ParsedAmapLinkPayload(bizType, types, frames)
    }

    fun stateForNavigation(
        value: AmapLinkNavigation,
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState = current.copy(
        active = true,
        phase = NavigationPhase.ACTIVE,
        currentRoad = value.currentRoad.ifBlank {
            current.currentRoad
        },
        nextRoad = value.nextRoad.ifBlank { current.nextRoad },
        maneuver = mapManeuver(value.maneuverId),
        maneuverDistanceMeters = value.segmentRemainMeters
            .takeIf { it >= 0 },
        remainingDistanceMeters = value.routeRemainMeters
            ?.takeIf { it >= 0 },
        remainingDurationSeconds = value.routeRemainSeconds
            ?.takeIf { it >= 0 },
        remainingTrafficLights = value.routeRemainTrafficLights
            ?.takeIf { it >= 0 },
        currentSpeedKph = value.currentSpeedKph
            ?.takeIf { it in 0..400 }
            ?: current.currentSpeedKph,
        rerouting = current.rerouting,
        source = NavigationSource.AMAP_LINK,
        updatedAtElapsedMs = nowElapsedMs,
        dataValid = true
    )

    fun stateForLanes(
        value: AmapLinkLaneInfo,
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState {
        if (value.laneCount <= 0) {
            return current.copy(
                laneGuidance = emptyList(),
                source = NavigationSource.AMAP_LINK,
                updatedAtElapsedMs = nowElapsedMs,
                dataValid = true
            )
        }
        val laneCount = value.laneCount.coerceAtMost(16)
        val recommendedIndices = value.optimalLane
            .take(laneCount)
            .mapIndexedNotNull { index, recommendation ->
                index.takeIf { recommendation != 255 }
            }
        val laneIconIds = (0 until laneCount).map { index ->
            resolveLaneIconId(
                backIcon = value.backLane.getOrNull(index) ?: -1,
                foregroundIcon = value.frontLane.getOrNull(index) ?: -1,
                recommended = index in recommendedIndices
            )
        }
        val selectedIndex = recommendedIndices.firstOrNull() ?: -1
        return current.copy(
            laneGuidance = listOf(
                LaneGuidance(
                    laneIconIds = laneIconIds,
                    selectedIndex = selectedIndex,
                    recommendedIndices = recommendedIndices,
                    rawText = buildString {
                        append("laneCount=").append(value.laneCount)
                        append(" backLane=").append(value.backLane)
                        append(" frontLane=").append(value.frontLane)
                        append(" optimalLane=").append(value.optimalLane)
                    }
                )
            ),
            source = NavigationSource.AMAP_LINK,
            updatedAtElapsedMs = nowElapsedMs,
            dataValid = true
        )
    }

    /**
     * 0-14 are the gray source shapes, 15-29 are the white shapes, and
     * 30-48 are official mixed foreground/background states. For LinkSDK,
     * backLane carries the shape and frontLane carries the foreground turn.
     */
    private fun resolveLaneIconId(
        backIcon: Int,
        foregroundIcon: Int,
        recommended: Boolean
    ): Int {
        if (backIcon !in 0..48 || backIcon in 30..48) return backIcon
        val base = when (backIcon) {
            in 0..29 -> backIcon % 15
            else -> backIcon
        }
        if (foregroundIcon !in 0..12) {
            return if (recommended) 15 + base else backIcon
        }
        return when (base) {
            0 -> 15
            1 -> 16
            2 -> when (foregroundIcon) {
                0 -> 30
                1 -> 31
                2 -> 17
                else -> 17
            }
            3 -> 18
            4 -> when (foregroundIcon) {
                0 -> 32
                3 -> 33
                4 -> 19
                else -> 19
            }
            5 -> 20
            6 -> when (foregroundIcon) {
                1 -> 34
                3 -> 35
                6 -> 21
                else -> 21
            }
            7 -> when (foregroundIcon) {
                0 -> 36
                1 -> 37
                3 -> 38
                7 -> 22
                else -> 22
            }
            8 -> 23
            9 -> when (foregroundIcon) {
                0 -> 39
                5, 8 -> 40
                else -> 24
            }
            10 -> when (foregroundIcon) {
                0 -> 41
                5, 8 -> 42
                else -> 25
            }
            11 -> when (foregroundIcon) {
                1 -> 43
                5, 8 -> 44
                else -> 26
            }
            12 -> when (foregroundIcon) {
                3 -> 45
                5, 8 -> 46
                else -> 27
            }
            13 -> 28
            14 -> 29
            else -> backIcon
        }
    }

    fun stateForTrafficSummary(
        remaining: Int,
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState = current.copy(
        remainingTrafficLights = remaining.takeIf { it >= 0 },
        source = NavigationSource.AMAP_LINK,
        updatedAtElapsedMs = nowElapsedMs,
        dataValid = true
    )

    fun stateForLocationSpeed(
        speedKph: Int,
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState {
        if (!current.active || speedKph !in 0..400) return current
        return current.copy(
            currentSpeedKph = speedKph,
            source = NavigationSource.AMAP_LINK,
            updatedAtElapsedMs = nowElapsedMs,
            dataValid = true
        )
    }

    fun stateForTrafficLight(
        value: AmapLinkTrafficLightInfo,
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState {
        if (!current.active || current.isStale(nowElapsedMs)) {
            return current
        }
        val color = when (value.rawStatus) {
            2, 3 -> TrafficLightColor.RED
            4, 5 -> TrafficLightColor.GREEN
            8 -> TrafficLightColor.YELLOW
            else -> TrafficLightColor.UNKNOWN
        }
        if (color == TrafficLightColor.UNKNOWN ||
            value.remainSeconds !in 1..300
        ) {
            return current
        }
        return current.copy(
            trafficLight = TrafficLightState(
                countdownSeconds = value.remainSeconds,
                direction = TrafficLightDirection.UNKNOWN,
                color = color,
                observedAtElapsedMs = nowElapsedMs
            ),
            // Signal updates must not keep stale route data alive.
            updatedAtElapsedMs = current.updatedAtElapsedMs,
            source = NavigationSource.AMAP_LINK,
            dataValid = true
        )
    }

    fun stoppedState(
        current: NavigationState,
        nowElapsedMs: Long
    ): NavigationState = current.copy(
        active = false,
        phase = NavigationPhase.FINISHED,
        currentRoad = "",
        nextRoad = "",
        maneuver = NavigationUpdate.DIRECTION_ARRIVE,
        maneuverDistanceMeters = null,
        remainingDistanceMeters = null,
        remainingDurationSeconds = null,
        etaText = "",
        currentSpeedKph = null,
        speedLimitKph = null,
        laneGuidance = emptyList(),
        trafficLight = null,
        remainingTrafficLights = null,
        rerouting = false,
        source = NavigationSource.AMAP_LINK,
        updatedAtElapsedMs = nowElapsedMs,
        dataValid = true
    )

    fun maneuverLabel(maneuverId: Int): String = when (maneuverId) {
        2 -> "左转"
        3 -> "右转"
        4 -> "向左前方"
        5 -> "向右前方"
        6 -> "向左后方"
        7 -> "向右后方"
        8, 19 -> "掉头"
        9, 20 -> "直行"
        11 -> "进入环岛"
        12 -> "驶出环岛"
        else -> "转向 $maneuverId"
    }

    private fun mapManeuver(maneuverId: Int): Int = when (maneuverId) {
        2 -> NavigationUpdate.DIRECTION_LEFT
        3 -> NavigationUpdate.DIRECTION_RIGHT
        4 -> NavigationUpdate.DIRECTION_SLIGHT_LEFT
        5 -> NavigationUpdate.DIRECTION_SLIGHT_RIGHT
        8, 19 -> NavigationUpdate.DIRECTION_UTURN
        9, 20 -> NavigationUpdate.DIRECTION_STRAIGHT
        11 -> NavigationUpdate.DIRECTION_MERGE
        12 -> NavigationUpdate.DIRECTION_EXIT
        else -> NavigationUpdate.DIRECTION_UNKNOWN
    }

    private fun sanitizeRoad(raw: String?): String =
        raw.orEmpty()
            .replace('\u0000', ' ')
            .trim()
            .take(40)

    private fun parseGuidance(raw: Any?): AmapLinkNavigation? {
        val data = asObject(raw) ?: return null
        val maneuver = data.optionalInt("curManeuverID") ?: return null
        if (maneuver < 0) return null
        return AmapLinkNavigation(
            maneuverId = maneuver,
            currentRoad = sanitizeRoad(
                data.optionalString("curRouteName")
            ),
            nextRoad = sanitizeRoad(
                data.optionalString("nextRouteName")
            ),
            segmentRemainMeters =
                data.optionalInt("segmentRemainDist") ?: -1,
            routeRemainMeters = data.optionalInt("routeRemainDist"),
            routeRemainSeconds = data.optionalInt("routeRemainTime"),
            routeRemainTrafficLights =
                data.optionalInt("routeRemainLightCount"),
            currentSpeedKph = data.optionalInt("speed")
        )
    }

    private fun parseLanes(raw: Any?): AmapLinkLaneInfo? {
        val data = asObject(raw) ?: return null
        val count = data.optionalInt("laneCount") ?: 0
        if (count < 0) return null
        return AmapLinkLaneInfo(
            laneCount = count,
            backLane = data.intList("backLane"),
            backLaneType = data.intList("backLaneType"),
            frontLane = data.intList("frontLane"),
            frontLaneType = data.intList("frontLaneType"),
            optimalLane = data.intList("optimalLane")
        )
    }

    private fun parseTrafficSummary(raw: Any?): Int? {
        val data = asObject(raw) ?: return null
        val info = data.optJSONObject("reportNaviData")
            ?.optionalString("navi_structured_info")
            ?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: return null
        for (index in 0 until info.length()) {
            val entry = info.optJSONObject(index) ?: continue
            if (entry.optionalString("actionKey") == "remain_trafficlight") {
                return entry.optionalInt("actionValue")
            }
        }
        return null
    }

    private fun parseTrafficLight(
        raw: Any?
    ): AmapLinkTrafficLightInfo? {
        val data = asObject(raw) ?: return null
        val commonInfos = data.optJSONArray("commonInfos") ?: return null
        var fallback: AmapLinkTrafficLightInfo? = null
        for (index in 0 until commonInfos.length()) {
            val common = commonInfos.optJSONObject(index) ?: continue
            val statuses = common.optJSONArray("statusInfos") ?: continue
            val remainDistance = common.optionalInt("remainDis")
                ?.takeIf { it >= 0 }
            val linkId = common.optionalString("linkId").orEmpty()
            for (statusIndex in 0 until statuses.length()) {
                val status = statuses.optJSONObject(statusIndex) ?: continue
                val rawStatus = status.optionalInt("status") ?: continue
                val remainSeconds =
                    status.optionalInt("remainTime") ?: continue
                val showType = status.optionalInt("showType") ?: -1
                if (rawStatus !in setOf(2, 3, 4, 5, 8) ||
                    remainSeconds !in 1..300 ||
                    showType == 2
                ) {
                    continue
                }
                val candidate = AmapLinkTrafficLightInfo(
                    rawStatus = rawStatus,
                    remainSeconds = remainSeconds,
                    mainAction = status.optionalInt("mainAction") ?: -1,
                    showType = showType,
                    remainDistanceMeters = remainDistance,
                    linkId = linkId
                )
                if (candidate.mainAction == 1) {
                    return candidate
                }
                if (fallback == null ||
                    candidate.mainAction in setOf(8, 2)
                ) {
                    fallback = candidate
                }
            }
        }
        return fallback
    }

    private fun parseLocationSpeed(raw: Any?): Int? {
        val data = asObject(raw) ?: return null
        val speed = data.optionalDouble("speed") ?: return null
        if (!speed.isFinite() || speed < 0 || speed > 400) return null
        return speed.toInt()
    }

    private fun asObject(raw: Any?): JSONObject? = when (raw) {
        is JSONObject -> raw
        is String -> runCatching { JSONObject(raw) }.getOrNull()
        else -> null
    }

    private fun JSONObject.intList(name: String): List<Int> {
        val array = optJSONArray(name) ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                add(array.optInt(index))
            }
        }
    }
}

private fun JSONObject.optionalInt(name: String): Int? =
    if (!has(name) || isNull(name)) null else optInt(name)

private fun JSONObject.optionalString(name: String): String? =
    if (!has(name) || isNull(name)) null else optString(name)

private fun JSONObject.optionalDouble(name: String): Double? =
    if (!has(name) || isNull(name)) null else optDouble(name)
