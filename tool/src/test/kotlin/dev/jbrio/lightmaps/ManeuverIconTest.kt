package dev.jbrio.lightmaps

import com.thelightphone.sdk.ui.LightIcons
import dev.jbrio.lightmaps.backend.RouteInstruction
import dev.jbrio.lightmaps.backend.RouteManeuver
import kotlin.test.Test
import kotlin.test.assertSame

class ManeuverIconTest {
    @Test
    fun `structured maneuver wins over a conflicting street name`() {
        assertSame(
            LightIcons.DIRECTIONS_LEFT,
            instructionIcon(RouteInstruction("Turn left onto Right Fork Road", "", RouteManeuver.Left)),
        )
        assertSame(
            LightIcons.DIRECTIONS_RIGHT,
            instructionIcon(RouteInstruction("Turn right onto Left Court", "", RouteManeuver.Right)),
        )
        assertSame(
            LightIcons.DIRECTIONS_SLIGHT_LEFT,
            instructionIcon(RouteInstruction("Keep left onto Right Highway", "", RouteManeuver.SlightLeft)),
        )
        assertSame(
            LightIcons.DIRECTIONS_U_TURN_RIGHT,
            instructionIcon(RouteInstruction("Make a U-turn", "", RouteManeuver.UTurnRight)),
        )
        assertSame(
            LightIcons.DIRECTIONS_ARRIVAL,
            instructionIcon(RouteInstruction("You have arrived", "", RouteManeuver.Arrival)),
        )
    }

    @Test
    fun `restored routes without a maneuver still use the instruction text`() {
        assertSame(LightIcons.DIRECTIONS_LEFT, instructionIcon(RouteInstruction("Turn left onto Main Street")))
        assertSame(LightIcons.DIRECTIONS_RIGHT, instructionIcon(RouteInstruction("Turn right onto Main Street")))
        assertSame(LightIcons.DIRECTIONS_ROUNDABOUT, instructionIcon(RouteInstruction("Enter the roundabout")))
    }
}
