package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CarMapPacingTest {
    @Test
    fun `navigation uses navigation frame pacing`() {
        assertEquals(
            CarMapPacing.NAVIGATION_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = true, fastUntilMs = 0L, followUntilMs = 0L),
        )
        assertEquals(
            CarMapPacing.NAVIGATION_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = true, fastUntilMs = 10_500L, followUntilMs = 12_000L),
        )
    }

    @Test
    fun `gesture pulse runs above live follow cadence`() {
        assertEquals(
            CarMapPacing.GESTURE_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = false, fastUntilMs = 10_500L, followUntilMs = 12_000L),
        )
        assertEquals(
            CarMapPacing.FOLLOW_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = false, fastUntilMs = 9_000L, followUntilMs = 12_000L),
        )
    }

    @Test
    fun `idle projection drops to keep alive pacing after pulses expire`() {
        assertEquals(
            CarMapPacing.IDLE_INTERVAL_MS,
            CarMapPacing.intervalMs(nowMs = 10_000L, navigating = false, fastUntilMs = 9_999L, followUntilMs = 9_500L),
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
        assertEquals(13_000L, CarMapPacing.extendFollowUntil(now, followUntilMs = 0L, durationMs = 3_000L))
        assertEquals(13_000L, CarMapPacing.extendFollowUntil(now, followUntilMs = 13_000L, durationMs = 3_000L))
    }

    @Test
    fun `idle pause waits for the grace period and never applies while navigating`() {
        // Last activity at 4_000 ms + 5_000 ms grace = 9_000 ms.
        assertEquals(9_000L, CarMapPacing.idlePauseAtMs(fastUntilMs = 2_000L, followUntilMs = 4_000L))
        assertFalse(CarMapPacing.shouldPauseForIdle(nowMs = 8_999L, navigating = false, fastUntilMs = 2_000L, followUntilMs = 4_000L))
        assertTrue(CarMapPacing.shouldPauseForIdle(nowMs = 9_000L, navigating = false, fastUntilMs = 2_000L, followUntilMs = 4_000L))
        // The follow deadline extends the pause further than the gesture pulse.
        assertEquals(12_000L, CarMapPacing.idlePauseAtMs(fastUntilMs = 5_000L, followUntilMs = 7_000L))
        assertFalse(CarMapPacing.shouldPauseForIdle(nowMs = 11_999L, navigating = false, fastUntilMs = 5_000L, followUntilMs = 7_000L))
        assertTrue(CarMapPacing.shouldPauseForIdle(nowMs = 12_000L, navigating = false, fastUntilMs = 5_000L, followUntilMs = 7_000L))
        assertFalse(CarMapPacing.shouldPauseForIdle(nowMs = 60_000L, navigating = true, fastUntilMs = 2_000L, followUntilMs = 4_000L))
    }
}
