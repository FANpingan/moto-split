package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ViewportControllerLegacyTest {
    @Test
    fun centerMapsToCenterAndOutsideMapsToNull() {
        val controller = ViewportController(240, 0)
        controller.setCoverMode(true)
        val snapshot = controller.snapshot(1080, 2400)
        assertEquals(1080, snapshot.sourceCropWidth)
        assertEquals(1080, snapshot.sourceCropHeight)
        assertEquals(240, snapshot.destinationWidth)
        assertEquals(240, snapshot.destinationHeight)
        val center = snapshot.sourcePointForLcd(120f, 120f)
        assertNotNull(center)
        assertEquals(540f, center!!.x, 1f)
        assertEquals(1200f, center.y, 1f)
        assertNull(snapshot.sourcePointForLcd(-1f, 120f))
    }

    @Test
    fun resetAndZoomIncrementVersion() {
        val controller = ViewportController(240, 5)
        val initial = controller.currentVersion()
        controller.zoomBy(1.2f, 120f, 120f)
        val zoomed = controller.currentVersion()
        controller.reset()
        val reset = controller.currentVersion()
        assertEquals(initial + 1, zoomed)
        assertEquals(zoomed + 1, reset)
    }
}
