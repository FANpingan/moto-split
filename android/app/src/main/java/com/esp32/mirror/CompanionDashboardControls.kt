package com.esp32.mirror

import kotlin.math.pow

enum class CompanionMediaControl {
    PREVIOUS,
    PLAY_PAUSE,
    NEXT,
    NONE
}

object CompanionDashboardControlGeometry {
    const val PREVIOUS_X = 68f
    const val PLAY_PAUSE_X = 120f
    const val NEXT_X = 172f
    const val CENTER_Y = 198f
    const val HIT_RADIUS = 25f

    fun mediaControlAt(x: Float, y: Float): CompanionMediaControl {
        return when {
            isInside(x, y, PREVIOUS_X) -> CompanionMediaControl.PREVIOUS
            isInside(x, y, PLAY_PAUSE_X) -> CompanionMediaControl.PLAY_PAUSE
            isInside(x, y, NEXT_X) -> CompanionMediaControl.NEXT
            else -> CompanionMediaControl.NONE
        }
    }

    private fun isInside(x: Float, y: Float, centerX: Float): Boolean {
        return (x - centerX).pow(2) + (y - CENTER_Y).pow(2) <=
            HIT_RADIUS.pow(2)
    }
}
