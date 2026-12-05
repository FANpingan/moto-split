package com.esp32.mirror.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportGeometryTest {
    @Test
    fun singleRegionKeepsSquareSourcePixelsInPortrait() {
        val rect = ViewportGeometry.sourceRect(
            ViewportRegion(0.5f, 0.5f, 0.8f, 0.5f),
            1080,
            2400,
            aspectRatio = 1f
        )
        assertEquals(rect.width, rect.height, 0.01f)
    }

    @Test
    fun singleResetUsesTheLargestSquareOnTheShortScreenAxis() {
        val rect = ViewportGeometry.sourceRect(
            ViewportRegion.singleDefault(),
            1080,
            2400,
            aspectRatio = 1f
        )

        assertEquals(1080f, rect.width, 0.01f)
        assertEquals(1080f, rect.height, 0.01f)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(660f, rect.top, 0.01f)
    }

    @Test
    fun splitRegionKeepsTwoToOneSourcePixels() {
        val rect = ViewportGeometry.sourceRect(
            ViewportRegion(0.5f, 0.25f, 0.9f, 0.2f),
            1080,
            2400,
            aspectRatio = 2f
        )
        assertEquals(2f, rect.width / rect.height, 0.01f)
    }

    @Test
    fun moveAndResizeStayInsideSourceBounds() {
        val moved = ViewportGeometry.moveRegion(
            ViewportRegion.singleDefault(),
            2f,
            -2f
        )
        val resized = ViewportGeometry.resizeRegionForAspect(
            moved,
            2f,
            1080,
            2400,
            1f
        )
        val rect = ViewportGeometry.sourceRect(resized, 1080, 2400, 1f)
        assertTrue(rect.left >= 0f)
        assertTrue(rect.top >= 0f)
        assertTrue(rect.right <= 1080f)
        assertTrue(rect.bottom <= 2400f)
    }

    @Test
    fun circularMaskRejectsCornersAndAcceptsCenter() {
        assertTrue(ViewportGeometry.insideCircle(120f, 120f))
        assertFalse(ViewportGeometry.insideCircle(0f, 0f))
        assertFalse(ViewportGeometry.insideCircle(239f, 239f))
    }

    @Test
    fun sameNormalizedRegionAdaptsToResolutionChange() {
        val region = ViewportRegion(0.5f, 0.5f, 0.5f, 0.9f)
        val portrait = ViewportGeometry.sourceRect(region, 1080, 2400, 1f)
        val landscape = ViewportGeometry.sourceRect(region, 2400, 1080, 1f)
        assertEquals(portrait.width, portrait.height, 0.01f)
        assertEquals(landscape.width, landscape.height, 0.01f)
        assertTrue(landscape.width > portrait.width)
    }

    @Test
    fun maximumScaleFillsTheNarrowSourceDimension() {
        val region = ViewportGeometry.resizeRegionForAspect(
            ViewportRegion.singleDefault(),
            10_000f,
            1080,
            2400,
            1f
        )
        val rect = ViewportGeometry.sourceRect(region, 1080, 2400, 1f)

        assertEquals(1080f, rect.width, 0.01f)
        assertEquals(1080f, rect.height, 0.01f)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(660f, rect.top, 0.01f)
    }

    @Test
    fun splitMaximumScaleFillsWidthWithoutCrossingTheSourceBounds() {
        val region = ViewportGeometry.resizeRegionForAspect(
            ViewportRegion.topDefault(),
            10_000f,
            1080,
            2400,
            2f
        )
        val rect = ViewportGeometry.sourceRect(region, 1080, 2400, 2f)

        assertEquals(1080f, rect.width, 0.01f)
        assertEquals(540f, rect.height, 0.01f)
        assertEquals(0f, rect.left, 0.01f)
        assertTrue(rect.top >= 0f)
        assertTrue(rect.bottom <= 2400f)
    }
}
