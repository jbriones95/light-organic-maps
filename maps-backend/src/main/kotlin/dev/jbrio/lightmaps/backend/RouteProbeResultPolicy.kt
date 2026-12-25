package dev.jbrio.lightmaps.backend

/**
 * Decides what a finished route probe may publish and cache. A probe that
 * stopped before reaching the destination must never be reused as a complete
 * turn list for the same route.
 */
internal object RouteProbeResultPolicy {
    fun assembleSteps(
        turnSteps: List<RouteInstruction>,
        destinationTitle: String,
        complete: Boolean,
    ): List<RouteInstruction> {
        if (turnSteps.isEmpty()) return emptyList()
        if (!complete) return turnSteps
        return turnSteps + RouteInstruction(
            title = "Arrive at $destinationTitle",
            detail = "Destination reached",
            maneuver = RouteManeuver.Arrival,
        )
    }

    fun shouldCache(complete: Boolean, steps: List<RouteInstruction>): Boolean =
        complete && steps.isNotEmpty()
}
