package dev.jbrio.lightmaps.backend

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteProbeSamplerTest {
    @Test
    fun `bearing and signed delta wrap around north correctly`() {
        assertEquals(20f, RouteProbeSampler.signedAngleDelta(350f, 10f), 0.001f)
        assertEquals(-20f, RouteProbeSampler.signedAngleDelta(10f, 350f), 0.001f)
        assertEquals(-90f, RouteProbeSampler.signedAngleDelta(0f, 270f), 0.001f)
        val north = RouteProbeSampler.bearingDegrees(RoutePoint(0.0, 0.0), RoutePoint(1.0, 0.0))
        assertEquals(0f, north, 0.5f)
        val east = RouteProbeSampler.bearingDegrees(RoutePoint(0.0, 0.0), RoutePoint(0.0, 1.0))
        assertTrue(east in 89f..91f, "east bearing $east")
    }

    @Test
    fun `straight route only samples the ends and skip straight stretches`() {
        val points = line(0.0, 0.0, 0.0, 0.02, 100)
        val cumulative = RouteProbeSampler.cumulativeDistances(points)
        val indices = RouteProbeSampler.selectProbeIndices(points, cumulative)
        assertEquals(setOf(0, 1, 2, 3, 94, 95, 96, 97, 98, 99), indices.toSet())
    }

    @Test
    fun `right angle turn keeps a before, apex and after sample`() {
        val points = listOf(
            RoutePoint(34.0000, -118.0000),
            RoutePoint(34.0010, -118.0000),
            RoutePoint(34.0020, -118.0000),
            RoutePoint(34.0030, -118.0000),
            RoutePoint(34.0030, -118.0010),
            RoutePoint(34.0030, -118.0020),
            RoutePoint(34.0030, -118.0030),
            RoutePoint(34.0030, -118.0040),
        )
        val indices = RouteProbeSampler.selectProbeIndices(points)
        assertTrue(indices.contains(3), "point before apex: ${indices.toList()}")
        assertTrue(indices.contains(4), "apex itself: ${indices.toList()}")
        assertTrue(indices.contains(5), "point after apex: ${indices.toList()}")
    }

    @Test
    fun `multiple turns along a curvy road each keep their neighbourhood`() {
        val points = mutableListOf(RoutePoint(0.0, 0.0))
        var lat = 0.0
        var lon = 0.0
        // Three separate right-angle turns with long straights between them.
        repeat(40) { lat += 0.0001; points += RoutePoint(lat, lon) }        // 1..40
        repeat(40) { lon += 0.0001; points += RoutePoint(lat, lon) }        // 41..80 (turn apex 40)
        repeat(40) { lat -= 0.0001; points += RoutePoint(lat, lon) }        // 81..120 (turn apex 80)
        repeat(40) { lon += 0.0001; points += RoutePoint(lat, lon) }        // 121..160 (turn apex 120)
        val indices = RouteProbeSampler.selectProbeIndices(points)
        val selected = indices.toSet()
        for (apex in listOf(40, 80, 120)) {
            assertTrue(selected.containsAll(listOf(apex - 1, apex, apex + 1)), "turn at $apex: ${indices.toList()}")
        }
        assertTrue(indices.size < 50, "long straights must not be sampled: ${indices.size} samples")
    }

    @Test
    fun `long gentle bend is thinned instead of sampling every point`() {
        // 60 points on a constant-radius 120-degree arc (about 10 m spacing).
        val radius = 0.0009 // degrees
        val points = (0..60).map { step ->
            val angle = step * (2.0 * PI / 3.0) / 60.0
            RoutePoint(34.0 + radius * sin(angle), -118.0 + radius * cos(angle) - radius)
        }
        val indices = RouteProbeSampler.selectProbeIndices(points)
        val selected = indices.toSet()
        assertTrue(indices.size <= 16, "gentle curve should be thinned: ${indices.size} -> ${indices.toList()}")
        assertTrue(selected.any { it in 1..10 }, "bend start should be bracketed: ${indices.toList()}")
        assertTrue(selected.any { it in 20..40 }, "bend apex should be sampled: ${indices.toList()}")
        assertTrue(selected.any { it in 50..59 }, "bend end should be sampled: ${indices.toList()}")
    }

    @Test
    fun `very short routes keep every point`() {
        val points = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.001), RoutePoint(0.0, 0.002))
        assertEquals(listOf(0, 1, 2), RouteProbeSampler.selectProbeIndices(points).toList())
    }

    private fun line(lat: Double, lon: Double, dLat: Double, dLon: Double, count: Int): List<RoutePoint> =
        (0 until count).map { i ->
            val t = i.toDouble() / (count - 1)
            RoutePoint(lat + dLat * t, lon + dLon * t)
        }
}
