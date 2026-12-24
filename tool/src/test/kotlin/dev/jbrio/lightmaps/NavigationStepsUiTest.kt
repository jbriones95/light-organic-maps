package dev.jbrio.lightmaps

import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.RouteInstruction
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.TransitLeg
import dev.jbrio.lightmaps.backend.TransitLegMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NavigationStepsUiTest {
    private val place = LightPlace(
        id = "pomona",
        title = "Pomona",
        lat = 34.05538,
        lon = -117.75176,
    )

    private val fullSteps = listOf(
        RouteInstruction("Slight right onto East Sunset Drive North", "in 0.4 mi"),
        RouteInstruction("Turn right onto Ford Street", "in 0.7 mi"),
        RouteInstruction("Slight right onto Ford Street", "in 0.3 mi"),
        RouteInstruction("Turn left onto North Garey Avenue", "in 0.4 mi"),
        RouteInstruction("Arrive at Pomona", "Destination reached"),
    )

    private fun route(current: RouteInstruction, listed: List<RouteInstruction> = fullSteps) =
        RouteState.Navigating(
            destination = place,
            profile = RouteProfile.Car,
            instruction = current,
            steps = listed,
        )

    @Test
    fun `driving page shows the next two steps after the current maneuver`() {
        val upcoming = upcomingNavigationSteps(route(fullSteps[0]), limit = 2)
        assertEquals(listOf(fullSteps[1], fullSteps[2]), upcoming)
    }

    @Test
    fun `upcoming steps advance with the live maneuver`() {
        val upcoming = upcomingNavigationSteps(route(fullSteps[1]), limit = 2)
        assertEquals(listOf(fullSteps[2], fullSteps[3]), upcoming)
    }

    @Test
    fun `arrival leaves no upcoming maneuvers`() {
        val arrived = route(RouteInstruction("You have arrived", "Destination reached"))
        assertTrue(upcomingNavigationSteps(arrived, limit = 2).isEmpty())
    }

    @Test
    fun `navigation steps use the captured full route list when present`() {
        assertEquals(fullSteps, navigationSteps(route(fullSteps[0])))
    }

    @Test
    fun `transit legs show walking and ride details as separate facts`() {
        val walk = TransitLeg(TransitLegMode.Walk, distanceText = "350 m", durationSeconds = 4 * 60)
        assertEquals(listOf("350 m, 4 mins"), transitLegDetailLines(walk))
        val bus = TransitLeg(
            mode = TransitLegMode.Bus,
            line = "720",
            fromStop = "Main St",
            toStop = "5th St",
            durationSeconds = 13 * 60,
            stopCount = 5,
        )
        assertEquals(
            listOf("Board at Main St", "Get off at 5th St", "5 stops, 13 mins"),
            transitLegDetailLines(bus),
        )
        assertEquals("Bus 720", bus.title)
    }
}
