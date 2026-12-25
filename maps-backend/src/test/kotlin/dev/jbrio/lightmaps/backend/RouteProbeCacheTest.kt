package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RouteProbeCacheTest {
    private val points = listOf(RoutePoint(34.0, -118.0), RoutePoint(34.01, -118.01))
    private val steps = listOf(RouteInstruction("Turn right", "in 100 m", RouteManeuver.Right))

    @Test
    fun `key changes with profile, destination and geometry`() {
        val cache = RouteProbeCache()
        val base = cache.key(RouteProfile.Car, "Home", points)
        assertEquals(base, cache.key(RouteProfile.Car, "Home", points))
        assertEquals(base.pointCount, 2)
        val changed = setOf(
            cache.key(RouteProfile.Walk, "Home", points),
            cache.key(RouteProfile.Car, "Work", points),
            cache.key(RouteProfile.Car, "Home", points + RoutePoint(34.02, -118.02)),
            cache.key(RouteProfile.Car, "Home", listOf(RoutePoint(34.01, -118.01), RoutePoint(34.0, -118.0))),
        )
        assertEquals(4, changed.size)
        assertEquals(false, base in changed)
    }

    @Test
    fun `put and get store steps and clear when the bound is reached`() {
        val cache = RouteProbeCache(maxEntries = 2)
        val first = cache.key(RouteProfile.Car, "Home", points)
        val second = cache.key(RouteProfile.Car, "Work", points)
        val third = cache.key(RouteProfile.Car, "Park", points)
        cache.put(null, steps)
        cache.put(first, emptyList())
        assertNull(cache.get(first))
        cache.put(first, steps)
        cache.put(second, steps)
        assertEquals(steps, cache.get(first))
        assertEquals(steps, cache.get(second))
        cache.put(third, steps)
        assertNull(cache.get(first))
        assertEquals(steps, cache.get(third))
    }
}
