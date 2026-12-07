package com.esp32.mirror

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.profile.ForegroundAppDetector

class MirrorAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        private var instance: MirrorAccessibilityService? = null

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
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

}
