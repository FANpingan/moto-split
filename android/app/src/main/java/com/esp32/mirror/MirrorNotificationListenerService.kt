package com.esp32.mirror

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MirrorNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val AMAP_PACKAGE = "com.autonavi.minimap"
        private var lastSignature = ""
        private var lastPostedAt = 0L

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(
                context,
                MirrorNotificationListenerService::class.java
            ).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            return enabled.split(':').any { it.equals(expected, true) }
        }
    }

    override fun onNotificationPosted(statusBarNotification: StatusBarNotification?) {
        val notification = statusBarNotification?.notification ?: return
        if (statusBarNotification.packageName != AMAP_PACKAGE) return

        val extras = notification.extras ?: return
        val text = linkedSetOf<String>()
        fun add(value: CharSequence?) {
            value?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(text::add)
        }

        add(extras.getCharSequence(Notification.EXTRA_TITLE))
        add(extras.getCharSequence(Notification.EXTRA_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.forEach(::add)
        if (text.isEmpty()) return

        val navigationText = text.joinToString(" ")
        val signature = "$navigationText|${extras.getInt(Notification.EXTRA_PROGRESS)}"
        val now = System.currentTimeMillis()
        if (signature == lastSignature && now - lastPostedAt < 400L) return
        lastSignature = signature
        lastPostedAt = now

        val lightContext = text.filter(::isTrafficLightText).joinToString(" ")
        val update = NavigationUpdate.parse(navigationText, lightContext)
        if (update.active) {
            MirrorService.offerNavigation(update)
        }
    }

    override fun onNotificationRemoved(statusBarNotification: StatusBarNotification?) {
        if (statusBarNotification?.packageName == AMAP_PACKAGE) {
            lastSignature = ""
            lastPostedAt = 0L
        }
    }

    private fun isTrafficLightText(value: String): Boolean {
        val lower = value.lowercase()
        return value.contains("红绿灯") || value.contains("红灯") ||
            value.contains("绿灯") || value.contains("黄灯") ||
            lower.contains("traffic light") ||
            lower.contains("trafficlight") ||
            lower.contains("countdown") ||
            lower.contains("signal")
    }
}
