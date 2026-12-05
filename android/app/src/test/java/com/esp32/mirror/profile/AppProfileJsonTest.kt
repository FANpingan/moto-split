package com.esp32.mirror.profile

import com.esp32.mirror.viewport.ViewportLayout
import com.esp32.mirror.viewport.ViewportMask
import com.esp32.mirror.viewport.ViewportMode
import com.esp32.mirror.viewport.ViewportRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProfileJsonTest {
    @Test
    fun profileJsonRoundTripPreservesLayoutAndOrientation() {
        val profile = AppProfile(
            profileName = "横屏导航",
            packageName = "com.autonavi.minimap",
            orientation = 2,
            layout = ViewportLayout(
                mode = ViewportMode.SPLIT_HORIZONTAL,
                topRegion = ViewportRegion(0.4f, 0.2f, 0.6f, 0.2f),
                touchEnabled = false,
                mask = ViewportMask.SQUARE
            )
        )
        val restored = AppProfile.fromJson(profile.toJson())
        assertEquals(profile.profileName, restored.profileName)
        assertEquals(profile.packageName, restored.packageName)
        assertEquals(profile.orientation, restored.orientation)
        assertEquals(ViewportMode.SPLIT_HORIZONTAL, restored.layout.mode)
        assertTrue(!restored.layout.touchEnabled)
        assertEquals(ViewportMask.SQUARE, restored.layout.mask)
    }

    @Test
    fun selectorPrefersExactPackageAndOrientation() {
        val global = AppProfile.globalDefault()
        val anyOrientation = AppProfile(
            profileName = "任意方向",
            packageName = "com.autonavi.minimap",
            orientation = 0,
            layout = ViewportLayout()
        )
        val landscape = AppProfile(
            profileName = "横屏导航",
            packageName = "com.autonavi.minimap",
            orientation = 2,
            layout = ViewportLayout(mode = ViewportMode.SPLIT_HORIZONTAL)
        )
        val selected = AppProfileSelector.select(
            listOf(global, anyOrientation, landscape),
            "com.autonavi.minimap",
            2
        )
        assertEquals("横屏导航", selected?.profileName)
    }

    @Test
    fun selectorFallsBackToGlobalDefault() {
        val selected = AppProfileSelector.select(
            listOf(AppProfile.globalDefault()),
            "com.example.unknown",
            1
        )
        assertEquals(AppProfile.GLOBAL_PACKAGE, selected?.packageName)
    }

    @Test
    fun selectorUsesMostRecentlySavedMatchingProfile() {
        val older = AppProfile(
            profileName = "旧方案",
            packageName = "tv.danmaku.bili",
            orientation = 1,
            layout = ViewportLayout(),
            lastUpdated = 100L
        )
        val newer = AppProfile(
            profileName = "新方案",
            packageName = "tv.danmaku.bili",
            orientation = 1,
            layout = ViewportLayout(mode = ViewportMode.SPLIT_HORIZONTAL),
            lastUpdated = 200L
        )

        val selected = AppProfileSelector.select(
            listOf(older, newer),
            "tv.danmaku.bili",
            1
        )

        assertEquals("新方案", selected?.profileName)
    }
}
