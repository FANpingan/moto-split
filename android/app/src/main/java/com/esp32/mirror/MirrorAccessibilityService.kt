package com.esp32.mirror

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.profile.ForegroundAppDetector

class MirrorAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        private var instance: MirrorAccessibilityService? = null
        private const val AMAP_PACKAGE = "com.autonavi.minimap"
        private const val MAX_NODES = 320
        private const val MAX_LIGHT_CONTEXT_CHARS = 2048
        private var lastParseAt = 0L

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(
                context,
                MirrorAccessibilityService::class.java
            ).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return instance != null ||
                enabled.split(':').any { it.equals(expected, true) }
        }

        fun dispatch(gesture: GestureDescription): Boolean {
            val service = instance ?: return false
            return service.dispatchGesture(gesture, null, null)
        }

    }

    override fun onServiceConnected() {
        instance = this
        ForegroundAppDetector.attach(this) { packageName, orientation ->
            val repository = AppProfileRepository(this)
            repository.setLastForegroundPackage(packageName, orientation)
            if (repository.isAutoApplyEnabled() &&
                !repository.isManualLocked()
            ) {
                MirrorService.applyForegroundProfile(packageName, orientation)
            }
        }
        serviceInfo = serviceInfo?.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            eventTypes = eventTypes or
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            notificationTimeout = 50
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        ForegroundAppDetector.onAccessibilityEvent(
            this,
            event,
            rootInActiveWindow?.packageName?.toString()
        )
        val packageName = event.packageName?.toString().orEmpty()
        if (!isAmap(packageName)) return

        val now = System.currentTimeMillis()
        if (now - lastParseAt < 200L) return
        lastParseAt = now

        val text = linkedSetOf<String>()
        val lightContext = StringBuilder()
        val visitedCount = intArrayOf(0)
        event.text.forEach { value ->
            value?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(text::add)
        }
        event.contentDescription?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let(text::add)

        collectNavigationText(
            rootInActiveWindow,
            text,
            lightContext,
            depth = 0,
            visitedCount = visitedCount
        )
        for (window in windows) {
            collectNavigationText(
                window.root,
                text,
                lightContext,
                depth = 0,
                visitedCount = visitedCount
            )
        }
        if (text.isEmpty()) return

        val update = NavigationUpdate.parse(
            text.joinToString(" "),
            lightContext.toString()
        )
        if (update.active) {
            MirrorService.offerNavigation(update)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun collectNavigationText(
        node: AccessibilityNodeInfo?,
        output: MutableSet<String>,
        lightContext: StringBuilder,
        depth: Int,
        visitedCount: IntArray
    ) {
        if (node == null || depth > 16) return
        visitedCount[0]++
        if (visitedCount[0] > MAX_NODES) return
        collectNodeText(node, output, lightContext)
        for (index in 0 until node.childCount) {
            if (visitedCount[0] >= MAX_NODES) break
            collectNavigationText(
                node.getChild(index),
                output,
                lightContext,
                depth + 1,
                visitedCount
            )
        }
    }

    private fun collectNodeText(
        node: AccessibilityNodeInfo,
        output: MutableSet<String>,
        lightContext: StringBuilder
    ) {
        val nodeText = node.text?.toString()?.trim().orEmpty()
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        val viewId = node.viewIdResourceName.orEmpty()
        val combined = "$nodeText $description $viewId"
        if (nodeText.isNotEmpty()) output += nodeText
        if (description.isNotEmpty() && description != nodeText) {
            output += description
        }
        if (isTrafficLightContext(combined) &&
            lightContext.length < MAX_LIGHT_CONTEXT_CHARS
        ) {
            lightContext.append(' ').append(combined)
        }
    }

    private fun isTrafficLightContext(value: String): Boolean {
        val lower = value.lowercase()
        return value.contains("红绿灯") || value.contains("红灯") ||
            value.contains("绿灯") || value.contains("黄灯") ||
            lower.contains("trafficlight") ||
            lower.contains("traffic_light") ||
            lower.contains("traffic light") ||
            lower.contains("countdown") ||
            lower.contains("signal")
    }

    private fun isAmap(packageName: String): Boolean {
        return packageName.equals(AMAP_PACKAGE, true) ||
            packageName.contains("autonavi", true) ||
            packageName.contains("amap", true)
    }
}
