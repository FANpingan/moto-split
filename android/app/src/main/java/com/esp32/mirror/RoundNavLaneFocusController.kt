package com.esp32.mirror

data class RoundNavLaneCard(
    val directions: List<Int> = emptyList(),
    val recommended: Boolean,
    val directionAvailability: List<Boolean> =
        List(directions.size) { true },
    val iconId: Int? = null
) {
    val available: Boolean
        get() = recommended ||
            iconId?.let { it in 15..23 } == true ||
            directionAvailability.any { it }
}

class RoundNavLaneFocusController(
    private val durationMs: Long = DEFAULT_DURATION_MS,
    private val stableChangeMs: Long = STABLE_CHANGE_MS
) {
    var active: Boolean = false
        private set
    var deadlineElapsedMs: Long = 0L
        private set
    var lanes: List<RoundNavLaneCard> = emptyList()
        private set

    private var lastTriggeredSignature: String? = null
    private var lastTriggeredStepKey: String? = null
    private var lastTriggeredRecommendationKey: String? = null
    private var activeStepKey: String? = null
    private var activeRecommendationKey: String? = null
    private var pendingSignature: String? = null
    private var pendingSinceElapsedMs: Long = 0L

    fun update(state: NavigationState, nowElapsedMs: Long): Boolean {
        val candidate = validCandidate(state, nowElapsedMs)
        if (candidate == null) {
            val changed = active || lanes.isNotEmpty()
            active = false
            deadlineElapsedMs = 0L
            lanes = emptyList()
            lastTriggeredSignature = null
            lastTriggeredStepKey = null
            lastTriggeredRecommendationKey = null
            clearPending()
            return changed
        }

        val activeChanged = expireIfNeeded(nowElapsedMs)
        if (!active && shouldTriggerInactive(candidate, nowElapsedMs)) {
            active = true
            deadlineElapsedMs = nowElapsedMs + durationMs
            lanes = candidate.lanes
            rememberTrigger(candidate)
            return true
        }
        if (active &&
            (candidate.stepKey != activeStepKey ||
                candidate.recommendationKey != activeRecommendationKey)
        ) {
            deadlineElapsedMs = nowElapsedMs + durationMs
            lanes = candidate.lanes
            rememberTrigger(candidate)
            clearPending()
            return true
        }
        if (active && laneChangeIsStable(candidate, nowElapsedMs)) {
            deadlineElapsedMs = nowElapsedMs + durationMs
            lanes = candidate.lanes
            rememberTrigger(candidate)
            return true
        }
        if (active && candidate.signature == lastTriggeredSignature) {
            clearPending()
        }
        return activeChanged
    }

    fun expireIfNeeded(nowElapsedMs: Long): Boolean {
        if (!active || nowElapsedMs < deadlineElapsedMs) return false
        active = false
        deadlineElapsedMs = 0L
        lanes = emptyList()
        activeStepKey = null
        activeRecommendationKey = null
        clearPending()
        return true
    }

    fun clear(): Boolean {
        val changed = active || lanes.isNotEmpty()
        active = false
        deadlineElapsedMs = 0L
        lanes = emptyList()
        lastTriggeredSignature = null
        lastTriggeredStepKey = null
        lastTriggeredRecommendationKey = null
        activeStepKey = null
        activeRecommendationKey = null
        clearPending()
        return changed
    }

    fun remainingMs(nowElapsedMs: Long): Long {
        if (!active) return 0L
        return (deadlineElapsedMs - nowElapsedMs).coerceAtLeast(0L)
    }

    private fun validCandidate(
        state: NavigationState,
        nowElapsedMs: Long
    ): Candidate? {
        if (!state.active ||
            state.phase != NavigationPhase.ACTIVE ||
            state.isStale(nowElapsedMs)
        ) {
            return null
        }
        val guidance = state.laneGuidance.firstOrNull() ?: return null
        val laneDirections = guidance.laneDirections.ifEmpty {
            guidance.directions.map { listOf(it) }
        }
        val iconIds = guidance.laneIconIds
        val laneCount = maxOf(laneDirections.size, iconIds.size)
        if (laneCount !in 1..MAX_VISIBLE_LANES) return null
        val normalizedDirections = List(laneCount) { index ->
            val directions = laneDirections.getOrNull(index).orEmpty()
            directions
                .filter { it != NavigationUpdate.DIRECTION_UNKNOWN }
                .distinct()
                .sortedBy(::laneDirectionOrder)
        }
        val normalizedIcons = List(laneCount) { index ->
            iconIds.getOrNull(index)?.takeIf { it in 0..23 }
        }
        if (normalizedIcons.all { it == null } &&
            normalizedDirections.all { it.isEmpty() }
        ) {
            return null
        }

        val recommended = guidance.recommendedIndices
            .filter { it in 0 until laneCount }
            .distinct()
            .sorted()
        val lanePart = normalizedDirections.joinToString("/") {
            it.joinToString(",")
        }
        val signature = buildString {
            append(state.maneuver).append('|')
            append(state.nextRoad).append('|')
            append(normalizedIcons.joinToString(",")).append('|')
            append(lanePart).append('|')
            append(recommended.joinToString(","))
        }
        val stepKey = "${state.maneuver}|${state.nextRoad}"
        val recommendationKey = recommended.joinToString(",")
        return Candidate(
            signature = signature,
            stepKey = stepKey,
            recommendationKey = recommendationKey,
            lanes = normalizedIcons.indices.map { index ->
                val directions = normalizedDirections[index]
                val isRecommended = index in recommended
                RoundNavLaneCard(
                    directions = directions,
                    recommended = isRecommended,
                    directionAvailability = directions.map { direction ->
                        laneDirectionMatchesManeuver(
                            state.maneuver,
                            direction
                        )
                    },
                    iconId = normalizedIcons[index]
                )
            }
        )
    }

    private fun laneDirectionMatchesManeuver(
        maneuver: Int,
        direction: Int
    ): Boolean {
        return when (maneuver) {
            NavigationUpdate.DIRECTION_STRAIGHT ->
                direction == NavigationUpdate.DIRECTION_STRAIGHT
            NavigationUpdate.DIRECTION_LEFT ->
                direction == NavigationUpdate.DIRECTION_LEFT ||
                    direction == NavigationUpdate.DIRECTION_SLIGHT_LEFT
            NavigationUpdate.DIRECTION_SLIGHT_LEFT ->
                direction == NavigationUpdate.DIRECTION_STRAIGHT ||
                    direction == NavigationUpdate.DIRECTION_LEFT ||
                    direction == NavigationUpdate.DIRECTION_SLIGHT_LEFT
            NavigationUpdate.DIRECTION_RIGHT ->
                direction == NavigationUpdate.DIRECTION_RIGHT ||
                    direction == NavigationUpdate.DIRECTION_SLIGHT_RIGHT
            NavigationUpdate.DIRECTION_SLIGHT_RIGHT ->
                direction == NavigationUpdate.DIRECTION_STRAIGHT ||
                    direction == NavigationUpdate.DIRECTION_RIGHT ||
                    direction == NavigationUpdate.DIRECTION_SLIGHT_RIGHT
            NavigationUpdate.DIRECTION_EXIT ->
                direction == NavigationUpdate.DIRECTION_RIGHT ||
                    direction == NavigationUpdate.DIRECTION_SLIGHT_RIGHT ||
                    direction == NavigationUpdate.DIRECTION_EXIT
            NavigationUpdate.DIRECTION_UTURN ->
                direction == NavigationUpdate.DIRECTION_UTURN
            NavigationUpdate.DIRECTION_MERGE ->
                direction == NavigationUpdate.DIRECTION_MERGE ||
                    direction == NavigationUpdate.DIRECTION_STRAIGHT
            NavigationUpdate.DIRECTION_ARRIVE -> true
            NavigationUpdate.DIRECTION_UNKNOWN ->
                direction == NavigationUpdate.DIRECTION_STRAIGHT
            else -> false
        }
    }

    private fun laneDirectionOrder(direction: Int): Int = when (direction) {
        NavigationUpdate.DIRECTION_SLIGHT_LEFT,
        NavigationUpdate.DIRECTION_LEFT -> 0
        NavigationUpdate.DIRECTION_UTURN -> 1
        NavigationUpdate.DIRECTION_STRAIGHT -> 2
        NavigationUpdate.DIRECTION_MERGE -> 3
        NavigationUpdate.DIRECTION_RIGHT,
        NavigationUpdate.DIRECTION_SLIGHT_RIGHT,
        NavigationUpdate.DIRECTION_EXIT -> 4
        else -> 6
    }

    private data class Candidate(
        val signature: String,
        val stepKey: String,
        val recommendationKey: String,
        val lanes: List<RoundNavLaneCard>
    )

    private fun shouldTriggerInactive(
        candidate: Candidate,
        nowElapsedMs: Long
    ): Boolean {
        if (lastTriggeredSignature == null) {
            clearPending()
            return true
        }
        if (candidate.stepKey != lastTriggeredStepKey ||
            candidate.recommendationKey != lastTriggeredRecommendationKey
        ) {
            clearPending()
            return true
        }
        if (candidate.signature == lastTriggeredSignature) {
            clearPending()
            return false
        }
        return laneChangeIsStable(candidate, nowElapsedMs)
    }

    private fun laneChangeIsStable(
        candidate: Candidate,
        nowElapsedMs: Long
    ): Boolean {
        if (candidate.signature == lastTriggeredSignature) {
            clearPending()
            return false
        }
        if (pendingSignature != candidate.signature) {
            pendingSignature = candidate.signature
            pendingSinceElapsedMs = nowElapsedMs
            return false
        }
        return nowElapsedMs - pendingSinceElapsedMs >= stableChangeMs
    }

    private fun rememberTrigger(candidate: Candidate) {
        lastTriggeredSignature = candidate.signature
        lastTriggeredStepKey = candidate.stepKey
        lastTriggeredRecommendationKey = candidate.recommendationKey
        activeStepKey = candidate.stepKey
        activeRecommendationKey = candidate.recommendationKey
        clearPending()
    }

    private fun clearPending() {
        pendingSignature = null
        pendingSinceElapsedMs = 0L
    }

    companion object {
        const val DEFAULT_DURATION_MS = 4_000L
        const val STABLE_CHANGE_MS = 400L
        const val MAX_VISIBLE_LANES = 8
    }
}
