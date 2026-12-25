package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteProbeResultPolicyTest {
    private val turn = RouteInstruction(
        title = "Turn right onto Main Street",
        detail = "in 120 m",
        maneuver = RouteManeuver.Right,
    )
    private val arrival = RouteInstruction(
        title = "Arrive at Home",
        detail = "Destination reached",
        maneuver = RouteManeuver.Arrival,
    )

    @Test
    fun `complete probe gets arrival step and may be cached`() {
        val steps = RouteProbeResultPolicy.assembleSteps(listOf(turn), "Home", complete = true)
        assertEquals(listOf(turn, arrival), steps)
        assertTrue(RouteProbeResultPolicy.shouldCache(complete = true, steps = steps))
    }

    @Test
    fun `empty complete probe is not cached`() {
        val steps = RouteProbeResultPolicy.assembleSteps(emptyList(), "Home", complete = true)
        assertTrue(steps.isEmpty())
        assertFalse(RouteProbeResultPolicy.shouldCache(complete = true, steps = steps))
    }

    @Test
    fun `incomplete probe keeps observed turns without arrival and is never cached`() {
        val steps = RouteProbeResultPolicy.assembleSteps(listOf(turn), "Home", complete = false)
        assertEquals(listOf(turn), steps)
        assertFalse(RouteProbeResultPolicy.shouldCache(complete = false, steps = steps))
    }

    @Test
    fun `empty incomplete probe is not cached`() {
        val steps = RouteProbeResultPolicy.assembleSteps(emptyList(), "Home", complete = false)
        assertTrue(steps.isEmpty())
        assertFalse(RouteProbeResultPolicy.shouldCache(complete = false, steps = steps))
    }
}
