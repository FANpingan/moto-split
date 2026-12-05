package com.esp32.mirror.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartViewportControllerTest {
    @Test
    fun layoutChangesIncrementVersion() {
        val controller = SmartViewportController()
        val first = controller.snapshot().version
        controller.setLayout(ViewportLayout(mode = ViewportMode.SPLIT_HORIZONTAL))
        val second = controller.snapshot().version
        controller.panByLcdPixels(5f, 5f)
        val third = controller.snapshot().version
        assertNotEquals(first, second)
        assertNotEquals(second, third)
    }

    @Test
    fun resetRestoresExpectedModeDefaults() {
        val controller = SmartViewportController()
        controller.setLayout(
            ViewportLayout(
                mode = ViewportMode.SPLIT_HORIZONTAL,
                topRegion = ViewportRegion(0.2f, 0.2f, 0.2f, 0.2f),
                bottomRegion = ViewportRegion(0.8f, 0.8f, 0.2f, 0.2f)
            )
        )
        val reset = controller.reset().layout
        assertEquals(0.25f, reset.topRegion.normalizedCenterY, 0.001f)
        assertEquals(0.75f, reset.bottomRegion.normalizedCenterY, 0.001f)
    }

    @Test
    fun staleViewportPacketIsRejected() {
        assertTrue(ViewportVersionGuard.accepts(21, 21))
        assertTrue(!ViewportVersionGuard.accepts(20, 21))
        assertTrue(ViewportVersionGuard.requiresKeyframe(20, 21))
        assertTrue(!ViewportVersionGuard.requiresKeyframe(21, 21))
    }
}
