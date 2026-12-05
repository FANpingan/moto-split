package com.esp32.mirror

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ViewportSourcePoint(
    val x: Float,
    val y: Float
)

data class ViewportSnapshot(
    val version: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val sourceLeft: Int,
    val sourceTop: Int,
    val sourceRight: Int,
    val sourceBottom: Int,
    val destinationLeft: Int,
    val destinationTop: Int,
    val destinationRight: Int,
    val destinationBottom: Int,
    val zoom: Float
) {
    val sourceCropWidth: Int
        get() = sourceRight - sourceLeft
    val sourceCropHeight: Int
        get() = sourceBottom - sourceTop
    val destinationWidth: Int
        get() = destinationRight - destinationLeft
    val destinationHeight: Int
        get() = destinationBottom - destinationTop

    fun sourcePointForLcd(x: Float, y: Float): ViewportSourcePoint? {
        if (destinationWidth <= 0 || destinationHeight <= 0 ||
            x < destinationLeft || x >= destinationRight ||
            y < destinationTop || y >= destinationBottom
        ) {
            return null
        }
        val normalizedX =
            (x - destinationLeft) / destinationWidth.toFloat()
        val normalizedY =
            (y - destinationTop) / destinationHeight.toFloat()
        return ViewportSourcePoint(
            sourceLeft + normalizedX * sourceCropWidth,
            sourceTop + normalizedY * sourceCropHeight
        )
    }
}

class ViewportController(
    private val outputSize: Int,
    private val verticalOffsetPx: Int
) {
    companion object {
        private const val MAX_ZOOM = 8.0f
    }

    private var sourceWidth = 0
    private var sourceHeight = 0
    private var centerX = 0f
    private var centerY = 0f
    private var zoom = 1.0f
    private var coverMode = true
    private var version = 1

    @Synchronized
    fun setCoverMode(enabled: Boolean) {
        if (coverMode == enabled) return
        coverMode = enabled
        reset()
    }

    @Synchronized
    fun snapshot(width: Int, height: Int): ViewportSnapshot {
        updateSourceSize(width, height)
        return createSnapshot()
    }

    @Synchronized
    fun panByLcdPixels(dx: Float, dy: Float) {
        val current = createSnapshot()
        if (current.destinationWidth <= 0 || current.destinationHeight <= 0) {
            return
        }
        val sourcePerLcdX =
            current.sourceCropWidth / current.destinationWidth.toFloat()
        val sourcePerLcdY =
            current.sourceCropHeight / current.destinationHeight.toFloat()
        centerX -= dx * sourcePerLcdX
        centerY -= dy * sourcePerLcdY
        clampCenter(createCropDimensions())
        version++
    }

    @Synchronized
    fun zoomBy(ratio: Float, lcdAnchorX: Float, lcdAnchorY: Float) {
        if (!ratio.isFinite() || ratio <= 0.0f) return
        val before = createSnapshot()
        val anchor = before.sourcePointForLcd(lcdAnchorX, lcdAnchorY)
            ?: ViewportSourcePoint(centerX, centerY)
        val normalizedX =
            ((lcdAnchorX - before.destinationLeft) /
                max(before.destinationWidth, 1)).coerceIn(0.0f, 1.0f)
        val normalizedY =
            ((lcdAnchorY - before.destinationTop) /
                max(before.destinationHeight, 1)).coerceIn(0.0f, 1.0f)

        zoom = (zoom * ratio).coerceIn(minimumZoom(), MAX_ZOOM)
        val dimensions = createCropDimensions()
        centerX = anchor.x - (normalizedX - 0.5f) * dimensions.first
        centerY = anchor.y - (normalizedY - 0.5f) * dimensions.second
        clampCenter(dimensions)
        version++
    }

    @Synchronized
    fun reset() {
        centerX = sourceWidth * 0.5f
        centerY = sourceHeight * 0.5f
        zoom = 1.0f
        clampCenter(createCropDimensions())
        version++
    }

    @Synchronized
    fun currentVersion(): Int = version

    private fun updateSourceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 ||
            (sourceWidth == width && sourceHeight == height)
        ) {
            return
        }
        val normalizedX =
            if (sourceWidth > 0) centerX / sourceWidth else 0.5f
        val normalizedY =
            if (sourceHeight > 0) centerY / sourceHeight else 0.5f
        sourceWidth = width
        sourceHeight = height
        centerX = normalizedX.coerceIn(0.0f, 1.0f) * width
        centerY = normalizedY.coerceIn(0.0f, 1.0f) * height
        zoom = zoom.coerceIn(minimumZoom(), MAX_ZOOM)
        clampCenter(createCropDimensions())
        version++
    }

    private fun minimumZoom(): Float {
        if (sourceWidth <= 0 || sourceHeight <= 0 || !coverMode) return 1.0f
        return min(sourceWidth, sourceHeight).toFloat() /
            max(sourceWidth, sourceHeight).toFloat()
    }

    private fun baseCropSide(): Float {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 1.0f
        return if (coverMode) {
            min(sourceWidth, sourceHeight).toFloat()
        } else {
            max(sourceWidth, sourceHeight).toFloat()
        }
    }

    private fun createCropDimensions(): Pair<Float, Float> {
        val requested = baseCropSide() / zoom
        return Pair(
            min(sourceWidth.toFloat(), requested).coerceAtLeast(1.0f),
            min(sourceHeight.toFloat(), requested).coerceAtLeast(1.0f)
        )
    }

    private fun clampCenter(dimensions: Pair<Float, Float>) {
        val halfWidth = dimensions.first * 0.5f
        val halfHeight = dimensions.second * 0.5f
        centerX = centerX.coerceIn(
            min(halfWidth, sourceWidth - halfWidth),
            max(halfWidth, sourceWidth - halfWidth)
        )
        centerY = centerY.coerceIn(
            min(halfHeight, sourceHeight - halfHeight),
            max(halfHeight, sourceHeight - halfHeight)
        )
    }

    private fun createSnapshot(): ViewportSnapshot {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return ViewportSnapshot(
                version, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, zoom
            )
        }
        val dimensions = createCropDimensions()
        clampCenter(dimensions)
        val cropWidth = dimensions.first.roundToInt()
        val cropHeight = dimensions.second.roundToInt()
        val left = (centerX - dimensions.first * 0.5f).roundToInt()
            .coerceIn(0, max(0, sourceWidth - cropWidth))
        val top = (centerY - dimensions.second * 0.5f).roundToInt()
            .coerceIn(0, max(0, sourceHeight - cropHeight))
        val right = min(sourceWidth, left + cropWidth)
        val bottom = min(sourceHeight, top + cropHeight)

        val scale = min(
            outputSize.toFloat() / (right - left).coerceAtLeast(1),
            outputSize.toFloat() / (bottom - top).coerceAtLeast(1)
        )
        val destinationWidth = ((right - left) * scale).roundToInt()
            .coerceIn(1, outputSize)
        val destinationHeight = ((bottom - top) * scale).roundToInt()
            .coerceIn(1, outputSize)
        val destinationLeft = (outputSize - destinationWidth) / 2
        val destinationTop =
            (outputSize - destinationHeight) / 2 + verticalOffsetPx

        return ViewportSnapshot(
            version = version,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            sourceLeft = left,
            sourceTop = top,
            sourceRight = right,
            sourceBottom = bottom,
            destinationLeft = destinationLeft,
            destinationTop = destinationTop,
            destinationRight = destinationLeft + destinationWidth,
            destinationBottom = destinationTop + destinationHeight,
            zoom = zoom
        )
    }
}
