package com.esp32.mirror

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.LinkedHashMap

class MirrorNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val OWN_PACKAGE = "com.esp32.mirror"
        private const val NAVIGATION_SNAPSHOT_INTERVAL_MS = 5_000L
        private val IGNORED_PACKAGES = setOf(
            OWN_PACKAGE,
            "android",
            "com.android.systemui",
            "com.hihonor.android.launcher"
        )
        private var lastNavigationSignature = ""
        private var lastNavigationPostedAt = 0L
        @Volatile
        private var lastSnapshotCount = -1
        @Volatile
        private var lastSnapshotError = ""
        @Volatile
        private var lastNavigationText = ""
        @Volatile
        private var lastNavigationActive = false
        @Volatile
        private var lastNavigationAt = 0L
        @Volatile
        private var lastPollAt = 0L
        @Volatile
        private var lastNotificationPackages = ""

        @Volatile
        private var instance: MirrorNotificationListenerService? = null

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

        fun requestReconnect(context: Context): Boolean {
            if (instance != null) return true
            if (!isEnabled(context)) return false
            return runCatching {
                requestRebind(
                    ComponentName(
                        context,
                        MirrorNotificationListenerService::class.java
                    )
                )
                true
            }.getOrDefault(false)
        }

        fun toggleMediaPlayback(): Boolean {
            val service = instance ?: return false
            val controller = service.activeMediaController() ?: return false
            val playing =
                controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
            service.postRefreshMedia()
            return true
        }

        fun skipMediaNext(): Boolean {
            val service = instance ?: return false
            val controller = service.activeMediaController() ?: return false
            controller.transportControls.skipToNext()
            service.postRefreshMedia()
            return true
        }

        fun skipMediaPrevious(): Boolean {
            val service = instance ?: return false
            val controller = service.activeMediaController() ?: return false
            controller.transportControls.skipToPrevious()
            service.postRefreshMedia()
            return true
        }

        fun refreshSnapshot(): Boolean {
            val service = instance ?: return false
            service.reloadActiveNotificationSnapshot(forceNavigation = true)
            service.refreshMediaState()
            return true
        }

        fun diagnostics(): String {
            return "notificationListener.connected=${instance != null} " +
                "snapshotCount=$lastSnapshotCount " +
                "snapshotError=$lastSnapshotError " +
                "navigationText=${lastNavigationText.replace('\n', ' ')} " +
                "navigationActive=$lastNavigationActive " +
                "navigationAt=$lastNavigationAt " +
                "lastPollAt=$lastPollAt " +
                "packages=$lastNotificationPackages"
        }
    }

    private val mediaHandler = Handler(Looper.getMainLooper())
    private var lastNavigationSnapshotAt = 0L
    private val mediaPoll = object : Runnable {
        override fun run() {
            refreshMediaState()
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastNavigationSnapshotAt >= NAVIGATION_SNAPSHOT_INTERVAL_MS) {
                lastNavigationSnapshotAt = now
                reloadActiveNavigationSnapshot()
            }
            mediaHandler.postDelayed(this, 2_000L)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        lastSnapshotError = ""
        NavigationMonitorRepository.setListenerConnected(true)
        reloadActiveNotificationSnapshot()
        lastNavigationSnapshotAt = android.os.SystemClock.elapsedRealtime()
        refreshMediaState()
        mediaHandler.removeCallbacks(mediaPoll)
        mediaHandler.postDelayed(mediaPoll, 1_000L)
    }

    override fun onListenerDisconnected() {
        mediaHandler.removeCallbacks(mediaPoll)
        lastSnapshotError = "listener disconnected"
        NavigationMonitorRepository.setListenerConnected(false, lastSnapshotError)
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        mediaHandler.removeCallbacks(mediaPoll)
        NavigationMonitorRepository.setListenerConnected(false, "listener destroyed")
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(statusBarNotification: StatusBarNotification?) {
        val posted = statusBarNotification ?: return
        if (AmapBroadcastParser.isAmapPackage(posted.packageName)) {
            processNavigationNotification(posted)
        }
        processCompanionNotification(posted)
        refreshMediaState()
    }

    override fun onNotificationRemoved(statusBarNotification: StatusBarNotification?) {
        val removed = statusBarNotification ?: return
        if (AmapBroadcastParser.isAmapPackage(removed.packageName)) {
            lastNavigationSignature = ""
            lastNavigationPostedAt = 0L
            MirrorService.clearNavigation()
        }
        MirrorService.removePhoneNotification(removed.key)
        refreshMediaState()
    }

    private fun processNavigationNotification(statusBarNotification: StatusBarNotification) {
        val notification = statusBarNotification.notification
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
        val extraScreen = AmapExtraScreenParser.parse(
            extras.getCharSequence(AmapExtraScreenParser.EXTRA_RES_ID)
                ?.toString(),
            extras.getInt(AmapExtraScreenParser.EXTRA_NOTIFICATION_INDEX, -1)
        )
        extraScreen?.templateContent?.let(::add)
        val titleText = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()
            ?.trim()
            .orEmpty()
        val monitorFields = NavigationMonitorRepository.describeBundle(extras)
        if (text.isEmpty()) {
            lastNavigationText = "<empty>"
            lastNavigationAt = System.currentTimeMillis()
            if (lastNavigationSignature != "<empty>") {
                lastNavigationSignature = "<empty>"
                lastNavigationPostedAt = lastNavigationAt
                NavigationMonitorRepository.recordNotification(
                    lastNavigationAt,
                    titleText,
                    "",
                    null,
                    monitorFields
                )
            }
            return
        }

        val navigationText = text.joinToString(" ")
        lastNavigationText = navigationText.take(600)
        lastNavigationAt = System.currentTimeMillis()
        val keys = extras.keySet().joinToString(",")
        Log.i(
            "ESP32NavDiag",
            "notification keys=$keys text=${navigationText.take(600)}"
        )
        val signature = "$navigationText|${extras.getInt(Notification.EXTRA_PROGRESS)}"
        val now = System.currentTimeMillis()
        val changed = signature != lastNavigationSignature
        if (signature == lastNavigationSignature && now - lastNavigationPostedAt < 400L) {
            return
        }
        lastNavigationSignature = signature
        lastNavigationPostedAt = now

        val lightContext = text.filter(::isTrafficLightText).joinToString(" ")
        val parsedUpdate = NavigationUpdate.parse(
            navigationText,
            lightContext
        )
        val update = if (
            parsedUpdate.direction == NavigationUpdate.DIRECTION_UNKNOWN &&
            extraScreen != null
        ) {
            parsedUpdate.copy(direction = extraScreen.maneuver)
        } else {
            parsedUpdate
        }
        lastNavigationActive = update.active
        if (changed) {
            NavigationMonitorRepository.recordNotification(
                now,
                titleText,
                navigationText,
                update.toNavigationState(SystemClock.elapsedRealtime()),
                monitorFields
            )
        }
        if (update.active) {
            MirrorService.offerNotificationNavigation(update)
        }
    }

    private fun processCompanionNotification(statusBarNotification: StatusBarNotification) {
        if (statusBarNotification.packageName in IGNORED_PACKAGES) return
        if (AmapBroadcastParser.isAmapPackage(statusBarNotification.packageName)) return
        val notification = statusBarNotification.notification
        val extras = notification.extras ?: return
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return
        if (notification.category == Notification.CATEGORY_TRANSPORT) return

        fun value(key: String): String =
            extras.getCharSequence(key)?.toString()?.trim().orEmpty()
        val title = value(Notification.EXTRA_TITLE)
        val text = value(Notification.EXTRA_BIG_TEXT)
            .ifBlank { value(Notification.EXTRA_TEXT) }
            .ifBlank { value(Notification.EXTRA_SUB_TEXT) }
            .ifBlank { value(Notification.EXTRA_INFO_TEXT) }
        if (title.isBlank() && text.isBlank()) return
        val navigationText = "$title $text".trim()
        if (looksLikeNavigationNotification(
                statusBarNotification.packageName,
                notification,
                navigationText
            )
        ) {
            val now = System.currentTimeMillis()
            val update = NavigationUpdate.parse(navigationText)
            NavigationMonitorRepository.recordNotification(
                receivedAtWallMs = now,
                title = title,
                text = navigationText,
                state = update.toNavigationState(SystemClock.elapsedRealtime()),
                fields = NavigationMonitorRepository.describeBundle(extras),
                source = NavigationMonitorSource.NAVIGATION_NOTIFICATION
            )
        }

        val appName = runCatching {
            val info = packageManager.getApplicationInfo(
                statusBarNotification.packageName,
                0
            )
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(statusBarNotification.packageName)
        MirrorService.offerPhoneNotification(
            PhoneNotificationItem(
                key = statusBarNotification.key,
                packageName = statusBarNotification.packageName,
                appName = appName,
                title = title.take(60),
                text = text.take(160),
                postedAt = statusBarNotification.postTime
            )
        )
    }

    private fun reloadActiveNotificationSnapshot(forceNavigation: Boolean = false) {
        if (forceNavigation) {
            lastNavigationSignature = ""
            lastNavigationPostedAt = 0L
        }
        val current = currentActiveNotifications() ?: return
        lastSnapshotCount = current.size
        lastPollAt = android.os.SystemClock.elapsedRealtime()
        NavigationMonitorRepository.recordActiveSnapshot(
            current.size,
            current.map { it.packageName },
            lastSnapshotError
        )
        current.filter { AmapBroadcastParser.isAmapPackage(it.packageName) }
            .forEach(::processNavigationNotification)
        current.filter { it.packageName !in IGNORED_PACKAGES }
            .forEach(::processCompanionNotification)
    }

    private fun reloadActiveNavigationSnapshot() {
        val current = currentActiveNotifications()
        if (current != null) {
            NavigationMonitorRepository.recordActiveSnapshot(
                current.size,
                current.map { it.packageName },
                lastSnapshotError
            )
        }
        current
            ?.filter { AmapBroadcastParser.isAmapPackage(it.packageName) }
            ?.forEach(::processNavigationNotification)
        lastPollAt = android.os.SystemClock.elapsedRealtime()
    }

    private fun currentActiveNotifications(): Array<StatusBarNotification>? {
        val direct = runCatching { activeNotifications }
            .onFailure {
                lastSnapshotError = "service:${it.javaClass.simpleName}:${it.message}"
            }
            .getOrNull()
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        val fallback = manager?.let {
            runCatching { it.activeNotifications }
                .onFailure { error ->
                    lastSnapshotError =
                        "manager:${error.javaClass.simpleName}:${error.message}"
                }
                .getOrNull()
        }
        val merged = LinkedHashMap<String, StatusBarNotification>()
        direct?.forEach { merged[it.key] = it }
        fallback?.forEach { merged.putIfAbsent(it.key, it) }
        return merged.values.toTypedArray().ifEmpty {
            direct ?: fallback ?: return null
        }.also { notifications ->
            lastSnapshotError = ""
            lastNotificationPackages = notifications
                .map { it.packageName }
                .distinct()
                .sorted()
                .joinToString(",")
                .take(600)
        }
    }

    private fun refreshMediaState() {
        val controller = activeMediaController()
        if (controller == null) {
            MirrorService.offerMediaState(PhoneMediaState())
            return
        }
        val metadata = controller.metadata
        val playback = controller.playbackState
        MirrorService.offerMediaState(
            PhoneMediaState(
                active = metadata != null,
                packageName = controller.packageName,
                title = metadata
                    ?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    .orEmpty(),
                artist = metadata
                    ?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    .orEmpty(),
                playing = playback?.state == PlaybackState.STATE_PLAYING
            )
        )
    }

    private fun activeMediaController(): MediaController? {
        val manager = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
        val listener = ComponentName(this, MirrorNotificationListenerService::class.java)
        return runCatching {
            manager.getActiveSessions(listener)
                .filter {
                    it.metadata
                        ?.getString(MediaMetadata.METADATA_KEY_TITLE)
                        .orEmpty()
                        .isNotBlank()
                }
                .maxByOrNull {
                    if (it.playbackState?.state == PlaybackState.STATE_PLAYING) {
                        1
                    } else {
                        0
                    }
                }
        }.getOrNull()
    }

    private fun postRefreshMedia() {
        android.os.Handler(mainLooper).postDelayed(::refreshMediaState, 250L)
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

    private fun looksLikeNavigationNotification(
        packageName: String,
        notification: Notification,
        text: String
    ): Boolean {
        val lower = text.lowercase()
        return notification.category == Notification.CATEGORY_NAVIGATION ||
            packageName.contains("autonavi", true) ||
            packageName.contains("amap", true) ||
            text.contains("高德地图") ||
            text.contains("导航") ||
            text.contains("左转") ||
            text.contains("右转") ||
            text.contains("掉头") ||
            text.contains("红绿灯") ||
            text.contains("车道") ||
            text.contains("限速") ||
            lower.contains("navigation") ||
            lower.contains("turn left") ||
            lower.contains("turn right")
    }

    override fun dump(
        fd: FileDescriptor,
        writer: PrintWriter,
        args: Array<out String>?
    ) {
        writer.println(diagnostics())
        super.dump(fd, writer, args)
    }

}
