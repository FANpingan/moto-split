package com.esp32.mirror.viewport

data class MappedSourcePoint(
    val x: Float,
    val y: Float
)

data class MappedGesture(
    val start: MappedSourcePoint,
    val end: MappedSourcePoint
)

object ViewportGestureMapper {
    fun map(
        snapshot: ViewportLayoutSnapshot,
        startLcdX: Float,
        startLcdY: Float,
        endLcdX: Float,
        endLcdY: Float,
        sourceWidth: Int,
        sourceHeight: Int
    ): MappedGesture? {
        if (!snapshot.layout.touchEnabled ||
            sourceWidth <= 0 || sourceHeight <= 0 ||
            !insideActiveMask(snapshot, startLcdX, startLcdY) ||
            !insideActiveMask(snapshot, endLcdX, endLcdY)
        ) {
            return null
        }
        return when (snapshot.layout.mode) {
            ViewportMode.SINGLE -> {
                if (!snapshot.layout.singleRegion.enabled) return null
                val crop = ViewportGeometry.sourceRect(
                    snapshot.layout.singleRegion,
                    sourceWidth,
                    sourceHeight,
                    aspectRatio = 1f
                )
                MappedGesture(
                    mapPoint(startLcdX, startLcdY, 0f, 0f, 240f, 240f, crop),
                    mapPoint(endLcdX, endLcdY, 0f, 0f, 240f, 240f, crop)
                )
            }
            ViewportMode.SPLIT_HORIZONTAL -> {
                val startTop = startLcdY < ViewportGeometry.HALF_HEIGHT
                val endTop = endLcdY < ViewportGeometry.HALF_HEIGHT
                if (startTop != endTop) return null
                val region = if (startTop) {
                    snapshot.layout.topRegion
                } else {
                    snapshot.layout.bottomRegion
                }
                if (!region.enabled) return null
                val crop = ViewportGeometry.sourceRect(
                    region,
                    sourceWidth,
                    sourceHeight,
                    aspectRatio = 2f
                )
                val top = if (startTop) 0f else ViewportGeometry.HALF_HEIGHT.toFloat()
                MappedGesture(
                    mapPoint(
                        startLcdX,
                        startLcdY,
                        0f,
                        top,
                        240f,
                        ViewportGeometry.HALF_HEIGHT.toFloat(),
                        crop
                    ),
                    mapPoint(
                        endLcdX,
                        endLcdY,
                        0f,
                        top,
                        240f,
                        ViewportGeometry.HALF_HEIGHT.toFloat(),
                        crop
                    )
                )
            }
            ViewportMode.LEGACY -> null
        }
    }

    private fun insideActiveMask(
        snapshot: ViewportLayoutSnapshot,
        lcdX: Float,
        lcdY: Float
    ): Boolean = when (snapshot.layout.mask) {
        ViewportMask.CIRCLE -> ViewportGeometry.insideCircle(lcdX, lcdY)
        ViewportMask.SQUARE ->
            lcdX >= 0f && lcdX <= ViewportGeometry.OUTPUT_SIZE &&
                lcdY >= 0f && lcdY <= ViewportGeometry.OUTPUT_SIZE
    }

    private fun mapPoint(
        lcdX: Float,
        lcdY: Float,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        crop: SourceRect
    ): MappedSourcePoint {
        val localX = ((lcdX - left) / width).coerceIn(0f, 1f)
        val localY = ((lcdY - top) / height).coerceIn(0f, 1f)
        return MappedSourcePoint(
            crop.left + localX * crop.width,
            crop.top + localY * crop.height
        )
    }
}
