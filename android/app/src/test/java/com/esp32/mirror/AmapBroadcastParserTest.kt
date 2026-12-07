package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapBroadcastParserTest {
    @Test
    fun recognizesCarWidgetActionsAndPackages() {
        assertEquals(
            AmapBroadcastParser.TRAFFIC_LIGHT_KEY_TYPE,
            AmapBroadcastParser.inferKeyType(
                "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_TRAFFIC_LIGHT_INFO"
            )
        )
        assertEquals(
            AmapBroadcastParser.NAVIGATION_KEY_TYPE,
            AmapBroadcastParser.inferKeyType(
                "com.autonavi.amapauto.AUTO_WIDGET_UPDATE_GPS_INFO"
            )
        )
        assertTrue(AmapBroadcastParser.isAmapPackage("com.autonavi.amapauto"))
        assertTrue(AmapBroadcastParser.isAmapPackage("com.autonavi.minimap"))
        assertFalse(AmapBroadcastParser.isAmapPackage("com.example.map"))
    }

    @Test
    fun parsesNavigationBroadcastAndConvertsUnits() {
        val parsed = AmapBroadcastParser.parse(
            linkedMapOf(
                "KEY_TYPE" to 10001,
                "NEW_ICON" to 2,
                "SEG_REMAIN_DIS_AUTO" to "329米",
                "ROUTE_REMAIN_DIS_AUTO" to "12.4公里",
                "ROUTE_REMAIN_TIME_AUTO" to "1小时05分钟",
                "ETA_TEXT" to "21:45",
                "CUR_SPEED" to 42,
                "SPEED_LIMIT" to 60,
                "CUR_ROAD_NAME" to "高新二路",
                "NEXT_ROAD_NAME" to "龙山路"
            ),
            NavigationState(),
            1_000L
        )!!

        assertEquals(10001, parsed.keyType)
        assertTrue(parsed.state.active)
        assertEquals(NavigationPhase.ACTIVE, parsed.state.phase)
        assertEquals(NavigationUpdate.DIRECTION_LEFT, parsed.state.maneuver)
        assertEquals(329, parsed.state.maneuverDistanceMeters)
        assertEquals(12_400, parsed.state.remainingDistanceMeters)
        assertEquals(3_900, parsed.state.remainingDurationSeconds)
        assertEquals("21:45", parsed.state.etaText)
        assertEquals(42, parsed.state.currentSpeedKph)
        assertEquals(60, parsed.state.speedLimitKph)
        assertEquals("高新二路", parsed.state.currentRoad)
        assertEquals("龙山路", parsed.state.nextRoad)
        assertEquals(NavigationSource.AMAP_BROADCAST, parsed.state.source)
    }

    @Test
    fun parsesTrafficLightAndExpiresCountdown() {
        val navigation = NavigationState(
            active = true,
            phase = NavigationPhase.ACTIVE,
            source = NavigationSource.AMAP_BROADCAST,
            updatedAtElapsedMs = 9_000L,
            dataValid = true
        )
        val parsed = AmapBroadcastParser.parse(
            mapOf(
                "KEY_TYPE" to 60073,
                "trafficLightStatus" to 1,
                "dir" to 1,
                "redLightCountDownSeconds" to 18
            ),
            navigation,
            10_000L
        )!!

        assertEquals(TrafficLightColor.RED, parsed.state.trafficLight?.color)
        assertEquals(
            TrafficLightDirection.LEFT,
            parsed.state.trafficLight?.direction
        )
        assertEquals(17, parsed.state.trafficLight?.remainingSeconds(11_500L))
        assertNull(parsed.state.trafficLight?.remainingSeconds(14_000L))
        assertEquals(9_000L, parsed.state.updatedAtElapsedMs)
    }

    @Test
    fun trafficLightCannotActivateNavigationByItself() {
        val parsed = AmapBroadcastParser.parse(
            mapOf(
                "KEY_TYPE" to 60073,
                "trafficLightStatus" to 4,
                "dir" to 4,
                "redLightCountDownSeconds" to 12
            ),
            NavigationState(),
            1_000L
        )

        assertNull(parsed)
    }

    @Test
    fun readsCompatibleStringAndAliasFields() {
        val parsed = AmapBroadcastParser.parse(
            linkedMapOf(
                "KEY_TYPE" to "10001",
                "ICON" to "3",
                "NEXT_SEG_DISTANCE" to "2.5公里",
                "ROUTE_REMAIN_TIME" to "1小时5分",
                "ETA" to "预计 08:09 到达",
                "SPEED" to 31,
                "limitSpeed" to 50,
                "CUR_ROAD" to "江城大道",
                "NEXT_ROAD" to "三环线"
            ),
            NavigationState(),
            1_000L
        )!!

        assertEquals(NavigationUpdate.DIRECTION_RIGHT, parsed.state.maneuver)
        assertEquals(2_500, parsed.state.maneuverDistanceMeters)
        assertEquals(3_900, parsed.state.remainingDurationSeconds)
        assertEquals("08:09", parsed.state.etaText)
        assertEquals(31, parsed.state.currentSpeedKph)
        assertEquals(50, parsed.state.speedLimitKph)
        assertEquals("江城大道", parsed.state.currentRoad)
        assertEquals("三环线", parsed.state.nextRoad)
    }

    @Test
    fun parsesCompositeAndMultipleRecommendedLanes() {
        val parsed = AmapBroadcastParser.parse(
            linkedMapOf(
                "KEY_TYPE" to 10001,
                "NEW_ICON" to 2,
                "laneInfo" to """
                    [
                      {"direction":2,"recommended":true},
                      {"direction":2,"selected":true},
                      {"direction":3,"recommended":false}
                    ]
                """.trimIndent()
            ),
            NavigationState(),
            1_000L
        )!!
        val lane = parsed.state.laneGuidance.single()

        assertEquals(listOf(0, 1), lane.recommendedIndices)
        assertEquals(0, lane.selectedIndex)
        assertEquals(
            listOf(
                listOf(NavigationUpdate.DIRECTION_LEFT),
                listOf(NavigationUpdate.DIRECTION_LEFT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            lane.laneDirections
        )
    }

    @Test
    fun clampsMalformedValuesAndRejectsUnknownPackets() {
        val parsed = AmapBroadcastParser.parse(
            mapOf(
                "KEY_TYPE" to 10001,
                "NEW_ICON" to "invalid",
                "SEG_REMAIN_DIS_AUTO" to "-9公里",
                "CUR_SPEED" to 999
            ),
            NavigationState(),
            1L
        )!!

        assertEquals(0, parsed.state.maneuverDistanceMeters)
        assertEquals(400, parsed.state.currentSpeedKph)
        assertNull(
            AmapBroadcastParser.parse(
                mapOf("KEY_TYPE" to 42),
                NavigationState(),
                1L
            )
        )
    }

    @Test
    fun staleBroadcastBecomesInvalid() {
        val state = NavigationState(
            active = true,
            phase = NavigationPhase.ACTIVE,
            source = NavigationSource.AMAP_BROADCAST,
            updatedAtElapsedMs = 5_000L,
            dataValid = true
        )
        assertFalse(state.isStale(10_000L))
        assertTrue(state.isStale(12_000L))
        assertFalse(state.toNavigationUpdate(12_000L).active)
    }
}
