package com.esp32.mirror.viewport

import kotlin.math.min

data class SourceRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

object ViewportGeometry {
    const val OUTPUT_SIZE = 240
    const val HALF_HEIGHT = OUTPUT_SIZE / 2
    const val OUTPUT_RADIUS = OUTPUT_SIZE / 2f

    fun sourceRect(
        region: ViewportRegion,
        sourceWidth: Int,
        sourceHeight: Int,
        aspectRatio: Float
    ): SourceRect {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return SourceRect(0f, 0f, 0f, 0f)
        }
        val requestedWidth = region.normalizedWidth * sourceWidth
        val requestedHeight = region.normalizedHeight * sourceHeight
        var width = min(requestedWidth, requestedHeight * aspectRatio)
        width = width.coerceIn(1f, sourceWidth.toFloat())
        var height = width / aspectRatio
        if (height > sourceHeight) {
            height = sourceHeight.toFloat()
            width = height * aspectRatio
        }
        val centerX = region.normalizedCenterX * sourceWidth
        val centerY = region.normalizedCenterY * sourceHeight
        val left = (centerX - width * 0.5f)
            .coerceIn(0f, sourceWidth - width)
        val top = (centerY - height * 0.5f)
            .coerceIn(0f, sourceHeight - height)
        return SourceRect(left, top, left + width, top + height)
    }

    fun regionForPixelRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        sourceWidth: Int,
        sourceHeight: Int
    ): ViewportRegion {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return ViewportRegion.singleDefault()
        }
        return ViewportRegion(
            normalizedCenterX = ((left + right) * 0.5f / sourceWidth),
            normalizedCenterY = ((top + bottom) * 0.5f / sourceHeight),
            normalizedWidth = ((right - left) / sourceWidth),
            normalizedHeight = ((bottom - top) / sourceHeight)
        ).normalized()
    }

    fun moveRegion(
        region: ViewportRegion,
        centerDxNormalized: Float,
        centerDyNormalized: Float
    ): ViewportRegion = region.copy(
        normalizedCenterX = region.normalizedCenterX + centerDxNormalized,
        normalizedCenterY = region.normalizedCenterY + centerDyNormalized
    ).normalized()

    fun resizeRegionForAspect(
        region: ViewportRegion,
        scale: Float,
        sourceWidth: Int,
        sourceHeight: Int,
        aspectRatio: Float
    ): ViewportRegion {
        if (sourceWidth <= 0 || sourceHeight <= 0 || !scale.isFinite() || scale <= 0f) {
            return region.normalized()
        }
        val rect = sourceRect(region, sourceWidth, sourceHeight, aspectRatio)
        val newWidth = (rect.width * scale)
            .coerceAtLeast(1f)
            .coerceAtMost(sourceWidth.toFloat())
        val newHeight = (newWidth / aspectRatio)
            .coerceAtLeast(1f)
            .coerceAtMost(sourceHeight.toFloat())
        val adjustedWidth = if (newHeight * aspectRatio > sourceWidth) {
            sourceWidth.toFloat()
        } else {
            newHeight * aspectRatio
        }
        val centerX = region.normalizedCenterX * sourceWidth
        val centerY = region.normalizedCenterY * sourceHeight
        val left = (centerX - adjustedWidth * 0.5f)
            .coerceIn(0f, sourceWidth - adjustedWidth)
        val top = (centerY - newHeight * 0.5f)
            .coerceIn(0f, sourceHeight - newHeight)
        return regionForPixelRect(
            left,
            top,
            left + adjustedWidth,
            top + newHeight,
            sourceWidth,
            sourceHeight
        )
    }

    fun insideCircle(lcdX: Float, lcdY: Float): Boolean {
        val dx = lcdX - OUTPUT_RADIUS
        val dy = lcdY - OUTPUT_RADIUS
        return dx * dx + dy * dy <= OUTPUT_RADIUS * OUTPUT_RADIUS
    }
}
