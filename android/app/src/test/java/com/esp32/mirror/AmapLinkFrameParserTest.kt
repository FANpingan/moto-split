package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapLinkFrameParserTest {
    @Test
    fun parsesLiveGuidanceFromStringDatas() {
        val parsed = AmapLinkFrameParser.parse(
            """
            {
              "bizType": 113,
              "datas": "[{\"type\":4,\"data\":{\"curManeuverID\":2,\"curRouteName\":\"人民路\",\"nextRouteName\":\"中山路\",\"segmentRemainDist\":850,\"routeRemainDist\":12400,\"routeRemainTime\":2100,\"routeRemainLightCount\":4,\"speed\":42}}]"
            }
            """.trimIndent()
        )

        assertEquals(113, parsed.bizType)
        assertEquals(listOf(4), parsed.frameTypes)
        val navigation = parsed.frames.single()
            as AmapLinkFrame.Navigation
        assertEquals(2, navigation.value.maneuverId)
        assertEquals("人民路", navigation.value.currentRoad)
        assertEquals("中山路", navigation.value.nextRoad)
        assertEquals(850, navigation.value.segmentRemainMeters)
        assertEquals(12_400, navigation.value.routeRemainMeters)
        assertEquals(2_100, navigation.value.routeRemainSeconds)
        assertEquals(4, navigation.value.routeRemainTrafficLights)
        assertEquals(42, navigation.value.currentSpeedKph)
    }

    @Test
    fun convertsGuidanceToSharedNavigationState() {
        val parsed = AmapLinkFrameParser.parse(
            """{"bizType":113,"datas":[{"type":4,"data":{"curManeuverID":5,"curRouteName":"三环线","nextRouteName":"文化大道立交桥","segmentRemainDist":2083,"routeRemainDist":13454,"routeRemainTime":917,"speed":42}}]}"""
        )
        val value = (parsed.frames.single()
            as AmapLinkFrame.Navigation).value

        val state = AmapLinkFrameParser.stateForNavigation(
            value,
            NavigationState(),
            5_000L
        )

        assertEquals(NavigationSource.AMAP_LINK, state.source)
        assertEquals(NavigationUpdate.DIRECTION_SLIGHT_RIGHT, state.maneuver)
        assertEquals("三环线", state.currentRoad)
        assertEquals("文化大道立交桥", state.nextRoad)
        assertEquals(2_083, state.maneuverDistanceMeters)
        assertEquals(13_454, state.remainingDistanceMeters)
        assertEquals(917, state.remainingDurationSeconds)
        assertEquals(42, state.currentSpeedKph)
        assertEquals(5_000L, state.updatedAtElapsedMs)
        assertTrue(state.active)
        assertFalse(state.isStale(5_500L))
    }

    @Test
    fun recognizesOnlyExplicitStopTypes() {
        val stopped = AmapLinkFrameParser.parse(
            """{"bizType":113,"datas":[{"type":100,"data":{}}]}"""
        )
        val arrived = AmapLinkFrameParser.parse(
            """{"bizType":113,"datas":[{"type":200,"data":{"isArrived":true}}]}"""
        )

        assertTrue(stopped.frames.single() === AmapLinkFrame.Stopped)
        assertTrue(arrived.frames.single() === AmapLinkFrame.Stopped)
    }

    @Test
    fun ignoresOtherBusinessAndUnknownTypes() {
        val otherBusiness = AmapLinkFrameParser.parse(
            """{"bizType":7,"datas":[{"type":4,"data":{"curManeuverID":2}}]}"""
        )
        val unknown = AmapLinkFrameParser.parse(
            """{"bizType":113,"datas":[{"type":13,"data":{}}]}"""
        )

        assertTrue(otherBusiness.frames.isEmpty())
        assertTrue(unknown.frames.isEmpty())
        assertEquals(listOf(13), unknown.frameTypes)
    }

    @Test
    fun parsesLaneArraysAndRecommendation() {
        val parsed = AmapLinkFrameParser.parse(
            """
            {"bizType":113,"datas":[{"type":14,"data":{
              "backLane":[2,2,0],
              "backLaneType":[0,0,0],
              "frontLane":[255,9,3],
              "frontLaneType":[255,255,0],
              "optimalLane":[0,1,255],
              "laneCount":3
            }}]}
            """.trimIndent()
        )
        val lanes = (parsed.frames.single()
            as AmapLinkFrame.Lanes).value
        val state = AmapLinkFrameParser.stateForLanes(
            lanes,
            NavigationState(),
            5_000L
        )

        val lane = state.laneGuidance.single()
        assertEquals(
            listOf(
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_STRAIGHT
                ),
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_STRAIGHT
                ),
                listOf(
                    NavigationUpdate.DIRECTION_STRAIGHT
                )
            ),
            lane.laneDirections
        )
        assertEquals(listOf(0, 1), lane.recommendedIndices)
        assertEquals(0, lane.selectedIndex)
    }

    @Test
    fun mapsLinkSdkLaneCodesFromLiveAmapComparison() {
        val state = AmapLinkFrameParser.stateForLanes(
            AmapLinkLaneInfo(
                laneCount = 4,
                backLane = listOf(2, 0, 0, 3),
                backLaneType = listOf(0, 0, 0, 0),
                frontLane = listOf(0, 0, 0, 255),
                frontLaneType = listOf(0, 0, 0, 255),
                optimalLane = listOf(255, 255, 255, 255)
            ),
            NavigationState(),
            5_000L
        )

        assertEquals(
            listOf(
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_STRAIGHT
                ),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            state.laneGuidance.single().laneDirections
        )
        assertTrue(state.laneGuidance.single().recommendedIndices.isEmpty())
    }

    @Test
    fun mapsLiveUturnAndRightwardLaneCodes() {
        val state = AmapLinkFrameParser.stateForLanes(
            AmapLinkLaneInfo(
                laneCount = 4,
                backLane = listOf(5, 0, 0, 17),
                backLaneType = listOf(0, 0, 0, 0),
                frontLane = listOf(255, 0, 0, 255),
                frontLaneType = listOf(255, 0, 0, 255),
                optimalLane = listOf(255, 255, 255, 255)
            ),
            NavigationState(),
            5_000L
        )

        assertEquals(
            listOf(
                listOf(NavigationUpdate.DIRECTION_UTURN),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            state.laneGuidance.single().laneDirections
        )
        assertTrue(state.laneGuidance.single().recommendedIndices.isEmpty())
    }

    @Test
    fun mapsStraightRightAndRightUturnLaneCombinations() {
        val state = AmapLinkFrameParser.stateForLanes(
            AmapLinkLaneInfo(
                laneCount = 4,
                backLane = listOf(4, 9, 12, 16),
                backLaneType = listOf(0, 0, 0, 0),
                frontLane = listOf(255, 255, 255, 255),
                frontLaneType = listOf(255, 255, 255, 255),
                optimalLane = listOf(255, 255, 255, 255)
            ),
            NavigationState(),
            5_000L
        )

        assertEquals(
            listOf(
                listOf(
                    NavigationUpdate.DIRECTION_STRAIGHT,
                    NavigationUpdate.DIRECTION_RIGHT
                ),
                listOf(
                    NavigationUpdate.DIRECTION_STRAIGHT,
                    NavigationUpdate.DIRECTION_UTURN
                ),
                listOf(
                    NavigationUpdate.DIRECTION_RIGHT,
                    NavigationUpdate.DIRECTION_UTURN_RIGHT
                ),
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_UTURN,
                    NavigationUpdate.DIRECTION_STRAIGHT
                )
            ),
            state.laneGuidance.single().laneDirections
        )
    }

    @Test
    fun frontLaneDoesNotRecommendEveryAvailableLane() {
        val state = AmapLinkFrameParser.stateForLanes(
            AmapLinkLaneInfo(
                laneCount = 3,
                backLane = listOf(9, 0, 0),
                backLaneType = listOf(0, 0, 0),
                frontLane = listOf(0, 0, 0),
                frontLaneType = listOf(0, 0, 0),
                optimalLane = listOf(255, 255, 255)
            ),
            NavigationState(),
            5_000L
        )

        assertTrue(state.laneGuidance.single().recommendedIndices.isEmpty())
    }

    @Test
    fun parsesTrafficLightRemainingCountWithoutInventingColor() {
        val parsed = AmapLinkFrameParser.parse(
            """
            {"bizType":113,"datas":[{"type":21,"data":{"reportNaviData":{
              "navi_structured_info":"[{\"actionKey\":\"remain_trafficlight\",\"actionValue\":4}]"
            }}}]}
            """.trimIndent()
        )
        val traffic = parsed.frames.single()
            as AmapLinkFrame.TrafficSummary
        val state = AmapLinkFrameParser.stateForTrafficSummary(
            traffic.remaining,
            NavigationState(),
            5_000L
        )

        assertEquals(4, state.remainingTrafficLights)
        assertNull(state.trafficLight)
    }

    @Test
    fun parsesLocationSpeedForLiveDashboard() {
        val parsed = AmapLinkFrameParser.parse(
            """
            {"bizType":113,"datas":[{"type":16,"data":
              "{\"speed\":42.7,\"heading\":82.5}"}]}
            """.trimIndent()
        )
        val speed = parsed.frames.single()
            as AmapLinkFrame.LocationSpeed
        val state = AmapLinkFrameParser.stateForLocationSpeed(
            42,
            NavigationState(
                active = true,
                source = NavigationSource.AMAP_LINK,
                updatedAtElapsedMs = 1_000L,
                dataValid = true
            ),
            2_000L
        )

        assertEquals(42, speed.speedKph)
        assertEquals(42, state.currentSpeedKph)
        assertEquals(2_000L, state.updatedAtElapsedMs)
    }

    @Test
    fun stopStateClearsOldRouteButKeepsExplicitFinishedState() {
        val previous = NavigationState(
            active = true,
            phase = NavigationPhase.ACTIVE,
            currentRoad = "三环线",
            nextRoad = "文化大道",
            maneuverDistanceMeters = 500,
            remainingDistanceMeters = 9_000,
            remainingDurationSeconds = 900,
            source = NavigationSource.AMAP_LINK,
            updatedAtElapsedMs = 1_000L,
            dataValid = true
        )

        val stopped = AmapLinkFrameParser.stoppedState(
            previous,
            7_000L
        )

        assertFalse(stopped.active)
        assertEquals(NavigationPhase.FINISHED, stopped.phase)
        assertEquals("", stopped.currentRoad)
        assertEquals("", stopped.nextRoad)
        assertNull(stopped.remainingDistanceMeters)
        assertEquals(NavigationSource.AMAP_LINK, stopped.source)
        assertEquals(7_000L, stopped.updatedAtElapsedMs)
        assertTrue(stopped.dataValid)
    }
}
