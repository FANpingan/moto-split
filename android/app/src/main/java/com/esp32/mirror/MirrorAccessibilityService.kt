package com.esp32.mirror

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }
}
