package dev.jbrio.lightmaps.backend

internal data class ProbeCacheKey(
    val profile: RouteProfile,
    val destination: String,
    val pointCount: Int,
    val geometryHash: Long,
)

/** Small bounded cache of completed turn lists keyed by route geometry. */
internal class RouteProbeCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val entries = HashMap<ProbeCacheKey, List<RouteInstruction>>()

    fun key(profile: RouteProfile, destination: String, points: List<RoutePoint>): ProbeCacheKey {
        var hash = 1_125_899_906_842_597L
        for (point in points) {
            hash = 31L * hash + point.lat.toRawBits()
            hash = 31L * hash + point.lon.toRawBits()
        }
        return ProbeCacheKey(profile, destination, points.size, hash)
    }

    fun get(key: ProbeCacheKey): List<RouteInstruction>? = entries[key]

    fun put(key: ProbeCacheKey?, steps: List<RouteInstruction>) {
        if (key == null || steps.isEmpty()) return
        if (entries.size >= maxEntries) entries.clear()
        entries[key] = steps
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 8
    }
}
