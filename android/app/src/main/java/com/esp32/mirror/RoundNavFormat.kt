package com.esp32.mirror

import kotlin.math.roundToInt

internal data class RoundNavDistance(
    val value: String,
    val unit: String,
    val isKilometers: Boolean
)

internal enum class RoundNavDistanceTone {
    FAR,
    MEDIUM,
    NEAR
}

internal object RoundNavFormat {
    const val MAX_ROAD_GLYPHS = 9

    fun distance(meters: Int?): RoundNavDistance {
        val safeMeters = meters?.coerceAtLeast(0) ?: 0
        if (safeMeters >= 1_000) {
            return RoundNavDistance(
                value = if (safeMeters < 10_000) {
                    String.format(java.util.Locale.ROOT, "%.1f", safeMeters / 1_000f)
                } else {
                    (safeMeters / 1_000f).roundToInt().toString()
                },
                unit = " 公里",
                isKilometers = true
            )
        }
        return RoundNavDistance(
            value = safeMeters.toString(),
            unit = " 米",
            isKilometers = false
        )
    }

    fun distanceTone(meters: Int?): RoundNavDistanceTone {
        val safeMeters = meters?.coerceAtLeast(0) ?: 0
        return when {
            safeMeters <= 100 -> RoundNavDistanceTone.NEAR
            safeMeters <= 300 -> RoundNavDistanceTone.MEDIUM
            else -> RoundNavDistanceTone.FAR
        }
    }

    fun remaining(
        distanceMeters: Int?,
        durationSeconds: Int?
    ): String? {
        val distance = distanceMeters?.takeIf { it >= 0 }?.let {
            val kilometers = it / 1_000f
            if (kilometers < 10f) {
                String.format(java.util.Locale.ROOT, "%.1fkm", kilometers)
            } else {
                "${kilometers.roundToInt()}km"
            }
        }
        val duration = durationSeconds?.takeIf { it >= 0 }?.let {
            val minutes = (it + 59) / 60
            if (minutes >= 60) {
                "${minutes / 60}小时${minutes % 60}分"
            } else {
                "${minutes}分"
            }
        }
        return when {
            distance != null && duration != null -> "剩余 $distance · $duration"
            distance != null -> "剩余 $distance"
            duration != null -> "剩余 $duration"
            else -> null
        }
    }

    fun laneGuidance(guidance: LaneGuidance): String {
        if (guidance.laneIconIds.isNotEmpty()) {
            return guidance.laneIconIds.mapIndexed { index, iconId ->
                val text = if (iconId in 0..23) iconId.toString() else "?"
                if (index in guidance.recommendedIndices) "【$text】" else text
            }.joinToString("  ")
        }
        val lanes = guidance.laneDirections.ifEmpty {
            guidance.directions.map { listOf(it) }
        }
        if (lanes.isEmpty()) return "--"
        return lanes.mapIndexed { index, directions ->
            val text = directions
                .filter { it != NavigationUpdate.DIRECTION_UNKNOWN }
                .distinct()
                .joinToString("") { laneDirectionSymbol(it) }
                .ifEmpty { "·" }
            if (index in guidance.recommendedIndices) "【$text】" else text
        }.joinToString("  ")
    }

    private fun laneDirectionSymbol(direction: Int): String = when (direction) {
        NavigationUpdate.DIRECTION_STRAIGHT -> "↑"
        NavigationUpdate.DIRECTION_LEFT -> "←"
        NavigationUpdate.DIRECTION_RIGHT -> "→"
        NavigationUpdate.DIRECTION_SLIGHT_LEFT -> "↖"
        NavigationUpdate.DIRECTION_SLIGHT_RIGHT -> "↗"
        NavigationUpdate.DIRECTION_UTURN -> "↶"
        NavigationUpdate.DIRECTION_MERGE -> "⤴"
        NavigationUpdate.DIRECTION_EXIT -> "↗"
        else -> ""
    }

    fun roadName(value: String?): String {
        val normalized = value.orEmpty().trim()
        if (normalized.isEmpty()) return "未知道路"
        val glyphs = normalized.codePoints().toArray()
        if (glyphs.size <= MAX_ROAD_GLYPHS) return normalized
        return String(glyphs, 0, MAX_ROAD_GLYPHS - 1) + "…"
    }
}
