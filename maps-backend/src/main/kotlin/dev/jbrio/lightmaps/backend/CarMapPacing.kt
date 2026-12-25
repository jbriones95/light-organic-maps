package dev.jbrio.lightmaps.backend

/**
 * Frame pacing for Light Car's projected map. With the projector's 10 fps
 * display refresh this gives 5 fps guidance and gesture bursts, ~3.3 fps while
 * following live movement, then 1 fps keep-alive before the idle pause.
 */
internal object CarMapPacing {
    const val GESTURE_INTERVAL_MS = 160L
    const val NAVIGATION_INTERVAL_MS = 200L
    const val FOLLOW_INTERVAL_MS = 250L
    const val IDLE_INTERVAL_MS = 1_000L
    const val PULSE_MS = 1_500L
    const val STARTUP_PULSE_MS = 2_000L
    const val FOLLOW_HOLD_MS = 3_000L
    const val IDLE_PAUSE_GRACE_MS = 5_000L

    fun intervalMs(
        nowMs: Long,
        navigating: Boolean,
        fastUntilMs: Long,
        followUntilMs: Long = 0L,
    ): Long = when {
        navigating -> NAVIGATION_INTERVAL_MS
        nowMs < fastUntilMs -> GESTURE_INTERVAL_MS
        nowMs < followUntilMs -> FOLLOW_INTERVAL_MS
        else -> IDLE_INTERVAL_MS
    }

    fun extendFastUntil(
        nowMs: Long,
        fastUntilMs: Long,
        durationMs: Long = PULSE_MS,
    ): Long = maxOf(fastUntilMs, nowMs + durationMs)

    fun extendFollowUntil(
        nowMs: Long,
        followUntilMs: Long,
        durationMs: Long = FOLLOW_HOLD_MS,
    ): Long = maxOf(followUntilMs, nowMs + durationMs)

    /** Time at which a visible, idle projection may pause its renderer. */
    fun idlePauseAtMs(
        fastUntilMs: Long,
        followUntilMs: Long,
        graceMs: Long = IDLE_PAUSE_GRACE_MS,
    ): Long = maxOf(fastUntilMs, followUntilMs) + graceMs

    /** Whether a visible, non-navigating projection has been idle long enough to pause rendering. */
    fun shouldPauseForIdle(
        nowMs: Long,
        navigating: Boolean,
        fastUntilMs: Long,
        followUntilMs: Long,
        graceMs: Long = IDLE_PAUSE_GRACE_MS,
    ): Boolean = !navigating && nowMs >= idlePauseAtMs(fastUntilMs, followUntilMs, graceMs)
}
