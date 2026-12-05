package com.esp32.mirror.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ViewportGestureMapperTest {
    @Test
    fun singleRegionMapsLcdCenterToRegionCenter() {
        val region = ViewportRegion(0.5f, 0.5f, 0.5f, 0.5f)
        val snapshot = ViewportLayoutSnapshot(
            10,
            ViewportLayout(mode = ViewportMode.SINGLE, singleRegion = region)
        )
        val mapped = ViewportGestureMapper.map(
            snapshot,
            120f,
            120f,
            120f,
            120f,
            1000,
            2000
        )
        assertNotNull(mapped)
        assertEquals(500f, mapped!!.start.x, 0.1f)
        assertEquals(1000f, mapped.start.y, 0.1f)
    }

    @Test
    fun splitUsesTopForYBelow120() {
        val top = ViewportRegion(0.5f, 0.1f, 0.8f, 0.16f)
        val bottom = ViewportRegion(0.5f, 0.9f, 0.8f, 0.16f)
        val snapshot = ViewportLayoutSnapshot(
            11,
            ViewportLayout(
                mode = ViewportMode.SPLIT_HORIZONTAL,
                topRegion = top,
                bottomRegion = bottom
            )
        )
        val mapped = ViewportGestureMapper.map(
            snapshot,
            120f,
            60f,
            120f,
            60f,
            1000,
            2000
        )
        assertNotNull(mapped)
        assertEquals(200f, mapped!!.start.y, 1f)
    }

    @Test
    fun splitRejectsGestureAcrossDivider() {
        val snapshot = ViewportLayoutSnapshot(
            12,
            ViewportLayout(mode = ViewportMode.SPLIT_HORIZONTAL)
        )
        assertNull(
            ViewportGestureMapper.map(
                snapshot,
                120f,
                100f,
                120f,
                140f,
                1000,
                2000
            )
        )
    }

    @Test
    fun circleOutsideTouchIsRejected() {
        val snapshot = ViewportLayoutSnapshot(
            13,
            ViewportLayout(mode = ViewportMode.SINGLE)
        )
        assertNull(
            ViewportGestureMapper.map(
                snapshot,
                5f,
                5f,
                5f,
                5f,
                1000,
                2000
            )
        )
    }

    @Test
    fun squareMaskAllowsCornerThatCircleRejects() {
        val source = ViewportLayoutSnapshot(
            14,
            ViewportLayout(
                mode = ViewportMode.SINGLE,
                mask = ViewportMask.SQUARE
            )
        )
        assertNotNull(
            ViewportGestureMapper.map(
                source,
                5f,
                5f,
                5f,
                5f,
                1000,
                2000
            )
        )
        assertNull(
            ViewportGestureMapper.map(
                source.copy(layout = source.layout.copy(mask = ViewportMask.CIRCLE)),
                5f,
                5f,
                5f,
                5f,
                1000,
                2000
            )
        )
    }
}
