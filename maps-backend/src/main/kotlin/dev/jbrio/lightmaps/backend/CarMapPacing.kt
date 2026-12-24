package dev.jbrio.lightmaps.backend

/**
 * Frame pacing for Light Car's projected map. Active navigation and recent
 * map interactions encode at the full frame rate; an idle projected map drops
 * to a keep-alive frame rate so it stops burning CPU while parked or static.
 */
internal object CarMapPacing {
    const val ACTIVE_INTERVAL_MS = 160L
    const val IDLE_INTERVAL_MS = 1_000L
    const val PULSE_MS = 1_500L
    const val STARTUP_PULSE_MS = 2_000L

    fun intervalMs(nowMs: Long, navigating: Boolean, fastUntilMs: Long): Long =
        if (navigating || nowMs < fastUntilMs) ACTIVE_INTERVAL_MS else IDLE_INTERVAL_MS

    fun extendFastUntil(
        nowMs: Long,
        fastUntilMs: Long,
        durationMs: Long = PULSE_MS,
    ): Long = maxOf(fastUntilMs, nowMs + durationMs)
}
