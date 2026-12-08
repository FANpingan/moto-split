package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoundNavLaneFocusControllerTest {
    @Test
    fun firstValidLaneGuidanceStartsOneFourSecondWindow() {
        val controller = RoundNavLaneFocusController()
        val state = laneState(
            directions = listOf(
                listOf(NavigationUpdate.DIRECTION_LEFT),
                listOf(
                    NavigationUpdate.DIRECTION_LEFT,
                    NavigationUpdate.DIRECTION_STRAIGHT
                ),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT)
            ),
            recommended = listOf(0, 1)
        )

        assertTrue(controller.update(state, 1_000L))
        assertTrue(controller.active)
        assertEquals(5_000L, controller.deadlineElapsedMs)
        assertEquals(2, controller.lanes.count { it.recommended })
    }

    @Test
    fun repeatedSameLaneDataDoesNotRestartDeadline() {
        val controller = RoundNavLaneFocusController()
        val first = laneState(
            directions = listOf(
                listOf(NavigationUpdate.DIRECTION_LEFT)
            ),
            recommended = listOf(0)
        )
        controller.update(first, 1_000L)

        val repeated = first.copy(
            maneuverDistanceMeters = 120,
            currentSpeedKph = 66,
            remainingDistanceMeters = 4_000
        )
        assertFalse(controller.update(repeated, 3_500L))
        assertEquals(5_000L, controller.deadlineElapsedMs)
    }

    @Test
    fun changedRecommendationRestartsWindow() {
        val controller = RoundNavLaneFocusController()
        controller.update(
            laneState(
                directions = listOf(
                    listOf(NavigationUpdate.DIRECTION_LEFT),
                    listOf(NavigationUpdate.DIRECTION_STRAIGHT)
                ),
                recommended = listOf(0)
            ),
            1_000L
        )
        controller.update(
            laneState(
                directions = listOf(
                    listOf(NavigationUpdate.DIRECTION_LEFT),
                    listOf(NavigationUpdate.DIRECTION_STRAIGHT)
                ),
                recommended = listOf(1)
            ),
            3_000L
        )

        assertEquals(7_000L, controller.deadlineElapsedMs)
        assertEquals(1, controller.lanes.indexOfFirst { it.recommended })
    }

    @Test
    fun rapidlyChangingLaneLayoutsDoNotKeepRestartingWindow() {
        val controller = RoundNavLaneFocusController()
        controller.update(
            laneState(
                directions = listOf(
                    listOf(NavigationUpdate.DIRECTION_LEFT)
                ),
                recommended = emptyList()
            ),
            1_000L
        )
        val firstDeadline = controller.deadlineElapsedMs

        val threeLanes = laneState(
            directions = listOf(
                listOf(NavigationUpdate.DIRECTION_LEFT),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            recommended = emptyList()
        )
        val fiveLanes = laneState(
            directions = List(5) {
                listOf(NavigationUpdate.DIRECTION_STRAIGHT)
            },
            recommended = emptyList()
        )
        val fourLanes = laneState(
            directions = List(4) {
                listOf(NavigationUpdate.DIRECTION_STRAIGHT)
            },
            recommended = emptyList()
        )

        assertFalse(controller.update(threeLanes, 1_500L))
        assertFalse(controller.update(fiveLanes, 2_500L))
        assertFalse(controller.update(fourLanes, 3_500L))
        assertEquals(firstDeadline, controller.deadlineElapsedMs)
    }

    @Test
    fun changedNavigationStepRestartsImmediately() {
        val controller = RoundNavLaneFocusController()
        controller.update(
            laneState(
                listOf(listOf(NavigationUpdate.DIRECTION_LEFT)),
                listOf(0)
            ),
            1_000L
        )
        val nextStep = laneState(
            listOf(listOf(NavigationUpdate.DIRECTION_RIGHT)),
            listOf(0)
        ).copy(
            maneuver = NavigationUpdate.DIRECTION_RIGHT,
            nextRoad = "阜通东大街"
        )

        assertTrue(controller.update(nextStep, 2_000L))
        assertEquals(6_000L, controller.deadlineElapsedMs)
    }

    @Test
    fun expiryDoesNotRetriggerFromTheSameRepeatedData() {
        val controller = RoundNavLaneFocusController()
        val state = laneState(
            directions = listOf(
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            recommended = listOf(0)
        )
        controller.update(state, 1_000L)

        assertTrue(controller.update(state, 5_000L))
        assertFalse(controller.update(state, 6_000L))
        assertFalse(controller.active)
    }

    @Test
    fun missingOrUnknownLaneDataNeverEntersFocus() {
        val controller = RoundNavLaneFocusController()
        val missing = laneState(emptyList(), emptyList())
        val unknown = laneState(
            listOf(listOf(NavigationUpdate.DIRECTION_UNKNOWN)),
            emptyList()
        )

        assertFalse(controller.update(missing, 1_000L))
        assertFalse(controller.update(unknown, 2_000L))
        assertFalse(controller.active)
    }

    @Test
    fun invalidNavigationEndsFocusImmediately() {
        val controller = RoundNavLaneFocusController()
        controller.update(
            laneState(
                listOf(listOf(NavigationUpdate.DIRECTION_LEFT)),
                listOf(0)
            ),
            1_000L
        )
        val finished = laneState(
            listOf(listOf(NavigationUpdate.DIRECTION_LEFT)),
            listOf(0)
        ).copy(
            active = false,
            phase = NavigationPhase.FINISHED
        )

        assertTrue(controller.update(finished, 2_000L))
        assertFalse(controller.active)
    }

    @Test
    fun marksUnavailableAvailableAndRecommendedLanes() {
        val controller = RoundNavLaneFocusController()
        val state = laneState(
            listOf(
                listOf(NavigationUpdate.DIRECTION_LEFT),
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            listOf(1)
        ).copy(maneuver = NavigationUpdate.DIRECTION_STRAIGHT)

        assertTrue(controller.update(state, 1_000L))
        assertFalse(controller.lanes[0].available)
        assertTrue(controller.lanes[1].available)
        assertTrue(controller.lanes[1].recommended)
        assertFalse(controller.lanes[2].available)
    }

    @Test
    fun colorsEachDirectionInACompositeLaneSeparately() {
        val controller = RoundNavLaneFocusController()
        val straightAndRight = laneState(
            listOf(
                listOf(
                    NavigationUpdate.DIRECTION_STRAIGHT,
                    NavigationUpdate.DIRECTION_RIGHT
                )
            ),
            emptyList()
        ).copy(maneuver = NavigationUpdate.DIRECTION_STRAIGHT)

        assertTrue(controller.update(straightAndRight, 1_000L))
        assertEquals(
            listOf(true, false),
            controller.lanes.single().directionAvailability
        )
    }

    @Test
    fun slightTurnKeepsStraightThroughLaneAvailable() {
        val controller = RoundNavLaneFocusController()
        val state = laneState(
            listOf(
                listOf(NavigationUpdate.DIRECTION_STRAIGHT),
                listOf(NavigationUpdate.DIRECTION_RIGHT)
            ),
            emptyList()
        ).copy(maneuver = NavigationUpdate.DIRECTION_SLIGHT_RIGHT)

        assertTrue(controller.update(state, 1_000L))
        assertTrue(controller.lanes[0].available)
        assertTrue(controller.lanes[1].available)
    }

    @Test
    fun officialLaneIconIdsDriveCardsWithoutSynthesizedDirections() {
        val controller = RoundNavLaneFocusController()
        val state = laneState(emptyList(), listOf(1)).copy(
            laneGuidance = listOf(
                LaneGuidance(
                    laneIconIds = listOf(9, 17, 22),
                    selectedIndex = 1,
                    recommendedIndices = listOf(1)
                )
            )
        )

        assertTrue(controller.update(state, 1_000L))
        assertEquals(listOf(9, 17, 22), controller.lanes.map { it.iconId })
        assertFalse(controller.lanes[0].available)
        assertTrue(controller.lanes[1].available)
        assertTrue(controller.lanes[1].recommended)
        assertTrue(controller.lanes[2].available)
        assertTrue(controller.lanes.all { it.directions.isEmpty() })
    }

    private fun laneState(
        directions: List<List<Int>>,
        recommended: List<Int>
    ): NavigationState = NavigationState(
        active = true,
        phase = NavigationPhase.ACTIVE,
        currentRoad = "民族大道",
        nextRoad = "广顺北大街",
        maneuver = NavigationUpdate.DIRECTION_LEFT,
        maneuverDistanceMeters = 300,
        remainingDistanceMeters = 3_000,
        remainingDurationSeconds = 1_080,
        laneGuidance = listOf(
            LaneGuidance(
                directions = directions.flatten(),
                laneDirections = directions,
                selectedIndex = recommended.firstOrNull() ?: -1,
                recommendedIndices = recommended
            )
        ),
        source = NavigationSource.AMAP_LINK,
        updatedAtElapsedMs = 1_000L,
        dataValid = true
    )
}
