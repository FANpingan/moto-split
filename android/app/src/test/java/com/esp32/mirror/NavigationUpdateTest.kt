package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationUpdateTest {
    @Test
    fun parsesChineseRoadDirectionDistanceAndEta() {
        val update = NavigationUpdate.parse(
            "沿长安街直行 350米，预计 18分钟到达"
        )

        assertTrue(update.active)
        assertEquals(NavigationUpdate.DIRECTION_STRAIGHT, update.direction)
        assertEquals(350, update.distanceMeters)
        assertEquals(18, update.etaMinutes)
        assertTrue(update.road.contains("长安街"))
    }

    @Test
    fun parsesTrafficLightCountdownFromNavigationContext() {
        val update = NavigationUpdate.parse(
            "前方左转 120米",
            "前方红绿灯 绿灯 12秒"
        )

        assertEquals(NavigationUpdate.DIRECTION_LEFT, update.direction)
        assertEquals(NavigationUpdate.LIGHT_GREEN, update.lightState)
        assertEquals(12, update.lightSeconds)
    }

    @Test
    fun convertsNotificationUpdateToMonitorState() {
        val update = NavigationUpdate(
            active = true,
            direction = NavigationUpdate.DIRECTION_RIGHT,
            distanceMeters = 480,
            etaMinutes = 18,
            arrived = false,
            road = "珞狮南路",
            lightSeconds = 9,
            lightState = NavigationUpdate.LIGHT_GREEN
        )

        val state = update.toNavigationState(2_000L)

        assertTrue(state.active)
        assertEquals(NavigationPhase.ACTIVE, state.phase)
        assertEquals("珞狮南路", state.nextRoad)
        assertEquals(480, state.maneuverDistanceMeters)
        assertEquals(1_080, state.remainingDurationSeconds)
        assertEquals(TrafficLightColor.GREEN, state.trafficLight?.color)
        assertEquals(NavigationSource.NOTIFICATION, state.source)
    }

    @Test
    fun stripsNavigationInstructionPrefixFromRoadName() {
        val update = NavigationUpdate.parse(
            "前方300米左转进入珞狮南路，左转车道，红绿灯左转绿灯12秒"
        )

        assertEquals("珞狮南路", update.road)
        assertEquals(NavigationUpdate.DIRECTION_LEFT, update.direction)
        assertEquals(300, update.distanceMeters)
        assertEquals(NavigationUpdate.LIGHT_GREEN, update.lightState)
    }

    @Test
    fun rawLaneDiagnosticsDoNotChangeVisualContentSignature() {
        val state = NavigationState(
            active = true,
            phase = NavigationPhase.ACTIVE,
            maneuver = NavigationUpdate.DIRECTION_RIGHT,
            nextRoad = "金龙大街",
            laneGuidance = listOf(
                LaneGuidance(
                    directions = listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                    laneDirections = listOf(
                        listOf(NavigationUpdate.DIRECTION_STRAIGHT)
                    ),
                    rawText = "laneCount=1 backLane=[0]"
                )
            ),
            source = NavigationSource.AMAP_LINK,
            updatedAtElapsedMs = 1_000L,
            dataValid = true
        )
        val sameVisualState = state.copy(
            laneGuidance = listOf(
                state.laneGuidance.single().copy(
                    rawText = "laneCount=1 backLane=[0] frontLane=[255]"
                )
            )
        )

        assertEquals(
            state.contentSignature(),
            sameVisualState.contentSignature()
        )
    }
}
