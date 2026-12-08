package com.esp32.mirror

import java.time.LocalTime
import kotlin.math.roundToInt

data class NavigationUpdate(
    val active: Boolean,
    val direction: Int,
    val distanceMeters: Int,
    val etaMinutes: Int,
    val arrived: Boolean,
    val road: String,
    val lightSeconds: Int = 0,
    val lightState: Int = LIGHT_NONE
) {
    companion object {
        const val DIRECTION_UNKNOWN = 0
        const val DIRECTION_STRAIGHT = 1
        const val DIRECTION_LEFT = 2
        const val DIRECTION_RIGHT = 3
        const val DIRECTION_SLIGHT_LEFT = 4
        const val DIRECTION_SLIGHT_RIGHT = 5
        const val DIRECTION_UTURN = 6
        const val DIRECTION_ARRIVE = 7
        const val DIRECTION_MERGE = 8
        const val DIRECTION_EXIT = 9
        const val DIRECTION_UTURN_RIGHT = 10
        const val LIGHT_NONE = 0
        const val LIGHT_RED = 1
        const val LIGHT_GREEN = 2
        const val LIGHT_YELLOW = 3

        private val distancePattern = Regex(
            """(\d+(?:\.\d+)?)\s*(公里|千米|km|KM|米|m)"""
        )
        private val etaMinutesPattern = Regex("""(\d+)\s*分钟""")
        private val etaClockPattern = Regex(
            """(?:预计|到达|ETA)?\s*([01]?\d|2[0-3])[:：]([0-5]\d)"""
        )
        private val roadPattern = Regex("""[A-Za-z][A-Za-z0-9 ._-]{2,28}""")
        private val chineseRoadPattern = Regex(
            """[\p{IsHan}A-Za-z0-9·（）()\-]{2,24}(?:快速路|大道|高速|公路|隧道|桥|路|街|巷|线)"""
        )
        private val countdownPattern = Regex(
            """(?<!\d)(\d{1,3})\s*(?:秒|s|S)(?!\w)"""
        )
        private val bareCountdownPattern = Regex("""(?<!\d)(\d{1,3})(?!\d)""")

        fun inactive() = NavigationUpdate(
            active = false,
            direction = DIRECTION_UNKNOWN,
            distanceMeters = 0,
            etaMinutes = 0,
            arrived = false,
            road = ""
        )

        fun parse(text: String, lightContext: String = ""): NavigationUpdate {
            val normalized = text.trim()
            if (normalized.isEmpty()) return inactive()

            val arrived = normalized.contains("到达目的地") ||
                normalized.contains("导航结束") ||
                normalized.contains("已到达")
            val direction = when {
                arrived -> DIRECTION_ARRIVE
                normalized.contains("掉头") -> DIRECTION_UTURN
                normalized.contains("向左前方") ||
                    normalized.contains("靠左") -> DIRECTION_SLIGHT_LEFT
                normalized.contains("向右前方") ||
                    normalized.contains("靠右") -> DIRECTION_SLIGHT_RIGHT
                normalized.contains("左转") ||
                    normalized.contains("向左") -> DIRECTION_LEFT
                normalized.contains("右转") ||
                    normalized.contains("向右") ||
                    normalized.contains("turn right", true) -> DIRECTION_RIGHT
                normalized.contains("直行") ||
                    normalized.contains("沿主路") ||
                    normalized.contains("straight", true) -> DIRECTION_STRAIGHT
                normalized.contains("turn left", true) -> DIRECTION_LEFT
                else -> DIRECTION_UNKNOWN
            }

            val distanceMeters = distancePattern.find(normalized)?.let {
                val value = it.groupValues[1].toDoubleOrNull() ?: 0.0
                val unit = it.groupValues[2]
                if (unit == "公里" || unit == "千米" ||
                    unit.equals("km", true)
                ) {
                    (value * 1000).roundToInt()
                } else {
                    value.roundToInt()
                }
            } ?: 0

            val etaMinutes =
                etaMinutesPattern.find(normalized)?.groupValues?.get(1)
                    ?.toIntOrNull()
                    ?: etaClockPattern.find(normalized)?.let {
                        val hour = it.groupValues[1].toInt()
                        val minute = it.groupValues[2].toInt()
                        val now = LocalTime.now()
                        val target = hour * 60 + minute
                        val current = now.hour * 60 + now.minute
                        ((target - current + 24 * 60) % (24 * 60))
                    } ?: 0

            val road = (
                chineseRoadPattern.findAll(normalized).map {
                    normalizeRoadCandidate(it.value)
                } +
                    roadPattern.findAll(normalized).map { it.value.trim() }
                )
                .distinct()
                .filter { it.length >= 3 }
                .take(2)
                .joinToString(" / ")
                .take(40)

            val light = parseTrafficLight(lightContext, normalized)
            val active = arrived || direction != DIRECTION_UNKNOWN ||
                distanceMeters > 0 || etaMinutes > 0 || light.first > 0 ||
                normalized.contains("正在导航") ||
                normalized.contains("导航中") ||
                normalized.contains("navigation", true)
            if (!active) return inactive()
            return NavigationUpdate(
                active = true,
                direction = direction,
                distanceMeters = distanceMeters.coerceIn(0, 999_000),
                etaMinutes = etaMinutes.coerceIn(0, 999),
                arrived = arrived,
                road = road,
                lightSeconds = light.first,
                lightState = light.second
            )
        }

        private fun normalizeRoadCandidate(value: String): String {
            val trimmed = value.trim()
            for (marker in listOf("进入", "驶入", "转入", "沿")) {
                val index = trimmed.lastIndexOf(marker)
                if (index >= 0 && index + marker.length < trimmed.length) {
                    return trimmed.substring(index + marker.length).trim()
                }
            }
            return trimmed
        }

        private fun parseTrafficLight(
            lightContext: String,
            navigationText: String
        ): Pair<Int, Int> {
            val context = lightContext.ifBlank {
                navigationText.split(' ', '\n', '|', '，', ',', '；', ';')
                    .filter {
                        it.contains("红绿灯") || it.contains("红灯") ||
                            it.contains("绿灯") || it.contains("黄灯") ||
                            it.contains("signal", true) ||
                            it.contains("traffic light", true)
                    }
                    .joinToString(" ")
            }
            if (context.isBlank()) return 0 to LIGHT_NONE

            val seconds = countdownPattern.find(context)?.groupValues?.get(1)
                ?.toIntOrNull()
                ?: bareCountdownPattern.find(context)?.groupValues?.get(1)
                    ?.toIntOrNull()
                ?: return 0 to LIGHT_NONE
            if (seconds !in 1..300) return 0 to LIGHT_NONE

            val state = when {
                context.contains("黄灯") || context.contains("yellow", true) ->
                    LIGHT_YELLOW
                context.contains("绿灯") || context.contains("green", true) ->
                    LIGHT_GREEN
                context.contains("红灯") || context.contains("red", true) ->
                    LIGHT_RED
                else -> LIGHT_RED
            }
            return seconds to state
        }
    }
}
