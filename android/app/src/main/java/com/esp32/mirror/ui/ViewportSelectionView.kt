package com.esp32.mirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.esp32.mirror.viewport.ViewportGeometry
import com.esp32.mirror.viewport.ViewportLayout
import com.esp32.mirror.viewport.ViewportMask
import com.esp32.mirror.viewport.ViewportMode
import com.esp32.mirror.viewport.ViewportRegion
import kotlin.math.min

class ViewportSelectionView(context: Context) : View(context) {
    private enum class Area { SINGLE, TOP, BOTTOM }
    private enum class SelectionShape {
        CIRCLE,
        SQUARE,
        TOP_HALF,
        BOTTOM_HALF,
        TOP_RECT,
        BOTTOM_RECT
    }

    var sourceBitmap: Bitmap? = null
        set(value) {
            field = value
            if (value != null) {
                sourceWidth = value.width
                sourceHeight = value.height
            }
            invalidate()
        }

    var sourceWidth: Int = 1080
    var sourceHeight: Int = 2400
    var layout: ViewportLayout = ViewportLayout()
        set(value) {
            field = value.sanitized()
            invalidate()
        }
    var onLayoutChanged: ((ViewportLayout) -> Unit)? = null
    var onInteractionStarted: (() -> Unit)? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 28f
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
    }
    private val sourceRect = RectF()
    private val selectedRect = RectF()
    private val halfCircleBounds = RectF()
    private val shapePath = Path()
    private var selected = Area.SINGLE
    private var previewZoom = 1f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                resizeSelected(detector.scaleFactor)
                return true
            }
        }
    )

    init {
        setBackgroundColor(0x22000000)
        isClickable = true
        isFocusable = true
    }

    fun useTransparentBackground() {
        setBackgroundColor(Color.TRANSPARENT)
    }

    fun cyclePreviewZoom() {
        previewZoom = when {
            previewZoom < 1.25f -> 1.5f
            previewZoom < 1.75f -> 2f
            else -> 1f
        }
        invalidate()
    }

    fun resizeSelectedBy(scale: Float) {
        onInteractionStarted?.invoke()
        resizeSelected(scale)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        updateSourceRect()
        sourceBitmap?.let {
            canvas.drawBitmap(it, null, sourceRect, imagePaint)
        }
        when (layout.mode) {
            ViewportMode.SINGLE -> {
                selected = Area.SINGLE
                drawRegion(
                    canvas,
                    layout.singleRegion,
                    1f,
                    Color.CYAN,
                    "A",
                    if (layout.mask == ViewportMask.CIRCLE) {
                        SelectionShape.CIRCLE
                    } else {
                        SelectionShape.SQUARE
                    }
                )
            }
            ViewportMode.SPLIT_HORIZONTAL -> {
                drawRegion(
                    canvas,
                    layout.topRegion,
                    2f,
                    Color.rgb(60, 230, 130),
                    "A TOP",
                    if (layout.mask == ViewportMask.CIRCLE) {
                        SelectionShape.TOP_HALF
                    } else {
                        SelectionShape.TOP_RECT
                    }
                )
                drawRegion(
                    canvas,
                    layout.bottomRegion,
                    2f,
                    Color.rgb(255, 160, 60),
                    "B BOTTOM",
                    if (layout.mask == ViewportMask.CIRCLE) {
                        SelectionShape.BOTTOM_HALF
                    } else {
                        SelectionShape.BOTTOM_RECT
                    }
                )
            }
            ViewportMode.LEGACY -> Unit
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(event)
        updateSourceRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                selected = areaAt(event.x, event.y)
                onInteractionStarted?.invoke()
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress) {
                    moveSelected(
                        (event.x - lastTouchX) / sourceRect.width().coerceAtLeast(1f),
                        (event.y - lastTouchY) / sourceRect.height().coerceAtLeast(1f)
                    )
                }
                lastTouchX = event.x
                lastTouchY = event.y
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastTouchX = event.x
                lastTouchY = event.y
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                }
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun resetSelected() {
        layout = when (layout.mode) {
            ViewportMode.SINGLE -> layout.copy(
                singleRegion = ViewportRegion.singleDefault()
            )
            ViewportMode.SPLIT_HORIZONTAL -> if (selected == Area.BOTTOM) {
                layout.copy(bottomRegion = ViewportRegion.bottomDefault())
            } else {
                layout.copy(topRegion = ViewportRegion.topDefault())
            }
            ViewportMode.LEGACY -> layout
        }.sanitized()
        notifyChanged()
    }

    fun resetAll() {
        layout = when (layout.mode) {
            ViewportMode.SINGLE -> layout.copy(
                singleRegion = ViewportRegion.singleDefault()
            )
            ViewportMode.SPLIT_HORIZONTAL -> layout.copy(
                topRegion = ViewportRegion.topDefault(),
                bottomRegion = ViewportRegion.bottomDefault()
            )
            ViewportMode.LEGACY -> layout
        }.sanitized()
        notifyChanged()
    }

    fun swapSplitRegions() {
        if (layout.mode != ViewportMode.SPLIT_HORIZONTAL) return
        layout = layout.copy(
            topRegion = layout.bottomRegion,
            bottomRegion = layout.topRegion
        ).sanitized()
        notifyChanged()
    }

    private fun moveSelected(dxNorm: Float, dyNorm: Float) {
        layout = when (selected) {
            Area.SINGLE -> layout.copy(
                singleRegion = ViewportGeometry.moveRegion(
                    layout.singleRegion,
                    dxNorm,
                    dyNorm
                )
            )
            Area.TOP -> layout.copy(
                topRegion = ViewportGeometry.moveRegion(
                    layout.topRegion,
                    dxNorm,
                    dyNorm
                )
            )
            Area.BOTTOM -> layout.copy(
                bottomRegion = ViewportGeometry.moveRegion(
                    layout.bottomRegion,
                    dxNorm,
                    dyNorm
                )
            )
        }.sanitized()
        notifyChanged()
    }

    private fun resizeSelected(scale: Float) {
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        layout = when (selected) {
            Area.SINGLE -> layout.copy(
                singleRegion = ViewportGeometry.resizeRegionForAspect(
                    layout.singleRegion,
                    scale,
                    sourceWidth,
                    sourceHeight,
                    1f
                )
            )
            Area.TOP -> layout.copy(
                topRegion = ViewportGeometry.resizeRegionForAspect(
                    layout.topRegion,
                    scale,
                    sourceWidth,
                    sourceHeight,
                    2f
                )
            )
            Area.BOTTOM -> layout.copy(
                bottomRegion = ViewportGeometry.resizeRegionForAspect(
                    layout.bottomRegion,
                    scale,
                    sourceWidth,
                    sourceHeight,
                    2f
                )
            )
        }.sanitized()
        notifyChanged()
    }

    private fun notifyChanged() {
        invalidate()
        onLayoutChanged?.invoke(layout)
    }

    private fun drawRegion(
        canvas: Canvas,
        region: ViewportRegion,
        aspect: Float,
        color: Int,
        label: String,
        shape: SelectionShape
    ) {
        val crop = ViewportGeometry.sourceRect(
            region,
            sourceWidth,
            sourceHeight,
            aspect
        )
        selectedRect.set(
            sourceRect.left + crop.left / sourceWidth * sourceRect.width(),
            sourceRect.top + crop.top / sourceHeight * sourceRect.height(),
            sourceRect.left + crop.right / sourceWidth * sourceRect.width(),
            sourceRect.top + crop.bottom / sourceHeight * sourceRect.height()
        )
        val isSelected = when (label.firstOrNull()) {
            'A' -> selected == Area.SINGLE || selected == Area.TOP
            'B' -> selected == Area.BOTTOM
            else -> false
        }
        fillPaint.color = Color.argb(
            if (isSelected) 68 else 42,
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
        buildShapePath(shape)
        canvas.drawPath(shapePath, fillPaint)
        framePaint.color = color
        framePaint.strokeWidth = if (isSelected) 4f else 2f
        canvas.drawPath(shapePath, framePaint)
        val labelY = if (
            shape == SelectionShape.BOTTOM_HALF ||
            shape == SelectionShape.BOTTOM_RECT
        ) {
            selectedRect.bottom - 12f
        } else {
            selectedRect.top + 32f
        }
        canvas.drawText(label, selectedRect.left + 8f, labelY, labelPaint)
    }

    private fun buildShapePath(shape: SelectionShape) {
        shapePath.reset()
        when (shape) {
            SelectionShape.CIRCLE -> {
                val radius = min(selectedRect.width(), selectedRect.height()) * 0.5f
                shapePath.addCircle(
                    selectedRect.centerX(),
                    selectedRect.centerY(),
                    radius,
                    Path.Direction.CW
                )
            }
            SelectionShape.SQUARE -> {
                shapePath.addRect(selectedRect, Path.Direction.CW)
            }
            SelectionShape.TOP_HALF -> {
                val radius = min(
                    selectedRect.width() * 0.5f,
                    selectedRect.height()
                )
                halfCircleBounds.set(
                    selectedRect.centerX() - radius,
                    selectedRect.bottom - radius,
                    selectedRect.centerX() + radius,
                    selectedRect.bottom + radius
                )
                shapePath.moveTo(halfCircleBounds.left, selectedRect.bottom)
                shapePath.addArc(halfCircleBounds, 180f, 180f)
                shapePath.close()
            }
            SelectionShape.BOTTOM_HALF -> {
                val radius = min(
                    selectedRect.width() * 0.5f,
                    selectedRect.height()
                )
                halfCircleBounds.set(
                    selectedRect.centerX() - radius,
                    selectedRect.top - radius,
                    selectedRect.centerX() + radius,
                    selectedRect.top + radius
                )
                shapePath.moveTo(halfCircleBounds.right, selectedRect.top)
                shapePath.addArc(halfCircleBounds, 0f, 180f)
                shapePath.close()
            }
            SelectionShape.TOP_RECT -> {
                shapePath.addRect(selectedRect, Path.Direction.CW)
            }
            SelectionShape.BOTTOM_RECT -> {
                shapePath.addRect(selectedRect, Path.Direction.CW)
            }
        }
    }

    private fun areaAt(x: Float, y: Float): Area {
        return when (layout.mode) {
            ViewportMode.SINGLE -> Area.SINGLE
            ViewportMode.SPLIT_HORIZONTAL -> {
                val top = rectFor(layout.topRegion, 2f)
                if (top.contains(x, y)) Area.TOP else Area.BOTTOM
            }
            ViewportMode.LEGACY -> Area.SINGLE
        }
    }

    private fun rectFor(region: ViewportRegion, aspect: Float): RectF {
        val crop = ViewportGeometry.sourceRect(region, sourceWidth, sourceHeight, aspect)
        return RectF(
            sourceRect.left + crop.left / sourceWidth * sourceRect.width(),
            sourceRect.top + crop.top / sourceHeight * sourceRect.height(),
            sourceRect.left + crop.right / sourceWidth * sourceRect.width(),
            sourceRect.top + crop.bottom / sourceHeight * sourceRect.height()
        )
    }

    private fun updateSourceRect() {
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        val scale = min(
            width.toFloat() / sourceWidth,
            height.toFloat() / sourceHeight
        )
        val drawWidth = sourceWidth * scale
        val drawHeight = sourceHeight * scale
        val focus = when (selected) {
            Area.SINGLE -> layout.singleRegion
            Area.TOP -> layout.topRegion
            Area.BOTTOM -> layout.bottomRegion
        }
        val centerX = if (previewZoom <= 1f) {
            width * 0.5f
        } else {
            width * 0.5f -
                (focus.normalizedCenterX - 0.5f) * previewZoom * drawWidth
        }
        val centerY = if (previewZoom <= 1f) {
            height * 0.5f
        } else {
            height * 0.5f -
                (focus.normalizedCenterY - 0.5f) * previewZoom * drawHeight
        }
        sourceRect.set(
            centerX - drawWidth * previewZoom * 0.5f,
            centerY - drawHeight * previewZoom * 0.5f,
            centerX + drawWidth * previewZoom * 0.5f,
            centerY + drawHeight * previewZoom * 0.5f
        )
    }
}
