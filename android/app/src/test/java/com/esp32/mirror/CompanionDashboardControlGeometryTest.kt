package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Test

class CompanionDashboardControlGeometryTest {
    @Test
    fun mapsThreeMediaButtons() {
        assertEquals(
            CompanionMediaControl.PREVIOUS,
            CompanionDashboardControlGeometry.mediaControlAt(68f, 198f)
        )
        assertEquals(
            CompanionMediaControl.PLAY_PAUSE,
            CompanionDashboardControlGeometry.mediaControlAt(120f, 198f)
        )
        assertEquals(
            CompanionMediaControl.NEXT,
            CompanionDashboardControlGeometry.mediaControlAt(172f, 198f)
        )
    }

    @Test
    fun ignoresTapsOutsideMediaButtons() {
        assertEquals(
            CompanionMediaControl.NONE,
            CompanionDashboardControlGeometry.mediaControlAt(120f, 170f)
        )
        assertEquals(
            CompanionMediaControl.NONE,
            CompanionDashboardControlGeometry.mediaControlAt(20f, 198f)
        )
    }
}
