package com.esp32.mirror.viewport

object ViewportVersionGuard {
    fun accepts(packetVersion: Int, currentVersion: Int): Boolean =
        packetVersion == currentVersion

    fun requiresKeyframe(sentVersion: Int, currentVersion: Int): Boolean =
        sentVersion != currentVersion
}
