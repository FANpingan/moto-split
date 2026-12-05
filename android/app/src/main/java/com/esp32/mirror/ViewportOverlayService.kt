package com.esp32.mirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.esp32.mirror.profile.AppProfile
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.ui.UiTheme
import com.esp32.mirror.viewport.SourceRect
import com.esp32.mirror.viewport.ViewportGeometry
import com.esp32.mirror.viewport.ViewportLayout
import com.esp32.mirror.viewport.ViewportMask
import com.esp32.mirror.viewport.ViewportMode
import com.esp32.mirror.viewport.ViewportRegion
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating editor with pass-through outside the selection windows.
 *
 * Android overlays cannot make a single full-screen window partially
 * touch-through. This service therefore adds one small touchable window per
 * active region and a separate compact toolbar. All remaining screen area
 * belongs to the app underneath.
 */
class ViewportOverlayService : Service() {
    companion object {
        const val ACTION_START = "com.esp32.mirror.OVERLAY_START"
        const val ACTION_STOP = "com.esp32.mirror.OVERLAY_STOP"
        private const val CHANNEL = "viewport_editor"
        private const val NOTIFICATION_ID = 2
    }

    private enum class Area { SINGLE, TOP, BOTTOM }

    private lateinit var windowManager: WindowManager
    private lateinit var repository: AppProfileRepository
    private val mainHandler = Handler(Looper.getMainLooper())
    private val selectionViews = mutableMapOf<Area, SelectionOverlayView>()
    private val selectionParams = mutableMapOf<Area, WindowManager.LayoutParams>()
    private var toolbar: View? = null
    private var toolbarParams: WindowManager.LayoutParams? = null
    private var maskButton: Button? = null
    private var layout = ViewportLayout()
    private var currentProfile: AppProfile? = null
    private var activeArea = Area.SINGLE
    private var targetPackage = AppProfile.GLOBAL_PACKAGE
    private var orientation = Configuration.ORIENTATION_PORTRAIT
    private var screenWidth = 1
    private var screenHeight = 1
    private var editing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        repository = AppProfileRepository(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finishEditor()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "请先允许 moto助手 显示在其他应用上层",
                Toast.LENGTH_LONG
            ).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!MirrorService.running) {
            Toast.makeText(this, "请先开始传屏", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (MirrorService.latestPreview() == null) {
            Toast.makeText(this, "等待手机首帧后再编辑", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        startOverlayForeground()
        if (!editing) showEditor()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (editing) {
            MirrorService.setSmartEditorActive(false)
        }
        selectionViews.values.forEach { view ->
            runCatching { windowManager.removeView(view) }
        }
        selectionViews.clear()
        selectionParams.clear()
        toolbar?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        toolbar = null
        toolbarParams = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (editing) {
            updateScreenMetrics()
            rebuildSelectionWindows()
            updateToolbarPosition()
        }
    }

    private fun showEditor() {
        updateScreenMetrics()
        targetPackage = repository.lastForegroundPackage()
            .ifBlank { AppProfile.GLOBAL_PACKAGE }
        orientation = repository.lastForegroundOrientation()
            .takeIf { it != Configuration.ORIENTATION_UNDEFINED }
            ?: resources.configuration.orientation
        val profiles = repository.listProfiles()
        val activeProfileId = repository.activeProfileId()
        currentProfile = profiles.firstOrNull {
            it.profileId == activeProfileId &&
                it.packageName == targetPackage &&
                (it.orientation == orientation || it.orientation == 0)
        } ?: profiles.filter {
            it.packageName == targetPackage && it.orientation == orientation
        }.maxByOrNull { it.lastUpdated } ?: profiles.filter {
            it.packageName == targetPackage && it.orientation == 0
        }.maxByOrNull { it.lastUpdated } ?: profiles.firstOrNull {
            it.packageName == AppProfile.GLOBAL_PACKAGE
        }?.takeIf { targetPackage == AppProfile.GLOBAL_PACKAGE }
        layout = (currentProfile?.layout ?: repository.globalDefault().layout)
            .sanitized()
        editing = true
        MirrorService.setSmartEditorActive(true)
        rebuildSelectionWindows()
        showToolbar()
        launchTargetApp()
    }

    private fun rebuildSelectionWindows() {
        val desired = when (layout.mode) {
            ViewportMode.SINGLE -> setOf(Area.SINGLE)
            ViewportMode.SPLIT_HORIZONTAL -> setOf(Area.TOP, Area.BOTTOM)
            ViewportMode.LEGACY -> emptySet()
        }
        (selectionViews.keys - desired).toList().forEach { area ->
            selectionViews.remove(area)?.let { view ->
                selectionParams.remove(area)
                runCatching { windowManager.removeView(view) }
            }
        }
        desired.forEach { area ->
            var view = selectionViews[area]
            if (view == null) {
                view = createSelectionView(area)
                val params = baseWindowParams()
                selectionViews[area] = view
                selectionParams[area] = params
                windowManager.addView(view, params)
            }
            updateSelectionWindow(area)
        }
        activeArea = when (layout.mode) {
            ViewportMode.SPLIT_HORIZONTAL -> Area.TOP
            else -> Area.SINGLE
        }
    }

    private fun createSelectionView(area: Area): SelectionOverlayView {
        return SelectionOverlayView(area, selectionShape(area)).apply {
            region = regionFor(area)
            onInteractionStarted = {
                activeArea = area
            }
            onRegionChanged = { changed ->
                activeArea = area
                layout = setRegion(layout, area, changed)
                updateSelectionWindows()
            }
        }
    }

    private fun selectionShape(area: Area): SelectionShape {
        val circular = layout.mask == ViewportMask.CIRCLE
        return when (area) {
            Area.SINGLE -> if (circular) SelectionShape.CIRCLE else SelectionShape.SQUARE
            Area.TOP -> if (circular) SelectionShape.TOP_HALF else SelectionShape.TOP_RECT
            Area.BOTTOM -> if (circular) SelectionShape.BOTTOM_HALF else SelectionShape.BOTTOM_RECT
        }
    }

    private fun updateSelectionShapes() {
        selectionViews.forEach { (area, view) ->
            view.setSelectionShape(selectionShape(area))
        }
    }

    private fun updateSelectionWindows() {
        selectionViews.keys.toList().forEach(::updateSelectionWindow)
    }

    private fun updateSelectionWindow(area: Area) {
        val view = selectionViews[area] ?: return
        val params = selectionParams[area] ?: return
        view.region = regionFor(area)
        view.invalidate()
        val aspect = if (area == Area.SINGLE) 1f else 2f
        val crop = ViewportGeometry.sourceRect(
            view.region,
            screenWidth,
            screenHeight,
            aspect
        )
        val width = crop.width.roundToInt().coerceAtLeast(1)
        val height = crop.height.roundToInt().coerceAtLeast(1)
        params.width = width
        params.height = height
        params.x = crop.left.roundToInt()
            .coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        params.y = crop.top.roundToInt()
            .coerceIn(0, (screenHeight - height).coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun showToolbar() {
        if (toolbar != null) return
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = UiTheme.card(this@ViewportOverlayService).apply {
                alpha = 245
            }
        }
        val dragHandle = TextView(this).apply {
            text = "选择工具  ⠿  按住此处移动"
            setTextColor(UiTheme.CYAN)
            textSize = 13f
            maxLines = 1
            setPadding(dp(4), dp(5), dp(4), dp(8))
            isClickable = true
        }
        root.addView(dragHandle)
        makeToolbarDraggable(dragHandle)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        row.addButton("单区域") {
            layout = layout.copy(mode = ViewportMode.SINGLE)
            rebuildSelectionWindows()
            raiseToolbar()
        }
        row.addButton("上下双区域") {
            layout = layout.copy(mode = ViewportMode.SPLIT_HORIZONTAL)
            rebuildSelectionWindows()
            raiseToolbar()
        }
        maskButton = row.addButton(
            if (layout.mask == ViewportMask.CIRCLE) "遮罩：圆屏" else "遮罩：方屏"
        ) {
            layout = layout.copy(
                mask = if (layout.mask == ViewportMask.CIRCLE) {
                    ViewportMask.SQUARE
                } else {
                    ViewportMask.CIRCLE
                }
            )
            maskButton?.text =
                if (layout.mask == ViewportMask.CIRCLE) "遮罩：圆屏" else "遮罩：方屏"
            updateSelectionShapes()
            raiseToolbar()
        }
        row.addButton("缩小") { resizeActive(0.85f) }
        row.addButton("放大") { resizeActive(1.18f) }
        row.addButton("铺满") { maximizeActive() }
        row.addButton("复位") { resetActive() }
        row.addButton("交换") {
            if (layout.mode == ViewportMode.SPLIT_HORIZONTAL) {
                layout = layout.copy(
                    topRegion = layout.bottomRegion,
                    bottomRegion = layout.topRegion
                ).sanitized()
                rebuildSelectionWindows()
                raiseToolbar()
            }
        }
        row.addButton("回到App") { launchTargetApp(force = true) }
        row.addButton("取消") { finishEditor() }
        row.addButton("保存") { saveAndExit() }
        root.addView(
            HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val params = baseWindowParams().apply {
            width = toolbarWidth()
            height = WindowManager.LayoutParams.WRAP_CONTENT
            x = ((screenWidth - width) / 2).coerceAtLeast(0)
            y = dp(42)
        }
        windowManager.addView(root, params)
        toolbar = root
        toolbarParams = params
    }

    private fun updateToolbarPosition() {
        val view = toolbar ?: return
        val params = toolbarParams ?: return
        val width = toolbarWidth()
        params.width = width
        params.x = params.x.coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        params.y = params.y.coerceIn(
            0,
            (screenHeight - view.height.coerceAtLeast(dp(120))).coerceAtLeast(0)
        )
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun toolbarWidth(): Int =
        min(screenWidth - dp(12), dp(260)).coerceAtLeast(dp(220))

    private fun makeToolbarDraggable(handle: View) {
        var downRawX = 0f
        var downRawY = 0f
        var downWindowX = 0
        var downWindowY = 0
        handle.setOnTouchListener { _, event ->
            val view = toolbar ?: return@setOnTouchListener false
            val params = toolbarParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downWindowX = params.x
                    downWindowY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val width = params.width.coerceAtLeast(1)
                    val height = view.height.coerceAtLeast(dp(120))
                    params.x = (downWindowX + event.rawX - downRawX)
                        .roundToInt()
                        .coerceIn(0, (screenWidth - width).coerceAtLeast(0))
                    params.y = (downWindowY + event.rawY - downRawY)
                        .roundToInt()
                        .coerceIn(0, (screenHeight - height).coerceAtLeast(0))
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun raiseToolbar() {
        val view = toolbar ?: return
        val params = toolbarParams ?: return
        runCatching {
            windowManager.removeView(view)
            windowManager.addView(view, params)
        }
    }

    private fun resizeActive(scale: Float) {
        val current = regionFor(activeArea)
        val aspect = if (activeArea == Area.SINGLE) 1f else 2f
        val resized = ViewportGeometry.resizeRegionForAspect(
            current,
            scale,
            screenWidth,
            screenHeight,
            aspect
        )
        layout = setRegion(layout, activeArea, resized)
        updateSelectionWindows()
    }

    private fun resetActive() {
        val reset = when (activeArea) {
            Area.SINGLE -> ViewportRegion.singleDefault()
            Area.TOP -> ViewportRegion.topDefault()
            Area.BOTTOM -> ViewportRegion.bottomDefault()
        }
        layout = setRegion(layout, activeArea, reset)
        updateSelectionWindows()
    }

    private fun maximizeActive() {
        val current = regionFor(activeArea)
        val aspect = if (activeArea == Area.SINGLE) 1f else 2f
        val maxRegion = ViewportGeometry.resizeRegionForAspect(
            current,
            10_000f,
            screenWidth,
            screenHeight,
            aspect
        )
        layout = setRegion(layout, activeArea, maxRegion)
        updateSelectionWindows()
    }

    private fun saveAndExit() {
        val now = System.currentTimeMillis()
        val profile = (currentProfile ?: AppProfile(
            profileName = "${targetPackage.ifBlank { AppProfile.GLOBAL_PACKAGE }} · 悬浮",
            packageName = targetPackage.ifBlank { AppProfile.GLOBAL_PACKAGE },
            orientation = orientation,
            layout = layout
        )).copy(
            packageName = targetPackage.ifBlank { AppProfile.GLOBAL_PACKAGE },
            orientation = orientation,
            layout = layout,
            lastUpdated = now,
            autoApply = true
        )
        repository.save(profile)
        repository.setSmartEnabled(true)
        MirrorService.applySmartLayout(layout, profile.profileName)
        finishEditor()
        Toast.makeText(this, "选区已保存并应用", Toast.LENGTH_SHORT).show()
    }

    private fun finishEditor() {
        if (!editing && toolbar == null && selectionViews.isEmpty()) {
            stopSelf()
            return
        }
        editing = false
        MirrorService.setSmartEditorActive(false)
        selectionViews.values.forEach { view ->
            runCatching { windowManager.removeView(view) }
        }
        selectionViews.clear()
        selectionParams.clear()
        toolbar?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        toolbar = null
        toolbarParams = null
        stopSelf()
    }

    private fun startOverlayForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    "智能选区编辑",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ViewportOverlayService::class.java)
                .setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder =
            if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder
            .setContentTitle("moto助手智能选区")
            .setContentText("选区外仍可操作当前手机 App")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "退出编辑", stopIntent).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun launchTargetApp(force: Boolean = false) {
        if (targetPackage.isBlank() || targetPackage == AppProfile.GLOBAL_PACKAGE ||
            targetPackage == packageName
        ) {
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(targetPackage) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (force) {
            startActivity(launch)
        } else {
            mainHandler.postDelayed({
                if (editing) {
                    runCatching { startActivity(launch) }
                }
            }, 250L)
        }
    }

    private fun regionFor(area: Area): ViewportRegion = when (area) {
        Area.SINGLE -> layout.singleRegion
        Area.TOP -> layout.topRegion
        Area.BOTTOM -> layout.bottomRegion
    }

    private fun setRegion(
        source: ViewportLayout,
        area: Area,
        region: ViewportRegion
    ): ViewportLayout = when (area) {
        Area.SINGLE -> source.copy(singleRegion = region).sanitized()
        Area.TOP -> source.copy(topRegion = region).sanitized()
        Area.BOTTOM -> source.copy(bottomRegion = region).sanitized()
    }

    private fun updateScreenMetrics() {
        screenWidth = resources.displayMetrics.widthPixels
        screenHeight = resources.displayMetrics.heightPixels
    }

    private fun baseWindowParams() = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    private fun LinearLayout.addButton(label: String, action: () -> Unit): Button {
        val button = Button(this@ViewportOverlayService).apply {
            text = label
            minWidth = dp(82)
            if (label == "保存") {
                UiTheme.primaryButton(this@ViewportOverlayService, this)
            } else {
                UiTheme.secondaryButton(this@ViewportOverlayService, this)
            }
            setOnClickListener { action() }
        }
        addView(button)
        return button
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private enum class SelectionShape {
        CIRCLE,
        SQUARE,
        TOP_HALF,
        BOTTOM_HALF,
        TOP_RECT,
        BOTTOM_RECT
    }

    private enum class GestureMode {
        NONE,
        DRAG,
        SCALE
    }

    private inner class SelectionOverlayView(
        val area: Area,
        initialShape: SelectionShape
    ) : View(this@ViewportOverlayService) {
        private var shape = initialShape
        var region: ViewportRegion = ViewportRegion.singleDefault()
        var onRegionChanged: ((ViewportRegion) -> Unit)? = null
        var onInteractionStarted: (() -> Unit)? = null
        private var gestureMode = GestureMode.NONE
        private var downRawX = 0f
        private var downRawY = 0f
        private var downRegion = region
        private var scaleStartRegion = region
        private var scaleStartSpan = 1f
        private var previewRegion: ViewportRegion? = null
        private var previewScalePercent: Int? = null
        private val path = Path()
        private val pathBounds = RectF()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(11).toFloat()
        }

        init {
            setBackgroundColor(Color.TRANSPARENT)
        }

        fun setSelectionShape(nextShape: SelectionShape) {
            if (shape == nextShape) return
            shape = nextShape
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val color = when (shape) {
                SelectionShape.CIRCLE -> Color.CYAN
                SelectionShape.SQUARE -> Color.CYAN
                SelectionShape.TOP_HALF -> Color.rgb(60, 230, 130)
                SelectionShape.BOTTOM_HALF -> Color.rgb(255, 160, 60)
                SelectionShape.TOP_RECT -> Color.rgb(60, 230, 130)
                SelectionShape.BOTTOM_RECT -> Color.rgb(255, 160, 60)
            }
            fill.color = Color.argb(68, Color.red(color), Color.green(color), Color.blue(color))
            stroke.color = color
            val aspect = if (area == Area.SINGLE) 1f else 2f
            pathBounds.set(0f, 0f, width.toFloat(), height.toFloat())
            previewRegion?.takeIf { (previewScalePercent ?: 100) <= 100 }?.let { preview ->
                val base = ViewportGeometry.sourceRect(
                    scaleStartRegion,
                    screenWidth,
                    screenHeight,
                    aspect
                )
                val current = ViewportGeometry.sourceRect(
                    preview,
                    screenWidth,
                    screenHeight,
                    aspect
                )
                pathBounds.set(
                    current.left - base.left,
                    current.top - base.top,
                    current.right - base.left,
                    current.bottom - base.top
                )
            }
            buildPath(pathBounds)
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
            val label = when (shape) {
                SelectionShape.CIRCLE -> "圆形"
                SelectionShape.SQUARE -> "方形"
                SelectionShape.TOP_HALF -> "A TOP"
                SelectionShape.BOTTOM_HALF -> "B BOTTOM"
                SelectionShape.TOP_RECT -> "A TOP"
                SelectionShape.BOTTOM_RECT -> "B BOTTOM"
            }
            val labelY = if (
                shape == SelectionShape.BOTTOM_HALF ||
                shape == SelectionShape.BOTTOM_RECT
            ) {
                height.toFloat() - dp(8)
            } else {
                dp(28).toFloat()
            }
            canvas.drawText(label, dp(8).toFloat(), labelY, labelPaint)
            previewScalePercent?.let { percent ->
                val text = "缩放 ${percent}%"
                val x = width * 0.5f - labelPaint.measureText(text) * 0.5f
                canvas.drawText(text, x, height - dp(8).toFloat(), labelPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureMode = GestureMode.DRAG
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downRegion = region
                    previewRegion = null
                    previewScalePercent = null
                    onInteractionStarted?.invoke()
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        gestureMode = GestureMode.SCALE
                        scaleStartRegion = region
                        scaleStartSpan = pointerSpan(event).coerceAtLeast(1f)
                        previewRegion = region
                        previewScalePercent = 100
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (gestureMode == GestureMode.SCALE) {
                        updateScale(event)
                    } else if (gestureMode == GestureMode.DRAG) {
                        region = ViewportGeometry.moveRegion(
                            downRegion,
                            (event.rawX - downRawX) / screenWidth,
                            (event.rawY - downRawY) / screenHeight
                        )
                        onRegionChanged?.invoke(region)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (gestureMode == GestureMode.SCALE) {
                        updateScale(event)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (gestureMode == GestureMode.SCALE) {
                        previewRegion = null
                        previewScalePercent = null
                        onRegionChanged?.invoke(region)
                    }
                    gestureMode = GestureMode.NONE
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == GestureMode.SCALE) {
                        region = scaleStartRegion
                        previewRegion = null
                        previewScalePercent = null
                        onRegionChanged?.invoke(region)
                    }
                    gestureMode = GestureMode.NONE
                    return true
                }
            }
            return true
        }

        private fun updateScale(event: MotionEvent) {
            if (event.pointerCount < 2 || scaleStartSpan <= 0f) return
            val scale = pointerSpan(event) / scaleStartSpan
            val aspect = if (area == Area.SINGLE) 1f else 2f
            region = ViewportGeometry.resizeRegionForAspect(
                scaleStartRegion,
                scale,
                screenWidth,
                screenHeight,
                aspect
            )
            previewRegion = region
            previewScalePercent = (scale * 100f).roundToInt().coerceIn(1, 999)
            invalidate()
        }

        private fun pointerSpan(event: MotionEvent): Float {
            if (event.pointerCount < 2) return 0f
            val dx = event.getX(0) - event.getX(1)
            val dy = event.getY(0) - event.getY(1)
            return kotlin.math.hypot(dx, dy)
        }

        private fun buildPath(bounds: RectF) {
            path.reset()
            val width = bounds.width()
            val height = bounds.height()
            when (shape) {
                SelectionShape.CIRCLE -> {
                    val radius = min(width, height) * 0.5f
                    path.addCircle(
                        bounds.centerX(),
                        bounds.centerY(),
                        radius,
                        Path.Direction.CW
                    )
                }
                SelectionShape.SQUARE,
                SelectionShape.TOP_RECT,
                SelectionShape.BOTTOM_RECT -> {
                    path.addRect(bounds, Path.Direction.CW)
                }
                SelectionShape.TOP_HALF -> {
                    val radius = min(width * 0.5f, height)
                    val arcBounds = RectF(
                        bounds.centerX() - radius,
                        bounds.bottom - radius,
                        bounds.centerX() + radius,
                        bounds.bottom + radius
                    )
                    path.moveTo(arcBounds.left, bounds.bottom)
                    path.addArc(arcBounds, 180f, 180f)
                    path.close()
                }
                SelectionShape.BOTTOM_HALF -> {
                    val radius = min(width * 0.5f, height)
                    val arcBounds = RectF(
                        bounds.centerX() - radius,
                        bounds.top - radius,
                        bounds.centerX() + radius,
                        bounds.top + radius
                    )
                    path.moveTo(arcBounds.right, bounds.top)
                    path.addArc(arcBounds, 0f, 180f)
                    path.close()
                }
            }
        }
    }
}
