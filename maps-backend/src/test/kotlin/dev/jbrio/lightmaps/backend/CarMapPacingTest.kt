package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals

class CarMapPacingTest {
    @Test
    fun `navigation uses active frame pacing`() {
        assertEquals(
            CarMapPacing.ACTIVE_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = true, fastUntilMs = 0L),
        )
    }

    @Test
    fun `idle projection drops to keep alive pacing after pulse expires`() {
        assertEquals(
            CarMapPacing.ACTIVE_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = false, fastUntilMs = 10_500L),
        )
        assertEquals(
            CarMapPacing.IDLE_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_500L, navigating = false, fastUntilMs = 10_500L),
        )
    }

    @Test
    fun `pulse extends the later deadline but never shortens it`() {
        val now = 10_000L
        val extended = CarMapPacing.extendFastUntil(now, fastUntilMs = 0L, durationMs = 1_500L)
        assertEquals(11_500L, extended)
        assertEquals(
            12_000L,
            CarMapPacing.extendFastUntil(now, fastUntilMs = 12_000L, durationMs = 1_500L),
        )
        assertEquals(
            now + 300L,
            CarMapPacing.extendFastUntil(now, fastUntilMs = 10_100L, durationMs = 300L),
        )
    }
}
