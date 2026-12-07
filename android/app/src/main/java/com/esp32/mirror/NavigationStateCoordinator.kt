package com.esp32.mirror

/**
 * Applies the navigation source priority and rejects stale or out-of-date data.
 *
 * Fresh Amap LinkSDK data must not be replaced by a broadcast or generic
 * notification while it is still fresh. Once it expires, a notification may
 * take over so the dashboard can still report that navigation is running.
 */
class NavigationStateCoordinator {
    private val lock = Any()
    private val latestBySource = mutableMapOf<NavigationSource, NavigationState>()

    fun offer(candidate: NavigationState, nowElapsedMs: Long): NavigationState? {
        if (!candidate.dataValid || candidate.source == NavigationSource.NONE) {
            return null
        }
        if (candidate.updatedAtElapsedMs <= 0L ||
            candidate.updatedAtElapsedMs > nowElapsedMs
        ) {
            return null
        }

        synchronized(lock) {
            val previousForSource = latestBySource[candidate.source]
            if (previousForSource != null &&
                candidate.updatedAtElapsedMs < previousForSource.updatedAtElapsedMs
            ) {
                return null
            }
            val before = selected(nowElapsedMs)
            latestBySource[candidate.source] = candidate
            val after = selected(nowElapsedMs)
            return after.takeIf { it !== before }
        }
    }

    fun snapshot(nowElapsedMs: Long): NavigationState =
        synchronized(lock) { selected(nowElapsedMs) }

    fun reset() {
        synchronized(lock) {
            latestBySource.clear()
        }
    }

    private fun selected(nowElapsedMs: Long): NavigationState {
        val link = latestBySource[NavigationSource.AMAP_LINK]
        if (link != null && !link.isStale(nowElapsedMs)) {
            return link
        }
        val broadcast = latestBySource[NavigationSource.AMAP_BROADCAST]
        if (broadcast != null && !broadcast.isStale(nowElapsedMs)) {
            return broadcast
        }
        val notification = latestBySource[NavigationSource.NOTIFICATION]
        if (notification != null && !notification.isStale(nowElapsedMs)) {
            return notification
        }
        return link ?: broadcast ?: notification ?: NavigationState()
    }
}
