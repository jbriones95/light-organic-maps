package dev.jbrio.lightmaps.backend

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One route geometry point used by the hidden guidance probe. */
internal data class RoutePoint(val lat: Double, val lon: Double)

/**
 * Chooses which route points the native step probe has to visit.
 *
 * The probe runs a simulated drive through the native router and reads the
 * guidance after every injected point. Every point costs one main-thread
 * round trip, so straight stretches are skipped and each bend only keeps the
 * few samples needed to bracket it (a point before, around the apex, and after).
 */
internal object RouteProbeSampler {
    const val CURVATURE_DEG = 5.0
    const val WINDOW_METERS = 100.0
    const val WINDOW_TURN_DEG = 10.0

    fun cumulativeDistances(points: List<RoutePoint>): DoubleArray {
        val cumulative = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cumulative[i] = cumulative[i - 1] + haversineMeters(points[i - 1], points[i])
        }
        return cumulative
    }

    fun bearingDegrees(from: RoutePoint, to: RoutePoint): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    fun signedAngleDelta(from: Float, to: Float): Float {
        var delta = to - from
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        return delta
    }

    fun haversineMeters(from: RoutePoint, to: RoutePoint): Double {
        val r = 6_371_000.0
        val phi1 = Math.toRadians(from.lat)
        val phi2 = Math.toRadians(to.lat)
        val dPhi = Math.toRadians(to.lat - from.lat)
        val dLambda = Math.toRadians(to.lon - from.lon)
        val a = sin(dPhi / 2) * sin(dPhi / 2) + cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun selectProbeIndices(points: List<RoutePoint>, cumulative: DoubleArray = cumulativeDistances(points)): IntArray {
        val n = points.size
        if (n <= 4) return IntArray(n) { it }
        val selected = BooleanArray(n)
        for (i in 0 until minOf(4, n)) selected[i] = true
        for (i in maxOf(0, n - 6) until n) selected[i] = true

        val local = DoubleArray(n)
        val window = DoubleArray(n)
        for (i in 1 until n - 1) {
            val bearingIn = bearingDegrees(points[i - 1], points[i])
            val bearingOut = bearingDegrees(points[i], points[i + 1])
            local[i] = abs(signedAngleDelta(bearingIn, bearingOut)).toDouble()
            var before = i - 1
            while (before > 0 && cumulative[i] - cumulative[before] < WINDOW_METERS) before--
            var after = i + 1
            while (after < n - 1 && cumulative[after] - cumulative[i] < WINDOW_METERS) after++
            if (before < i && after > i) {
                window[i] = abs(
                    signedAngleDelta(
                        bearingDegrees(points[before], points[i]),
                        bearingDegrees(points[i], points[after]),
                    ),
                ).toDouble()
            }
        }

        // Sharp bends: keep the apex and one point on either side of it.
        for (i in 1 until n - 1) {
            if (local[i] >= CURVATURE_DEG) {
                selected[i - 1] = true
                selected[i] = true
                selected[i + 1] = true
            }
        }

        // Gentle curves: the 100 m window flags a long run of points around
        // every bend. Keep only the run's bracketing edges, the strongest
        // window bend, and the midpoint, plus sharp apexes selected above.
        var i = 1
        while (i < n - 1) {
            if (window[i] < WINDOW_TURN_DEG) {
                i++
                continue
            }
            val start = i
            while (i < n - 1 && window[i] >= WINDOW_TURN_DEG) i++
            val end = i - 1
            selected[start - 1] = true
            selected[start] = true
            selected[end] = true
            selected[end + 1] = true
            if (end - start >= 4) {
                var apex = start
                for (x in start..end) {
                    if (window[x] > window[apex]) apex = x
                }
                selected[apex] = true
                selected[(start + end) / 2] = true
            }
        }

        val indices = ArrayList<Int>(n)
        for (index in 0 until n) {
            if (selected[index]) indices += index
        }
        return indices.toIntArray()
    }
}
