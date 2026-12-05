package com.esp32.mirror.profile

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

object ForegroundAppDetector {
    fun interface Listener {
        fun onStableForeground(packageName: String, orientation: Int)
    }

    private const val DEBOUNCE_MS = 650L
    private const val OWN_PACKAGE = "com.esp32.mirror"
    private val ignoredPackages = setOf(
        OWN_PACKAGE,
        "com.android.systemui",
        "com.android.inputmethod.latin",
        "com.google.android.inputmethod.latin"
    )
    private val handler = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private var lastStablePackage = ""
    private var lastStableOrientation = Configuration.ORIENTATION_UNDEFINED
    private var pendingPackage = ""

    private val commit = Runnable {
        val packageName = pendingPackage
        if (packageName.isBlank() ||
            (packageName == lastStablePackage &&
                currentOrientation == lastStableOrientation)
        ) {
            return@Runnable
        }
        lastStablePackage = packageName
        lastStableOrientation = currentOrientation
        listener?.onStableForeground(packageName, currentOrientation)
    }

    @Volatile
    private var currentOrientation = Configuration.ORIENTATION_PORTRAIT

    fun attach(context: Context, listener: Listener?) {
        this.listener = listener
        updateOrientation(context)
    }

    fun updateOrientation(context: Context) {
        currentOrientation = context.resources.configuration.orientation
    }

    fun onAccessibilityEvent(
        context: Context,
        event: AccessibilityEvent,
        activePackageName: String? = null
    ) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }
        val eventPackage = event.packageName?.toString().orEmpty()
        val packageName = eventPackage.takeUnless {
            it.isBlank() || it in ignoredPackages ||
                it.lowercase().contains("inputmethod") ||
                it.lowercase().contains("keyboard")
        } ?: activePackageName.orEmpty()
        val lowerPackage = packageName.lowercase()
        if (packageName.isBlank() || packageName in ignoredPackages ||
            lowerPackage.contains("inputmethod") ||
            lowerPackage.contains("keyboard")
        ) {
            return
        }
        updateOrientation(context)
        pendingPackage = packageName
        handler.removeCallbacks(commit)
        handler.postDelayed(commit, DEBOUNCE_MS)
    }

    fun lastPackage(): String = lastStablePackage
}
