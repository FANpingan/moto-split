package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoundNavFormatTest {
    @Test
    fun formatsMeterAndKilometerDistances() {
        assertEquals(
            RoundNavDistance("300", " 米", false),
            RoundNavFormat.distance(300)
        )
        assertEquals(
            RoundNavDistance("1.0", " 公里", true),
            RoundNavFormat.distance(1_000)
        )
        assertEquals(
            RoundNavDistance("80", " 公里", true),
            RoundNavFormat.distance(80_100)
        )
    }

    @Test
    fun distanceColorThresholdsMatchRoundDisplaySpec() {
        assertEquals(
            RoundNavDistanceTone.FAR,
            RoundNavFormat.distanceTone(301)
        )
        assertEquals(
            RoundNavDistanceTone.MEDIUM,
            RoundNavFormat.distanceTone(300)
        )
        assertEquals(
            RoundNavDistanceTone.NEAR,
            RoundNavFormat.distanceTone(100)
        )
    }

    @Test
    fun formatsRemainingDistanceAndDuration() {
        assertEquals(
            "剩余 3.0km · 18分",
            RoundNavFormat.remaining(3_000, 1_080)
        )
        assertEquals(
            "剩余 1460km · 15小时50分",
            RoundNavFormat.remaining(1_459_629, 56_999)
        )
        assertEquals("剩余 14分", RoundNavFormat.remaining(null, 840))
        assertNull(RoundNavFormat.remaining(null, null))
    }

    @Test
    fun formatsLaneGroupsAndMarksRecommendedLanes() {
        val guidance = LaneGuidance(
            laneDirections = listOf(
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_STRAIGHT
                ),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                emptyList(),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            recommendedIndices = listOf(1)
        )

        assertEquals(
            "←↑  【↑】  ·  →",
            RoundNavFormat.laneGuidance(guidance)
        )
    }

    @Test
    fun formatsOfficialLaneIconIdsAndRecommendations() {
        val guidance = LaneGuidance(
            laneIconIds = listOf(9, 17, 22),
            recommendedIndices = listOf(1)
        )

        assertEquals(
            "9  【17】  22",
            RoundNavFormat.laneGuidance(guidance)
        )
    }

    @Test
    fun truncatesLongRoadNamesWithoutBreakingSurrogatePairs() {
        assertEquals("广顺北大街", RoundNavFormat.roadName("广顺北大街"))
        assertEquals(
            "一二三四五六七八…",
            RoundNavFormat.roadName("一二三四五六七八九十十一")
        )
        assertEquals("未知道路", RoundNavFormat.roadName(""))
    }
}
