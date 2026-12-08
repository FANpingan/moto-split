package com.esp32.mirror

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewGroup
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.min
import kotlin.math.roundToInt

enum class CompanionPage {
    NAVIGATION,
    NOTIFICATIONS,
    MEDIA
}

data class PhoneNotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postedAt: Long
)

data class PhoneMediaState(
    val active: Boolean = false,
    val packageName: String = "",
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false
)

class NavigationDashboardPresentation(
    context: Context,
    display: Display
) : Presentation(context, display) {
    private val dashboardView = CompanionDashboardView(context)

    init {
        setContentView(
            dashboardView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    val currentPage: CompanionPage
        get() = dashboardView.currentPage

    fun updateNavigation(update: NavigationState) {
        dashboardView.updateNavigation(update)
    }

    fun updateNotifications(items: List<PhoneNotificationItem>) {
        dashboardView.updateNotifications(items)
    }

    fun updateMedia(media: PhoneMediaState) {
        dashboardView.updateMedia(media)
    }

    fun nextPage() {
        dashboardView.nextPage()
    }

    fun previousPage() {
        dashboardView.previousPage()
    }
}

private class CompanionDashboardView(context: Context) : View(context) {
    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.rgb(29, 102, 145)
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.rgb(91, 239, 240)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(151, 174, 203)
        textAlign = Paint.Align.CENTER
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.rgb(35, 75, 103)
    }
    private val distanceNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val distanceUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 180, 62)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 13f
    }
    private val summaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(178, 181, 191)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 10.5f
    }
    private val speedNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textSize = 18.5f
    }
    private val speedUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(174, 177, 187)
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 9.3f
    }
    private val focusTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(198, 236, 216)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 15.5f
    }
    private val focusActionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 246, 249)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = 13f
    }
    private val laneArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val laneCardRect = android.graphics.RectF()
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val arrow = Path()
    private val arrowHead = Path()
    private val lanePath = Path()
    private val laneHeadPath = Path()
    private val mediaIcon = Path()
    private val laneFocusController = RoundNavLaneFocusController()
    private val laneFocusExpiry = object : Runnable {
        override fun run() {
            if (laneFocusController.expireIfNeeded(
                    SystemClock.elapsedRealtime()
                )
            ) {
                Log.i("RoundNavLane", "focus end: timeout")
                invalidate()
            }
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (laneFocusController.expireIfNeeded(
                    SystemClock.elapsedRealtime()
                )
            ) {
                Log.i("RoundNavLane", "focus end: ticker")
            }
            invalidate()
            postDelayed(this, 1_000L)
        }
    }

    var currentPage = CompanionPage.NAVIGATION
        private set
    private var navigation = NavigationState()
    private var notifications: List<PhoneNotificationItem> = emptyList()
    private var media = PhoneMediaState()

    init {
        setBackgroundColor(Color.BLACK)
    }

    fun updateNavigation(next: NavigationState) {
        navigation = next
        syncLaneFocus()
        invalidate()
    }

    fun updateNotifications(items: List<PhoneNotificationItem>) {
        notifications = items
        invalidate()
    }

    fun updateMedia(next: PhoneMediaState) {
        media = next
        invalidate()
    }

    fun nextPage() {
        currentPage = CompanionPage.entries[
            (currentPage.ordinal + 1) % CompanionPage.entries.size
        ]
        syncLaneFocus()
        invalidate()
    }

    fun previousPage() {
        currentPage = CompanionPage.entries[
            (currentPage.ordinal - 1 + CompanionPage.entries.size) %
                CompanionPage.entries.size
        ]
        syncLaneFocus()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        syncLaneFocus()
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        removeCallbacks(laneFocusExpiry)
        super.onDetachedFromWindow()
    }

    private fun syncLaneFocus() {
        removeCallbacks(laneFocusExpiry)
        if (currentPage != CompanionPage.NAVIGATION) {
            laneFocusController.clear()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (laneFocusController.update(navigation, now) &&
            laneFocusController.active
        ) {
            val recommendedCount =
                laneFocusController.lanes.count { it.recommended }
            Log.i(
                "RoundNavLane",
                "focus start lanes=${laneFocusController.lanes.size} " +
                    "recommended=$recommendedCount"
            )
        }
        val remaining = laneFocusController.remainingMs(now)
        if (remaining > 0L) {
            postDelayed(laneFocusExpiry, remaining)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
        if (currentPage != CompanionPage.NAVIGATION) {
            ringPaint.alpha = 150
            canvas.drawCircle(120f, 120f, 112f, ringPaint)
            ringPaint.alpha = 80
            canvas.drawCircle(120f, 120f, 104f, ringPaint)
        }

        textPaint.color =
            if (currentPage == CompanionPage.NAVIGATION) Color.WHITE
            else Color.rgb(91, 239, 240)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize =
            if (currentPage == CompanionPage.NAVIGATION) 10.5f else 13f
        canvas.drawText(LocalTime.now().format(timeFormatter), 120f, 26f, textPaint)

        when (currentPage) {
            CompanionPage.NAVIGATION -> drawNavigationPage(canvas)
            CompanionPage.NOTIFICATIONS -> drawNotificationsPage(canvas)
            CompanionPage.MEDIA -> drawMediaPage(canvas)
        }
        if (currentPage != CompanionPage.NAVIGATION) {
            drawPageDots(canvas)
        }
    }

    private fun drawNavigationPage(canvas: Canvas) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!navigation.active || navigation.isStale(nowElapsed)) {
            val message = when {
                navigation.updatedAtElapsedMs == 0L -> "等待导航数据"
                navigation.isStale(nowElapsed) -> "导航数据已过期"
                else -> "导航已结束"
            }
            drawCenteredMessage(canvas, message, "先在高德地图开始导航")
            return
        }
        if (navigation.phase == NavigationPhase.REROUTING) {
            drawCenteredMessage(canvas, "路线重新规划中", "请按高德地图提示行驶")
            return
        }
        if (navigation.phase == NavigationPhase.CRUISE) {
            drawCruisePage(canvas)
            return
        }
        laneFocusController.expireIfNeeded(nowElapsed)
        if (laneFocusController.active && laneFocusController.lanes.isNotEmpty()) {
            drawLaneFocusPage(canvas)
            return
        }
        if (navigation.maneuver == NavigationUpdate.DIRECTION_UNKNOWN &&
            navigation.maneuverDistanceMeters == null &&
            navigation.nextRoad.isBlank() &&
            navigation.currentRoad.isBlank()
        ) {
            drawCenteredMessage(
                canvas,
                "导航进行中",
                if (navigation.source == NavigationSource.NOTIFICATION) {
                    "通知未提供路线详情"
                } else {
                    "等待道路和转向数据"
                }
            )
            return
        }

        drawDirection(canvas, navigation.maneuver)

        drawDistance(canvas)

        val road = navigation.nextRoad.ifBlank {
            navigation.currentRoad.ifBlank { "未知道路" }
        }
        val shortRoad = RoundNavFormat.roadName(road)
        roadPaint.textSize = if (shortRoad.codePointCount(0, shortRoad.length) > 7) {
            11.5f
        } else {
            13f
        }
        canvas.drawText(shortRoad, 120f, 166f, roadPaint)

        drawNavigationStatus(canvas, nowElapsed)
        drawCurrentSpeed(canvas)
    }

    private fun drawLaneFocusPage(canvas: Canvas) {
        val lanes = laneFocusController.lanes
        val hasRecommended = lanes.any { it.recommended }
        canvas.drawText(
            if (hasRecommended) "请走绿色车道" else "前方车道指引",
            120f,
            43f,
            focusTitlePaint
        )

        val count = lanes.size
        val gap = if (count >= 7) 3f else 5f
        val preferredWidth = when (count) {
            1 -> 58f
            2 -> 54f
            3 -> 48f
            4 -> 41f
            else -> 36f
        }
        val cardWidth = min(
            preferredWidth,
            (196f - gap * (count - 1)) / count
        )
        val totalWidth = cardWidth * count + gap * (count - 1)
        val left = 120f - totalWidth / 2f
        val cardTop = 65f
        val cardHeight = 69f
        val centerY = 101f
        val scale = when {
            count >= 7 -> 0.8f
            count == 6 -> 0.92f
            count == 5 -> 1.05f
            count == 4 -> 1.18f
            count == 3 -> 1.3f
            count == 2 -> 1.4f
            else -> 1.5f
        }
        lanes.forEachIndexed { index, lane ->
            val cardLeft = left + index * (cardWidth + gap)
            laneCardRect.set(
                cardLeft,
                cardTop,
                cardLeft + cardWidth,
                cardTop + cardHeight
            )
            fillPaint.color = if (lane.recommended) {
                Color.rgb(11, 73, 45)
            } else {
                Color.rgb(27, 31, 41)
            }
            canvas.drawRoundRect(laneCardRect, 7f, 7f, fillPaint)
            ringPaint.alpha = 255
            ringPaint.color = if (lane.recommended) {
                Color.rgb(58, 222, 129)
            } else {
                Color.rgb(73, 80, 97)
            }
            ringPaint.strokeWidth = if (lane.recommended) 2f else 1f
            canvas.drawRoundRect(laneCardRect, 7f, 7f, ringPaint)
            drawMiniLaneArrow(
                canvas,
                cardLeft + cardWidth / 2f,
                centerY,
                lane,
                scale
            )
            if (lane.recommended) {
                fillPaint.color = Color.rgb(64, 237, 141)
                laneCardRect.set(
                    cardLeft + 3f,
                    127f,
                    cardLeft + cardWidth - 3f,
                    131f
                )
                canvas.drawRoundRect(laneCardRect, 2f, 2f, fillPaint)
            }
        }
        ringPaint.strokeWidth = 1.5f
        ringPaint.color = Color.rgb(29, 102, 145)

        canvas.drawText(
            laneActionLabel(navigation.maneuver),
            120f,
            158f,
            focusActionPaint
        )
        drawFocusDistance(canvas)

        val road = RoundNavFormat.roadName(
            navigation.nextRoad.ifBlank { navigation.currentRoad }
        )
        roadPaint.textSize =
            if (road.codePointCount(0, road.length) > 7) 10.2f else 11.5f
        canvas.drawText(road, 120f, 221f, roadPaint)
    }

    private fun drawFocusDistance(canvas: Canvas) {
        val meters = navigation.maneuverDistanceMeters
        val badge = RoundNavFormat.distance(meters)
        val color = when (RoundNavFormat.distanceTone(meters)) {
            RoundNavDistanceTone.FAR -> Color.rgb(54, 200, 113)
            RoundNavDistanceTone.MEDIUM -> Color.rgb(255, 180, 62)
            RoundNavDistanceTone.NEAR -> Color.rgb(243, 91, 109)
        }
        distanceNumberPaint.color = color
        distanceUnitPaint.color = color
        distanceNumberPaint.textSize = if (badge.isKilometers) 33f else 39f
        distanceUnitPaint.textSize = if (badge.isKilometers) 20f else 29f
        val gap = 2f
        val numberWidth = distanceNumberPaint.measureText(badge.value)
        val unitWidth = distanceUnitPaint.measureText(badge.unit)
        val left = (240f - numberWidth - gap - unitWidth) / 2f
        canvas.drawText(badge.value, left, 200f, distanceNumberPaint)
        canvas.drawText(
            badge.unit,
            left + numberWidth + gap,
            200f,
            distanceUnitPaint
        )
    }

    private fun laneActionLabel(direction: Int): String = when (direction) {
        NavigationUpdate.DIRECTION_STRAIGHT -> "继续直行"
        NavigationUpdate.DIRECTION_LEFT -> "前方左转"
        NavigationUpdate.DIRECTION_RIGHT -> "前方右转"
        NavigationUpdate.DIRECTION_SLIGHT_LEFT -> "前方靠左"
        NavigationUpdate.DIRECTION_SLIGHT_RIGHT -> "前方靠右"
        NavigationUpdate.DIRECTION_UTURN -> "前方掉头"
        NavigationUpdate.DIRECTION_MERGE -> "前方汇入"
        NavigationUpdate.DIRECTION_EXIT -> "前方驶出"
        NavigationUpdate.DIRECTION_ARRIVE -> "即将到达"
        else -> "前方行驶"
    }

    private fun drawMiniLaneArrow(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        lane: RoundNavLaneCard,
        scale: Float
    ) {
        if (lane.directions.isEmpty()) {
            drawMiniLaneDirection(
                canvas,
                centerX,
                centerY,
                NavigationUpdate.DIRECTION_UNKNOWN,
                Color.rgb(238, 242, 247),
                scale
            )
            return
        }
        val componentScale = when (lane.directions.size) {
            1 -> scale
            2 -> scale * 0.82f
            else -> scale * 0.66f
        }
        val spacing = when (lane.directions.size) {
            1 -> 0f
            2 -> 10f * componentScale
            else -> 8f * componentScale
        }
        val startOffset =
            -spacing * (lane.directions.size - 1) / 2f
        lane.directions.forEachIndexed { index, direction ->
            val available =
                lane.directionAvailability.getOrNull(index) == true
            val color = when {
                available && lane.recommended -> Color.rgb(64, 237, 141)
                available -> Color.rgb(45, 194, 112)
                else -> Color.rgb(238, 242, 247)
            }
            drawMiniLaneDirection(
                canvas,
                centerX + startOffset + index * spacing,
                centerY,
                direction,
                color,
                componentScale
            )
        }
    }

    private fun drawMiniLaneDirection(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        direction: Int,
        color: Int,
        scale: Float
    ) {
        lanePath.reset()
        laneHeadPath.reset()
        when (direction) {
            NavigationUpdate.DIRECTION_STRAIGHT,
            NavigationUpdate.DIRECTION_MERGE -> {
                lanePath.moveTo(0f, 9f)
                lanePath.lineTo(0f, -8f)
                laneHeadPath.moveTo(0f, -12f)
                laneHeadPath.lineTo(-3f, -7f)
                laneHeadPath.lineTo(3f, -7f)
                laneHeadPath.close()
            }
            NavigationUpdate.DIRECTION_LEFT,
            NavigationUpdate.DIRECTION_SLIGHT_LEFT -> {
                lanePath.moveTo(0f, 3f)
                lanePath.lineTo(0f, 0f)
                lanePath.quadTo(0f, -5f, -4f, -5f)
                lanePath.lineTo(-7f, -5f)
                laneHeadPath.moveTo(-11f, -5f)
                laneHeadPath.lineTo(-6f, -8f)
                laneHeadPath.lineTo(-6f, -2f)
                laneHeadPath.close()
            }
            NavigationUpdate.DIRECTION_RIGHT,
            NavigationUpdate.DIRECTION_SLIGHT_RIGHT,
            NavigationUpdate.DIRECTION_EXIT -> {
                lanePath.moveTo(0f, 3f)
                lanePath.lineTo(0f, 0f)
                lanePath.quadTo(0f, -5f, 4f, -5f)
                lanePath.lineTo(7f, -5f)
                laneHeadPath.moveTo(11f, -5f)
                laneHeadPath.lineTo(6f, -8f)
                laneHeadPath.lineTo(6f, -2f)
                laneHeadPath.close()
            }
            NavigationUpdate.DIRECTION_UTURN -> {
                lanePath.moveTo(6f, 9f)
                lanePath.lineTo(6f, -3f)
                lanePath.cubicTo(6f, -12f, -6f, -12f, -6f, -3f)
                lanePath.lineTo(-6f, 1f)
                laneHeadPath.moveTo(-6f, 6f)
                laneHeadPath.lineTo(-9f, 0f)
                laneHeadPath.lineTo(-3f, 0f)
                laneHeadPath.close()
            }
            NavigationUpdate.DIRECTION_UTURN_RIGHT -> {
                lanePath.moveTo(-6f, 9f)
                lanePath.lineTo(-6f, -3f)
                lanePath.cubicTo(-6f, -12f, 6f, -12f, 6f, -3f)
                lanePath.lineTo(6f, 1f)
                laneHeadPath.moveTo(6f, 6f)
                laneHeadPath.lineTo(9f, 0f)
                laneHeadPath.lineTo(3f, 0f)
                laneHeadPath.close()
            }
            else -> {
                lanePath.moveTo(-3f, 1f)
                lanePath.lineTo(3f, 1f)
            }
        }

        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.scale(scale, scale)
        laneArrowPaint.color = color
        laneArrowPaint.strokeWidth = 1.8f / scale
        canvas.drawPath(lanePath, laneArrowPaint)
        fillPaint.color = color
        canvas.drawPath(laneHeadPath, fillPaint)
        canvas.restore()
    }

    private fun drawDistance(canvas: Canvas) {
        val meters = navigation.maneuverDistanceMeters
        val badge = RoundNavFormat.distance(meters)
        val color = when (RoundNavFormat.distanceTone(meters)) {
            RoundNavDistanceTone.FAR -> Color.rgb(54, 200, 113)
            RoundNavDistanceTone.MEDIUM -> Color.rgb(255, 180, 62)
            RoundNavDistanceTone.NEAR -> Color.rgb(243, 91, 109)
        }
        distanceNumberPaint.color = color
        distanceUnitPaint.color = color
        distanceNumberPaint.textSize = if (badge.isKilometers) 37f else 42f
        distanceUnitPaint.textSize = if (badge.isKilometers) 23f else 34f
        val gap = if (badge.isKilometers) 2f else 3f
        val numberWidth = distanceNumberPaint.measureText(badge.value)
        val unitWidth = distanceUnitPaint.measureText(badge.unit)
        val left = (240f - numberWidth - gap - unitWidth) / 2f
        canvas.drawText(badge.value, left, 144f, distanceNumberPaint)
        canvas.drawText(
            badge.unit,
            left + numberWidth + gap,
            144f,
            distanceUnitPaint
        )
    }

    private fun drawNavigationStatus(canvas: Canvas, nowElapsedMs: Long) {
        val light = navigation.trafficLight
        val seconds = light?.remainingSeconds(nowElapsedMs)
        val lightColor = light?.color
        if (seconds != null &&
            (lightColor == TrafficLightColor.RED ||
                lightColor == TrafficLightColor.GREEN ||
                lightColor == TrafficLightColor.YELLOW)
        ) {
            val color = when (lightColor) {
                TrafficLightColor.RED -> Color.rgb(243, 91, 109)
                TrafficLightColor.GREEN -> Color.rgb(54, 200, 113)
                else -> Color.rgb(255, 180, 62)
            }
            val count = seconds.toString()
            val countWidth = summaryPaint.measureText(count)
            val unitWidth = summaryPaint.measureText(" 秒")
            val groupWidth = 8f + 5f + countWidth + unitWidth
            val left = (240f - groupWidth) / 2f
            fillPaint.color = color
            canvas.drawCircle(left + 3.9f, 187f, 3.9f, fillPaint)
            summaryPaint.color = color
            canvas.drawText(count, left + 14f, 191f, summaryPaint)
            summaryPaint.color = Color.rgb(178, 181, 191)
            canvas.drawText(
                " 秒",
                left + 14f + countWidth,
                191f,
                summaryPaint
            )
            return
        }

        val summary = RoundNavFormat.remaining(
            navigation.remainingDistanceMeters,
            navigation.remainingDurationSeconds
        ) ?: return
        summaryPaint.color = Color.rgb(178, 181, 191)
        summaryPaint.textSize = 10.5f
        if (summaryPaint.measureText(summary) > 190f) {
            summaryPaint.textSize = 9.2f
        }
        canvas.drawText(summary, 120f, 190f, summaryPaint)
        summaryPaint.textSize = 10.5f
    }

    private fun drawCurrentSpeed(canvas: Canvas) {
        val speed = navigation.currentSpeedKph?.takeIf { it >= 0 } ?: return
        val value = speed.toString()
        val unit = " km/h"
        val valueWidth = speedNumberPaint.measureText(value)
        val unitWidth = speedUnitPaint.measureText(unit)
        val totalWidth = valueWidth + unitWidth
        val left = (240f - totalWidth) / 2f
        canvas.drawText(value, left, 220f, speedNumberPaint)
        canvas.drawText(unit, left + valueWidth, 220f, speedUnitPaint)
    }

    private fun drawCruisePage(canvas: Canvas) {
        textPaint.color = Color.rgb(91, 239, 240)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize = 12f
        canvas.drawText("CRUISE", 120f, 51f, textPaint)

        textPaint.color = Color.WHITE
        textPaint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textPaint.textSize = 58f
        canvas.drawText(
            (navigation.currentSpeedKph ?: 0).toString(),
            120f,
            124f,
            textPaint
        )
        mutedPaint.textSize = 12f
        canvas.drawText("km/h", 120f, 141f, mutedPaint)

        mutedPaint.textSize = 15f
        canvas.drawText(
            ellipsize(
                navigation.currentRoad.ifBlank {
                    navigation.nextRoad.ifBlank { "当前道路未知" }
                },
                190f,
                textPaint
            ),
            120f,
            176f,
            mutedPaint
        )
        navigation.speedLimitKph?.let {
            mutedPaint.textSize = 11f
            canvas.drawText("限速 $it km/h", 120f, 197f, mutedPaint)
        }
    }

    private fun drawNotificationsPage(canvas: Canvas) {
        textPaint.color = Color.rgb(91, 239, 240)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize = 12f
        canvas.drawText("MESSAGES  ${notifications.size}", 120f, 51f, textPaint)
        if (notifications.isEmpty()) {
            drawCenteredMessage(canvas, "暂无新消息", "通知会在这里同步显示")
            return
        }
        var y = 70f
        notifications.take(3).forEachIndexed { index, item ->
            mutedPaint.textSize = 9.5f
            mutedPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(
                ellipsize(item.appName, 145f, mutedPaint),
                31f,
                y,
                mutedPaint
            )
            mutedPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(relativeTime(item.postedAt), 209f, y, mutedPaint)
            mutedPaint.textAlign = Paint.Align.CENTER

            textPaint.color = Color.WHITE
            textPaint.textSize = 11.5f
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textPaint.textAlign = Paint.Align.LEFT
            val title = item.title.ifBlank { item.appName }
            canvas.drawText(ellipsize(title, 178f, textPaint), 31f, y + 16f, textPaint)
            mutedPaint.textSize = 10f
            mutedPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(
                ellipsize(item.text.ifBlank { "无消息正文" }, 178f, mutedPaint),
                31f,
                y + 31f,
                mutedPaint
            )
            textPaint.textAlign = Paint.Align.CENTER
            if (index < min(notifications.size, 3) - 1) {
                canvas.drawLine(31f, y + 40f, 209f, y + 40f, linePaint)
            }
            y += 51f
        }
    }

    private fun drawMediaPage(canvas: Canvas) {
        textPaint.color = Color.rgb(91, 239, 240)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize = 12f
        canvas.drawText("MEDIA", 120f, 51f, textPaint)
        if (!media.active) {
            drawCenteredMessage(canvas, "暂无媒体播放", "打开音乐 App 后会自动同步")
            return
        }

        fillPaint.color = Color.rgb(15, 47, 70)
        canvas.drawCircle(120f, 96f, 31f, fillPaint)
        ringPaint.alpha = 210
        ringPaint.color = Color.rgb(91, 239, 240)
        canvas.drawCircle(120f, 96f, 31f, ringPaint)
        ringPaint.color = Color.rgb(29, 102, 145)
        textPaint.color = Color.WHITE
        textPaint.textSize = 28f
        textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        canvas.drawText("♪", 120f, 106f, textPaint)

        textPaint.textSize = 14f
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(ellipsize(media.title, 186f, textPaint), 120f, 148f, textPaint)
        mutedPaint.textSize = 11.5f
        canvas.drawText(ellipsize(media.artist, 186f, mutedPaint), 120f, 166f, mutedPaint)

        drawMediaButton(
            canvas,
            CompanionDashboardControlGeometry.PREVIOUS_X,
            primary = false
        ) {
            drawSkipSymbol(
                canvas,
                CompanionDashboardControlGeometry.PREVIOUS_X,
                forward = false
            )
        }
        fillPaint.color = if (media.playing) {
            Color.rgb(91, 239, 240)
        } else {
            Color.rgb(29, 102, 145)
        }
        canvas.drawCircle(
            CompanionDashboardControlGeometry.PLAY_PAUSE_X,
            CompanionDashboardControlGeometry.CENTER_Y,
            19f,
            fillPaint
        )
        drawPlaybackSymbol(
            canvas,
            media.playing,
            CompanionDashboardControlGeometry.PLAY_PAUSE_X
        )
        drawMediaButton(
            canvas,
            CompanionDashboardControlGeometry.NEXT_X,
            primary = false
        ) {
            drawSkipSymbol(
                canvas,
                CompanionDashboardControlGeometry.NEXT_X,
                forward = true
            )
        }
    }

    private fun drawPageDots(canvas: Canvas) {
        val centerY = 229f
        val startX = 106f
        CompanionPage.entries.forEachIndexed { index, page ->
            fillPaint.color = if (page == currentPage) {
                Color.rgb(91, 239, 240)
            } else {
                Color.rgb(47, 71, 95)
            }
            canvas.drawCircle(startX + index * 14f, centerY, 2.8f, fillPaint)
        }
    }

    private fun drawCenteredMessage(canvas: Canvas, title: String, detail: String) {
        textPaint.color =
            if (currentPage == CompanionPage.NAVIGATION) Color.WHITE
            else Color.rgb(91, 239, 240)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize = 20f
        canvas.drawText(title, 120f, 112f, textPaint)
        mutedPaint.textSize = 11.5f
        canvas.drawText(detail, 120f, 138f, mutedPaint)
        mutedPaint.textSize = 10.5f
        canvas.drawText("手机主屏可以关闭", 120f, 188f, mutedPaint)
    }

    private fun drawDirection(canvas: Canvas, direction: Int) {
        arrow.reset()
        arrowHead.reset()
        when (direction) {
            NavigationUpdate.DIRECTION_LEFT -> {
                arrow.moveTo(145f, 96f)
                arrow.lineTo(145f, 66f)
                arrow.cubicTo(145f, 59f, 141f, 56f, 134f, 56f)
                arrow.lineTo(105f, 56f)
                arrowHead.moveTo(94f, 56f)
                arrowHead.lineTo(111f, 44f)
                arrowHead.lineTo(111f, 68f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_RIGHT -> {
                arrow.moveTo(95f, 96f)
                arrow.lineTo(95f, 66f)
                arrow.cubicTo(95f, 59f, 99f, 56f, 106f, 56f)
                arrow.lineTo(135f, 56f)
                arrowHead.moveTo(146f, 56f)
                arrowHead.lineTo(129f, 44f)
                arrowHead.lineTo(129f, 68f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_STRAIGHT -> {
                arrow.moveTo(120f, 97f)
                arrow.lineTo(120f, 58f)
                arrowHead.moveTo(120f, 36f)
                arrowHead.lineTo(105f, 58f)
                arrowHead.lineTo(135f, 58f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_UTURN -> {
                arrow.moveTo(143f, 95f)
                arrow.lineTo(143f, 64f)
                arrow.cubicTo(143f, 32f, 97f, 32f, 97f, 64f)
                arrow.lineTo(97f, 80f)
                arrowHead.moveTo(97f, 93f)
                arrowHead.lineTo(85f, 74f)
                arrowHead.lineTo(109f, 74f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_SLIGHT_LEFT -> {
                arrow.moveTo(143f, 95f)
                arrow.lineTo(143f, 78f)
                arrow.cubicTo(143f, 68f, 139f, 64f, 133f, 61f)
                arrow.lineTo(112f, 44f)
                arrowHead.moveTo(100f, 37f)
                arrowHead.lineTo(125f, 42f)
                arrowHead.lineTo(112f, 57f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_SLIGHT_RIGHT,
            NavigationUpdate.DIRECTION_EXIT -> {
                arrow.moveTo(97f, 95f)
                arrow.lineTo(97f, 78f)
                arrow.cubicTo(97f, 68f, 101f, 64f, 107f, 61f)
                arrow.lineTo(128f, 44f)
                arrowHead.moveTo(140f, 37f)
                arrowHead.lineTo(115f, 42f)
                arrowHead.lineTo(128f, 57f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_MERGE -> {
                arrow.moveTo(120f, 96f)
                arrow.lineTo(120f, 72f)
                arrow.cubicTo(120f, 62f, 126f, 56f, 134f, 50f)
                arrow.lineTo(139f, 46f)
                arrowHead.moveTo(151f, 40f)
                arrowHead.lineTo(132f, 41f)
                arrowHead.lineTo(140f, 58f)
                arrowHead.close()
            }
            NavigationUpdate.DIRECTION_ARRIVE -> {
                arrow.moveTo(101f, 94f)
                arrow.lineTo(101f, 46f)
                arrow.moveTo(102f, 49f)
                arrow.lineTo(147f, 49f)
                arrow.lineTo(137f, 62f)
                arrow.lineTo(147f, 75f)
                arrow.lineTo(102f, 75f)
                arrowHead.moveTo(106f, 50f)
                arrowHead.lineTo(143f, 50f)
                arrowHead.lineTo(135f, 62f)
                arrowHead.lineTo(143f, 74f)
                arrowHead.lineTo(106f, 74f)
                arrowHead.close()
            }
            else -> return
        }
        accentPaint.color = Color.WHITE
        accentPaint.style = Paint.Style.STROKE
        accentPaint.strokeWidth = 9.5f
        accentPaint.strokeCap = Paint.Cap.ROUND
        accentPaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(arrow, accentPaint)
        if (!arrowHead.isEmpty) {
            fillPaint.color = Color.WHITE
            canvas.drawPath(arrowHead, fillPaint)
        }
        accentPaint.color = Color.rgb(91, 239, 240)
        accentPaint.strokeWidth = 8f
    }

    private fun drawTrafficLight(canvas: Canvas, nowElapsedMs: Long) {
        val light = navigation.trafficLight
        val remainingSeconds = light?.remainingSeconds(nowElapsedMs)
        val color = when (light?.color) {
            TrafficLightColor.GREEN -> Color.rgb(74, 222, 128)
            TrafficLightColor.YELLOW -> Color.rgb(251, 191, 36)
            TrafficLightColor.RED -> Color.rgb(248, 83, 83)
            else -> Color.rgb(61, 79, 105)
        }
        fillPaint.color = color
        canvas.drawCircle(177f, 201f, 8f, fillPaint)
        mutedPaint.textAlign = Paint.Align.LEFT
        mutedPaint.textSize = 12f
        val directionArrow = when (light?.direction) {
            TrafficLightDirection.LEFT -> "←"
            TrafficLightDirection.RIGHT -> "→"
            TrafficLightDirection.STRAIGHT -> "↑"
            TrafficLightDirection.U_TURN -> "↶"
            else -> ""
        }
        canvas.drawText(
            if (remainingSeconds != null) {
                "$directionArrow${remainingSeconds}s"
            } else if (navigation.remainingTrafficLights != null) {
                "沿途${navigation.remainingTrafficLights}个"
            } else {
                "--"
            },
            190f,
            205f,
            mutedPaint
        )
        mutedPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawLaneGuidance(canvas: Canvas): Boolean {
        val lanes = navigation.laneGuidance.firstOrNull() ?: return false
        val directions = lanes.directions.take(5)
        if (directions.isEmpty()) return false
        val spacing = 18f
        val startX = 120f - ((directions.size - 1) * spacing / 2f)
        directions.forEachIndexed { index, direction ->
            fillPaint.color = when {
                index == lanes.selectedIndex -> Color.rgb(91, 239, 240)
                else -> Color.rgb(48, 107, 140)
            }
            canvas.drawRoundRect(
                startX + index * spacing - 6f,
                212f,
                startX + index * spacing + 6f,
                223f,
                2f,
                2f,
                fillPaint
            )
            mutedPaint.textAlign = Paint.Align.CENTER
            mutedPaint.textSize = 8f
            mutedPaint.color = Color.WHITE
            canvas.drawText(
                when (direction) {
                    2, 4 -> "‹"
                    3, 5 -> "›"
                    8 -> "↶"
                    else -> "↑"
                },
                startX + index * spacing,
                221f,
                mutedPaint
            )
        }
        mutedPaint.color = Color.rgb(151, 174, 203)
        return true
    }

    private fun drawMediaButton(
        canvas: Canvas,
        centerX: Float,
        primary: Boolean,
        drawSymbol: () -> Unit
    ) {
        fillPaint.color = if (primary) {
            Color.rgb(91, 239, 240)
        } else {
            Color.rgb(12, 40, 61)
        }
        canvas.drawCircle(
            centerX,
            CompanionDashboardControlGeometry.CENTER_Y,
            if (primary) 19f else 16f,
            fillPaint
        )
        ringPaint.alpha = 210
        ringPaint.color = Color.rgb(47, 134, 166)
        canvas.drawCircle(
            centerX,
            CompanionDashboardControlGeometry.CENTER_Y,
            if (primary) 19f else 16f,
            ringPaint
        )
        ringPaint.color = Color.rgb(29, 102, 145)
        drawSymbol()
    }

    private fun drawPlaybackSymbol(canvas: Canvas, playing: Boolean, centerX: Float) {
        fillPaint.color = Color.rgb(3, 10, 24)
        if (playing) {
            canvas.drawRect(centerX - 8f, 191f, centerX - 3f, 205f, fillPaint)
            canvas.drawRect(centerX + 3f, 191f, centerX + 8f, 205f, fillPaint)
        } else {
            mediaIcon.reset()
            mediaIcon.moveTo(centerX - 6f, 190f)
            mediaIcon.lineTo(centerX + 8f, 198f)
            mediaIcon.lineTo(centerX - 6f, 206f)
            mediaIcon.close()
            canvas.drawPath(mediaIcon, fillPaint)
        }
    }

    private fun drawSkipSymbol(canvas: Canvas, centerX: Float, forward: Boolean) {
        fillPaint.color = Color.rgb(218, 244, 255)
        mediaIcon.reset()
        if (forward) {
            mediaIcon.moveTo(centerX - 8f, 191f)
            mediaIcon.lineTo(centerX + 3f, 198f)
            mediaIcon.lineTo(centerX - 8f, 205f)
            mediaIcon.close()
            canvas.drawPath(mediaIcon, fillPaint)
            canvas.drawRect(centerX + 5f, 191f, centerX + 8f, 205f, fillPaint)
        } else {
            mediaIcon.moveTo(centerX + 8f, 191f)
            mediaIcon.lineTo(centerX - 3f, 198f)
            mediaIcon.lineTo(centerX + 8f, 205f)
            mediaIcon.close()
            canvas.drawPath(mediaIcon, fillPaint)
            canvas.drawRect(centerX - 8f, 191f, centerX - 5f, 205f, fillPaint)
        }
    }

    private fun distanceText(meters: Int): String =
        if (meters >= 1000) {
            String.format("%.1f km", meters / 1000f)
        } else {
            "$meters m"
        }

    private fun relativeTime(postedAt: Long): String {
        val seconds = ((System.currentTimeMillis() - postedAt) / 1000L).coerceAtLeast(0L)
        return when {
            seconds < 60 -> "刚刚"
            seconds < 3600 -> "${seconds / 60} 分"
            seconds < 86_400 -> "${seconds / 3600} 时"
            else -> "${seconds / 86_400} 天"
        }
    }

    private fun ellipsize(text: String, maxWidth: Float, paint: Paint): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}
