package com.esp32.mirror.viewport

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF

class ViewportRenderer {
    private val path = Path()
    private val source = Rect()
    private val destination = RectF()

    fun render(
        sourceBitmap: Bitmap,
        sourceWidth: Int,
        sourceHeight: Int,
        snapshot: ViewportLayoutSnapshot,
        outputCanvas: Canvas,
        paint: Paint
    ): ViewportLayoutSnapshot {
        outputCanvas.drawColor(Color.BLACK)
        outputCanvas.save()
        if (snapshot.layout.mask == ViewportMask.CIRCLE) {
            path.reset()
            path.addCircle(
                ViewportGeometry.OUTPUT_RADIUS,
                ViewportGeometry.OUTPUT_RADIUS,
                ViewportGeometry.OUTPUT_RADIUS,
                Path.Direction.CW
            )
            outputCanvas.clipPath(path)
        }
        when (snapshot.layout.mode) {
            ViewportMode.SINGLE -> {
                if (snapshot.layout.singleRegion.enabled) {
                    drawRegion(
                        sourceBitmap,
                        sourceWidth,
                        sourceHeight,
                        snapshot.layout.singleRegion,
                        aspectRatio = 1f,
                        outputCanvas,
                        RectF(
                            0f,
                            0f,
                            ViewportGeometry.OUTPUT_SIZE.toFloat(),
                            ViewportGeometry.OUTPUT_SIZE.toFloat()
                        ),
                        paint
                    )
                }
            }
            ViewportMode.SPLIT_HORIZONTAL -> {
                if (snapshot.layout.topRegion.enabled) {
                    drawRegion(
                        sourceBitmap,
                        sourceWidth,
                        sourceHeight,
                        snapshot.layout.topRegion,
                        aspectRatio = 2f,
                        outputCanvas,
                        RectF(
                            0f,
                            0f,
                            ViewportGeometry.OUTPUT_SIZE.toFloat(),
                            ViewportGeometry.HALF_HEIGHT.toFloat()
                        ),
                        paint
                    )
                }
                if (snapshot.layout.bottomRegion.enabled) {
                    drawRegion(
                        sourceBitmap,
                        sourceWidth,
                        sourceHeight,
                        snapshot.layout.bottomRegion,
                        aspectRatio = 2f,
                        outputCanvas,
                        RectF(
                            0f,
                            ViewportGeometry.HALF_HEIGHT.toFloat(),
                            ViewportGeometry.OUTPUT_SIZE.toFloat(),
                            ViewportGeometry.OUTPUT_SIZE.toFloat()
                        ),
                        paint
                    )
                }
            }
            ViewportMode.LEGACY -> Unit
        }
        outputCanvas.restore()
        return snapshot
    }

    private fun drawRegion(
        sourceBitmap: Bitmap,
        sourceWidth: Int,
        sourceHeight: Int,
        region: ViewportRegion,
        aspectRatio: Float,
        canvas: Canvas,
        destinationRect: RectF,
        paint: Paint
    ) {
        val crop = ViewportGeometry.sourceRect(
            region,
            sourceWidth,
            sourceHeight,
            aspectRatio
        )
        if (crop.width <= 0f || crop.height <= 0f) return
        source.set(
            crop.left.toInt().coerceAtLeast(0),
            crop.top.toInt().coerceAtLeast(0),
            crop.right.toInt().coerceAtMost(sourceWidth),
            crop.bottom.toInt().coerceAtMost(sourceHeight)
        )
        destination.set(destinationRect)
        canvas.drawBitmap(sourceBitmap, source, destination, paint)
    }
}
