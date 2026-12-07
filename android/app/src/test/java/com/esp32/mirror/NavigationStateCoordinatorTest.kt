package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationStateCoordinatorTest {
    @Test
    fun amapLinkWinsOverBroadcastAndNotification() {
        val coordinator = NavigationStateCoordinator()
        val broadcast = state(
            source = NavigationSource.AMAP_BROADCAST,
            updatedAt = 2_000L,
            road = "广播道路"
        )
        val link = state(
            source = NavigationSource.AMAP_LINK,
            updatedAt = 2_000L,
            road = "LinkSDK道路"
        )

        assertEquals(link, coordinator.offer(link, 2_000L))
        assertNull(coordinator.offer(broadcast, 2_000L))
        assertEquals(link, coordinator.snapshot(2_000L))
    }

    @Test
    fun freshBroadcastWinsOverNotification() {
        val coordinator = NavigationStateCoordinator()
        val broadcast = state(
            source = NavigationSource.AMAP_BROADCAST,
            updatedAt = 1_000L,
            road = "三环线"
        )
        val notification = state(
            source = NavigationSource.NOTIFICATION,
            updatedAt = 2_000L,
            road = "正在导航"
        )

        assertEquals(broadcast, coordinator.offer(broadcast, 2_000L))
        assertNull(coordinator.offer(notification, 2_000L))
        assertEquals(broadcast, coordinator.snapshot(2_000L))
    }

    @Test
    fun expiredBroadcastAllowsNotificationFallback() {
        val coordinator = NavigationStateCoordinator()
        val broadcast = state(
            source = NavigationSource.AMAP_BROADCAST,
            updatedAt = 1_000L,
            road = "民族大道"
        )
        val notification = state(
            source = NavigationSource.NOTIFICATION,
            updatedAt = 12_000L,
            road = ""
        )

        coordinator.offer(broadcast, 2_000L)
        assertEquals(notification, coordinator.offer(notification, 12_000L))
        assertEquals(notification, coordinator.snapshot(12_000L))
    }

    @Test
    fun storedNotificationTakesOverWhenBroadcastExpires() {
        val coordinator = NavigationStateCoordinator()
        val broadcast = state(
            source = NavigationSource.AMAP_BROADCAST,
            updatedAt = 1_000L,
            road = "三环线"
        )
        val notification = state(
            source = NavigationSource.NOTIFICATION,
            updatedAt = 2_000L,
            road = ""
        )

        coordinator.offer(broadcast, 2_000L)
        assertNull(coordinator.offer(notification, 2_000L))
        assertEquals(broadcast, coordinator.snapshot(2_000L))
        assertEquals(notification, coordinator.snapshot(8_000L))
    }

    @Test
    fun rejectsInvalidFutureAndOutOfOrderState() {
        val coordinator = NavigationStateCoordinator()
        val valid = state(
            source = NavigationSource.AMAP_BROADCAST,
            updatedAt = 5_000L,
            road = "三环线"
        )
        coordinator.offer(valid, 5_000L)

        assertNull(
            coordinator.offer(
                state(
                    source = NavigationSource.AMAP_BROADCAST,
                    updatedAt = 4_000L,
                    road = "旧道路"
                ),
                5_000L
            )
        )
        assertNull(
            coordinator.offer(
                state(
                    source = NavigationSource.AMAP_BROADCAST,
                    updatedAt = 6_000L,
                    road = "未来数据"
                ),
                5_000L
            )
        )
        assertNull(
            coordinator.offer(
                state(
                    source = NavigationSource.NONE,
                    updatedAt = 5_000L,
                    road = ""
                ),
                5_000L
            )
        )
        assertEquals(valid, coordinator.snapshot(5_000L))
    }

    private fun state(
        source: NavigationSource,
        updatedAt: Long,
        road: String
    ) = NavigationState(
        active = true,
        phase = NavigationPhase.ACTIVE,
        currentRoad = road,
        source = source,
        updatedAtElapsedMs = updatedAt,
        dataValid = true
    )
}
