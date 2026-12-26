package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CarMapProjectorStatsTest {
    @Test
    fun `counts frames bytes cadence and viewport`() {
        var now = 1_000L
        val stats = CarMapProjectorStats { now }
        stats.start()
        stats.viewport(0.03f, 0.43f, 0.97f, 0.84f)
        stats.observed()
        stats.encoded(96_000)
        stats.published()
        now = 3_000L
        stats.observed()
        stats.unchanged()
        stats.paced()
        stats.inactive()
        stats.idlePause()

        val metrics = stats.snapshot()
        assertEquals(2L, metrics.observedFrames)
        assertEquals(1L, metrics.publishedFrames)
        assertEquals(1L, metrics.encodedFrames)
        assertEquals(1L, metrics.unchangedFrames)
        assertEquals(1L, metrics.pacedFrames)
        assertEquals(1L, metrics.inactiveFrames)
        assertEquals(96_000L, metrics.encodedBytes)
        assertEquals(96_000, metrics.averageFrameBytes)
        assertEquals(96_000, metrics.maxFrameBytes)
        assertEquals(1L, metrics.idlePauses)
        assertEquals(2_000L, metrics.activeMs)
        assertEquals(0.5, metrics.encodedFps, 1e-9)
        assertEquals(0.5, metrics.publishedFps, 1e-9)
        val summary = metrics.summary()
        assertTrue(summary.contains("observed=2"))
        assertTrue(summary.contains("bytes=96000"))
        assertTrue(summary.contains("avg=96000"))
        assertTrue(summary.contains("encodedFps=0.50"))
        assertTrue(summary.contains("viewport=0.030,0.430,0.970,0.840"))

        stats.stop()
        now = 5_000L
        assertEquals(2_000L, stats.snapshot().activeMs)
    }

    @Test
    fun `starting a new run resets all counters`() {
        var now = 100L
        val stats = CarMapProjectorStats { now }
        stats.start()
        stats.observed()
        stats.encoded(12_000)
        stats.published()
        stats.stop()

        now = 1_000L
        stats.start()
        val fresh = stats.snapshot()
        assertEquals(0L, fresh.observedFrames)
        assertEquals(0L, fresh.publishedFrames)
        assertEquals(0L, fresh.encodedFrames)
        assertEquals(0L, fresh.encodedBytes)
        assertEquals(0, fresh.averageFrameBytes)
        assertEquals(0L, fresh.activeMs)
        assertEquals("unset", fresh.viewport)
    }
}
