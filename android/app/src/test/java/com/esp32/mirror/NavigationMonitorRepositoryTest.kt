package com.esp32.mirror

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NavigationMonitorRepositoryTest {
    @Before
    fun setUp() {
        NavigationMonitorRepository.resetForTest()
    }

    @After
    fun tearDown() {
        NavigationMonitorRepository.resetForTest()
    }

    @Test
    fun recordsLatestNavigationStateAndRawFields() {
        val state = NavigationState(
            active = true,
            phase = NavigationPhase.ACTIVE,
            currentRoad = "民族大道",
            nextRoad = "珞狮南路",
            maneuver = NavigationUpdate.DIRECTION_LEFT,
            maneuverDistanceMeters = 300,
            source = NavigationSource.NOTIFICATION,
            updatedAtElapsedMs = 1_000L,
            dataValid = true
        )
        NavigationMonitorRepository.recordNotification(
            receivedAtWallMs = 10_000L,
            title = "高德地图",
            text = "前方300米左转进入珞狮南路",
            state = state,
            fields = listOf(
                NavigationMonitorField("KEY_TYPE", "Integer", "10001")
            )
        )

        val snapshot = NavigationMonitorRepository.snapshot()
        assertEquals(1, snapshot.events.size)
        assertEquals("民族大道", snapshot.latestEvent?.state?.currentRoad)
        assertEquals(
            "10001",
            snapshot.latestEvent?.fields?.first()?.value
        )
    }

    @Test
    fun keepsHistoryBounded() {
        repeat(35) { index ->
            NavigationMonitorRepository.recordNotification(
                receivedAtWallMs = index.toLong(),
                title = "高德地图",
                text = "第 $index 条",
                state = null,
                fields = emptyList()
            )
        }

        val snapshot = NavigationMonitorRepository.snapshot()
        assertEquals(30, snapshot.events.size)
        assertEquals("第 34 条", snapshot.latestEvent?.text)
        assertEquals("第 5 条", snapshot.events.last().text)
    }

    @Test
    fun listenerStateSurvivesHistoryClear() {
        NavigationMonitorRepository.setListenerConnected(true)
        NavigationMonitorRepository.recordActiveSnapshot(
            count = 3,
            packages = listOf(
                "com.autonavi.minimap",
                "android",
                "com.autonavi.minimap"
            )
        )
        NavigationMonitorRepository.clearEvents()

        val snapshot = NavigationMonitorRepository.snapshot()
        assertTrue(snapshot.listenerConnected)
        assertEquals(3, snapshot.activeNotificationCount)
        assertEquals(
            listOf("android", "com.autonavi.minimap"),
            snapshot.visiblePackages
        )
        assertTrue(snapshot.events.isEmpty())
    }

    @Test
    fun rawFieldDescriptionsSkipBinaryValues() {
        val fields = NavigationMonitorRepository.describeValues(
            linkedMapOf(
                "CUR_SPEED" to 42,
                "CUR_ROAD_NAME" to "民族大道",
                "android.largeIcon" to "binary",
                "NEXT_ROAD_NAME" to null
            )
        )

        assertEquals(
            listOf("CUR_ROAD_NAME", "CUR_SPEED", "NEXT_ROAD_NAME"),
            fields.map { it.key }
        )
        assertFalse(fields.any { it.key == "android.largeIcon" })
    }

    @Test
    fun recordsNavigationNotificationRelaySource() {
        NavigationMonitorRepository.recordNotification(
            receivedAtWallMs = 12_000L,
            title = "高德地图",
            text = "前方300米右转",
            state = null,
            fields = emptyList(),
            source = NavigationMonitorSource.NAVIGATION_NOTIFICATION
        )

        assertEquals(
            NavigationMonitorSource.NAVIGATION_NOTIFICATION,
            NavigationMonitorRepository.snapshot().latestEvent?.source
        )
    }
}
