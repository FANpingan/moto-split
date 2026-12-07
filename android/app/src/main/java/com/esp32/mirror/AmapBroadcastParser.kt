package com.esp32.mirror

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

data class ParsedAmapBroadcast(
    val keyType: Int,
    val state: NavigationState
)

object AmapBroadcastParser {
    const val ACTION = "AUTONAVI_STANDARD_BROADCAST_SEND"
    const val ACTION_RECV = "AUTONAVI_STANDARD_BROADCAST_RECV"
    const val KEY_TYPE = "KEY_TYPE"
    const val NAVIGATION_KEY_TYPE = 10001
    const val TRAFFIC_LIGHT_KEY_TYPE = 60073
    const val LANE_INFO_KEY_TYPE = 10062
    const val TMC_KEY_TYPE = 13011
    const val EXIT_INFO_KEY_TYPE = 12011
    val AMAP_ACTIONS = arrayOf(
        ACTION,
        ACTION_RECV,
        "AUTO_GUIDE_INFO_FOR_INTERNAL_WIDGET",
        "AUTO_STATUS_FOR_INTERNAL_WIDGET",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_ROAD_NAME_INFO",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_SILENCE_ROADNAME_INFO",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_GPS_INFO",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_CAR_DIRECTION",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_CAMERA_INFO",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_TRAFFIC_LIGHT_INFO",
        "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_CRUISE_TRAFFIC_LIGHT_INFO"
    )
    val AMAP_PACKAGES = arrayOf(
        "com.autonavi.amapauto",
        "com.autonavi.minimap"
    )

    private val distancePattern = Regex(
        """(-?\d+(?:\.\d+)?)\s*(公里|千米|km|米|m)""",
        RegexOption.IGNORE_CASE
    )
    private val hoursAndMinutesPattern = Regex(
        """(\d+)\s*(?:小时|时|h)\s*(?:(\d+)\s*(?:分钟|分|min))?""",
        RegexOption.IGNORE_CASE
    )
    private val minutesPattern = Regex(
        """(\d+)\s*(?:分钟|分|min)""",
        RegexOption.IGNORE_CASE
    )
    private val etaPattern = Regex(
        """(?:预计(?:到达)?(?:时间)?|eta)?\s*[:：]?\s*([0-2]?\d):([0-5]\d)""",
        RegexOption.IGNORE_CASE
    )

    fun parse(
        extras: Map<String, Any?>,
        current: NavigationState,
        nowElapsedMs: Long
    ): ParsedAmapBroadcast? {
        val keyType = intValue(extras[KEY_TYPE]) ?: return null
        return when (keyType) {
            NAVIGATION_KEY_TYPE -> parseNavigation(extras, current, nowElapsedMs)
            TRAFFIC_LIGHT_KEY_TYPE -> parseTrafficLight(extras, current, nowElapsedMs)
            else -> null
        }
    }

    fun inferKeyType(action: String?): Int? {
        val normalized = action.orEmpty()
        return when {
            normalized.contains("traffic_light", ignoreCase = true) ->
                TRAFFIC_LIGHT_KEY_TYPE
            normalized in AMAP_ACTIONS -> NAVIGATION_KEY_TYPE
            else -> null
        }
    }

    fun isAmapPackage(packageName: String?): Boolean {
        val value = packageName.orEmpty()
        return AMAP_PACKAGES.any { value.equals(it, ignoreCase = true) } ||
            value.contains("autonavi", ignoreCase = true) ||
            value.contains(".amap", ignoreCase = true)
    }

    fun parseDistanceMeters(value: Any?): Int? {
        if (value is Number) {
            return value.toDouble().roundToInt().coerceIn(0, 10_000_000)
        }
        val text = value as? String ?: return null
        val match = distancePattern.find(text.trim()) ?: return null
        val amount = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val meters = if (unit == "公里" || unit == "千米" || unit == "km") {
            amount * 1_000.0
        } else {
            amount
        }
        return meters.roundToInt().coerceIn(0, 10_000_000)
    }

    fun parseDurationSeconds(value: Any?): Int? {
        if (value is Number) {
            return value.toInt().coerceIn(0, 864_000)
        }
        val text = value as? String ?: return null
        hoursAndMinutesPattern.find(text)?.let { match ->
            val hours = match.groupValues[1].toLongOrNull() ?: return@let
            val minutes = match.groupValues[2].toLongOrNull() ?: 0L
            return (hours * 3600L + minutes * 60L)
                .coerceIn(0L, 864_000L)
                .toInt()
        }
        val minutes = minutesPattern.find(text)
            ?.groupValues?.get(1)?.toLongOrNull()
            ?: return null
        return (minutes * 60L).coerceIn(0L, 864_000L).toInt()
    }

    private fun parseNavigation(
        extras: Map<String, Any?>,
        current: NavigationState,
        nowElapsedMs: Long
    ): ParsedAmapBroadcast? {
        val icon = firstInt(extras, "NEW_ICON", "ICON", "ICON_TYPE", "MANEUVER")
            ?: 0
        val maneuverDistance =
            firstDistance(
                extras,
                "SEG_REMAIN_DIS_AUTO",
                "SEG_REMAIN_DIS",
                "NEXT_SEG_DISTANCE",
                "NEXT_DIS",
                "REMAIN_DIS"
            )
        val remainingDistance =
            firstDistance(
                extras,
                "ROUTE_REMAIN_DIS_AUTO",
                "ROUTE_REMAIN_DIS",
                "ROUTE_REMAIN_DISTANCE",
                "REMAIN_ROUTE_DISTANCE"
            )
        val routeAllDistance = firstDistance(
            extras,
            "ROUTE_ALL_DIS",
            "ROUTE_ALL_DISTANCE",
            "TOTAL_DISTANCE"
        )
        val remainingDuration =
            firstDuration(
                extras,
                "ROUTE_REMAIN_TIME_AUTO",
                "ROUTE_REMAIN_TIME",
                "REMAIN_TIME"
            )
        val currentRoad = firstString(
            extras,
            "CUR_ROAD_NAME",
            "CURRENT_ROAD_NAME",
            "CUR_ROAD"
        )
        val nextRoad = firstString(
            extras,
            "NEXT_ROAD_NAME",
            "NEXT_ROAD",
            "NEXT_ROAD_NAME_AUTO"
        )
        val eta = normalizeEta(
            firstString(extras, "ETA_TEXT", "ETA", "ARRIVE_TIME")
        )
        val speed = firstInt(
            extras,
            "CUR_SPEED",
            "CURRENT_SPEED",
            "SPEED"
        )?.coerceIn(0, 400)
        val speedLimit = firstInt(
            extras,
            "SPEED_LIMIT",
            "LIMIT_SPEED",
            "limitSpeed",
            "speedLimit"
        )?.takeIf { it in 1..250 }
        val laneGuidance = parseLaneGuidance(extras)
        val rerouting = firstBoolean(
            extras,
            "REROUTING",
            "IS_REROUTING",
            "IS_REROUTE",
            "ROUTE_CHANGE",
            "routeChange",
            "reroute"
        ) == true
        val hasNavigationData = icon != 0 ||
            maneuverDistance != null ||
            (remainingDistance != null && remainingDistance > 0) ||
            remainingDuration != null ||
            (routeAllDistance != null && routeAllDistance > 0)
        val hasCruiseData = currentRoad.isNotBlank() ||
            nextRoad.isNotBlank() ||
            speed != null
        if (!hasNavigationData && !hasCruiseData) return null

        val phase = when {
            icon == 15 -> NavigationPhase.FINISHED
            rerouting -> NavigationPhase.REROUTING
            hasNavigationData -> NavigationPhase.ACTIVE
            else -> NavigationPhase.CRUISE
        }
        val state = current.copy(
            active = phase != NavigationPhase.FINISHED,
            phase = phase,
            currentRoad = currentRoad.ifBlank { current.currentRoad },
            nextRoad = nextRoad.ifBlank { current.nextRoad },
            maneuver = mapManeuver(icon).takeIf {
                it != NavigationUpdate.DIRECTION_UNKNOWN
            } ?: current.maneuver,
            maneuverDistanceMeters =
                maneuverDistance ?: current.maneuverDistanceMeters,
            remainingDistanceMeters =
                remainingDistance ?: current.remainingDistanceMeters,
            remainingDurationSeconds =
                remainingDuration ?: current.remainingDurationSeconds,
            etaText = eta.ifBlank { current.etaText },
            currentSpeedKph = speed ?: current.currentSpeedKph,
            speedLimitKph = speedLimit ?: current.speedLimitKph,
            laneGuidance = laneGuidance.ifEmpty { current.laneGuidance },
            rerouting = rerouting,
            source = NavigationSource.AMAP_BROADCAST,
            updatedAtElapsedMs = nowElapsedMs,
            dataValid = true
        )
        return ParsedAmapBroadcast(NAVIGATION_KEY_TYPE, state)
    }

    private fun parseTrafficLight(
        extras: Map<String, Any?>,
        current: NavigationState,
        nowElapsedMs: Long
    ): ParsedAmapBroadcast? {
        if (!current.dataValid || !current.active ||
            current.isStale(nowElapsedMs)
        ) {
            return null
        }
        val countdown = intValue(extras["redLightCountDownSeconds"])
            ?.takeIf { it in 0..300 }
            ?: return null
        val status = intValue(extras["trafficLightStatus"]) ?: 0
        val direction = intValue(extras["dir"]) ?: -1
        val color = when (status) {
            4 -> TrafficLightColor.GREEN
            1 -> TrafficLightColor.RED
            else -> TrafficLightColor.YELLOW
        }
        val lightDirection = when (direction) {
            1 -> TrafficLightDirection.LEFT
            2 -> TrafficLightDirection.RIGHT
            3 -> TrafficLightDirection.U_TURN
            4 -> TrafficLightDirection.STRAIGHT
            else -> TrafficLightDirection.UNKNOWN
        }
        val state = current.copy(
            trafficLight = TrafficLightState(
                countdownSeconds = countdown,
                direction = lightDirection,
                color = color,
                observedAtElapsedMs = nowElapsedMs
            ),
            // Traffic-light packets are frequent. They must not extend the
            // freshness of stale route or maneuver data.
            updatedAtElapsedMs = current.updatedAtElapsedMs
        )
        return ParsedAmapBroadcast(TRAFFIC_LIGHT_KEY_TYPE, state)
    }

    private fun mapManeuver(icon: Int): Int = when (icon) {
        2 -> NavigationUpdate.DIRECTION_LEFT
        3 -> NavigationUpdate.DIRECTION_RIGHT
        4 -> NavigationUpdate.DIRECTION_SLIGHT_LEFT
        5 -> NavigationUpdate.DIRECTION_SLIGHT_RIGHT
        8 -> NavigationUpdate.DIRECTION_UTURN
        9 -> NavigationUpdate.DIRECTION_STRAIGHT
        11 -> NavigationUpdate.DIRECTION_MERGE
        12 -> NavigationUpdate.DIRECTION_EXIT
        15 -> NavigationUpdate.DIRECTION_ARRIVE
        else -> NavigationUpdate.DIRECTION_UNKNOWN
    }

    private fun normalizeEta(text: String): String {
        if (text.isBlank()) return ""
        val match = etaPattern.find(text) ?: return ""
        val hour = match.groupValues[1].toIntOrNull() ?: return ""
        val minute = match.groupValues[2].toIntOrNull() ?: return ""
        if (hour !in 0..23 || minute !in 0..59) return ""
        return "%02d:%02d".format(Locale.ROOT, hour, minute)
    }

    private fun parseLaneGuidance(
        extras: Map<String, Any?>
    ): List<LaneGuidance> {
        val value = extras.entries.firstOrNull {
            val key = it.key.lowercase(Locale.ROOT)
            key.contains("lane") || it.key.contains("车道")
        }?.value ?: return emptyList()
        if (value is String) {
            val text = value.trim().take(8_192)
            val parsed = runCatching {
                val array = JSONArray(text)
                val directions = mutableListOf<List<Int>>()
                val recommendedIndices = mutableListOf<Int>()
                var selectedIndex = -1
                for (index in 0 until minOf(array.length(), 16)) {
                    val item = array.opt(index)
                    when (item) {
                        is Number -> directions +=
                            listOf(item.toInt())
                        is JSONObject -> {
                            directions += listOf(
                                item.optInt(
                                    "direction",
                                    item.optInt("type", -1)
                                )
                            )
                            if (item.optBoolean("selected", false) ||
                                item.optBoolean("active", false) ||
                                item.optBoolean("recommended", false)
                            ) {
                                if (selectedIndex < 0) {
                                    selectedIndex = index
                                }
                                if (index !in recommendedIndices) {
                                    recommendedIndices += index
                                }
                            }
                        }
                    }
                }
                Triple(directions, selectedIndex, recommendedIndices)
            }.getOrNull() ?: return emptyList()
            return listOf(
                LaneGuidance(
                    directions = parsed.first.flatten(),
                    laneDirections = parsed.first,
                    selectedIndex = parsed.second,
                    recommendedIndices = parsed.third,
                    rawText = text
                )
            )
        }
        val values = when (value) {
            is IntArray -> value.toList()
            is Array<*> -> value.mapNotNull { (it as? Number)?.toInt() }
            is List<*> -> value.mapNotNull { (it as? Number)?.toInt() }
            else -> emptyList()
        }.take(16)
        return if (values.isEmpty()) emptyList() else {
            listOf(
                LaneGuidance(
                    directions = values,
                    laneDirections = values.map { listOf(it) }
                )
            )
        }
    }

    private fun firstInt(extras: Map<String, Any?>, vararg keys: String): Int? {
        for (key in keys) {
            intValue(extras[key])?.let { return it }
        }
        return null
    }

    private fun firstString(
        extras: Map<String, Any?>,
        vararg keys: String
    ): String {
        for (key in keys) {
            stringValue(extras[key], 80).takeIf { it.isNotBlank() }?.let {
                return it
            }
        }
        return ""
    }

    private fun firstDistance(
        extras: Map<String, Any?>,
        vararg keys: String
    ): Int? {
        for (key in keys) {
            parseDistanceMeters(extras[key])?.let { return it }
        }
        return null
    }

    private fun firstDuration(
        extras: Map<String, Any?>,
        vararg keys: String
    ): Int? {
        for (key in keys) {
            parseDurationSeconds(extras[key])?.let { return it }
        }
        return null
    }

    private fun firstBoolean(extras: Map<String, Any?>, vararg keys: String): Boolean? {
        for (key in keys) {
            val value = extras[key]
            when (value) {
                is Boolean -> return value
                is Number -> return value.toInt() != 0
                is String -> when (value.lowercase(Locale.ROOT)) {
                    "true", "1", "yes" -> return true
                    "false", "0", "no" -> return false
                }
            }
        }
        return null
    }

    private fun intValue(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    private fun stringValue(value: Any?, maxLength: Int): String =
        (value as? CharSequence)
            ?.toString()
            ?.trim()
            ?.take(maxLength)
            .orEmpty()
}
