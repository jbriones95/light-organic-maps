package dev.jbrio.lightmaps.backend

import app.organicmaps.sdk.util.Distance
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MapsModelsTest {
    private val place = LightPlace(
        id = "sfo",
        title = "Ferry Building",
        subtitle = "Market hall",
        address = "1 Ferry Building, San Francisco",
        lat = 37.7955,
        lon = -122.3937,
    )

    private val snapshot = MapsSnapshot(
        backendReady = true,
        myPosition = LatLon(37.7749, -122.4194),
        selectedPlace = place,
    )

    @Test
    fun `distance uses feet below a thousand and miles above`() {
        assertEquals("330 ft", formatDistanceMeters(100.0, imperial = true))
        assertEquals("0.6 mi", formatDistanceMeters(1000.0, imperial = true))
        assertEquals("12 mi", formatDistanceMeters(19312.0, imperial = true))
    }

    @Test
    fun `distance uses meters below a kilometre and kilometres above`() {
        assertEquals("100 m", formatDistanceMeters(100.0, imperial = false))
        assertEquals("1 km", formatDistanceMeters(1000.0, imperial = false))
        assertEquals("3.5 km", formatDistanceMeters(3500.0, imperial = false))
    }

    @Test
    fun `directions summary matches the Light Directions tool layout`() {
        assertEquals("4 mins / 986 m", formatDirectionsSummary(RouteSummary(986.0, 220), imperial = false))
        assertEquals("12 mins / 1.0 km", formatDirectionsSummary(RouteSummary(1000.0, 12 * 60), imperial = false))
        assertEquals("1 h 5 mins / 3.5 km", formatDirectionsSummary(RouteSummary(3500.0, 65 * 60), imperial = false))
        assertEquals("1 min / 330 ft", formatDirectionsSummary(RouteSummary(100.0, 45), imperial = true))
        assertEquals("3 mins / 0.6 mi", formatDirectionsSummary(RouteSummary(1000.0, 180), imperial = true))
    }

    @Test
    fun `native formatted distances convert back to metres in their display units`() {
        fun d(value: Double, units: Distance.Units) =
            Distance(value, "", units.ordinal.toByte())

        assertEquals(100.0, distanceToMeters(d(100.0, Distance.Units.Meters))!!, 1e-9)
        assertEquals(1500.0, distanceToMeters(d(1.5, Distance.Units.Kilometers))!!, 1e-9)
        assertTrue(abs(distanceToMeters(d(330.0, Distance.Units.Feet))!! - 100.584) < 1e-6)
        assertTrue(abs(distanceToMeters(d(38.5, Distance.Units.Miles))!! - 61959.744) < 1e-6)
        assertEquals(null, distanceToMeters(null))
        assertEquals(null, distanceToMeters(d(-1.0, Distance.Units.Meters)))
    }

    @Test
    fun `miles from native guidance are not rendered as feet`() {
        val miles = Distance(38.5, "38.5", Distance.Units.Miles.ordinal.toByte())
        val summary = RouteSummary(distanceToMeters(miles)!!, 42 * 60)
        assertEquals("42 mins / 38.5 mi", formatDirectionsSummary(summary, imperial = true))
    }

    @Test
    fun `route profile cycles through all profiles`() {
        assertEquals(RouteProfile.Transit, RouteProfile.Car.next())
        assertEquals(RouteProfile.Walk, RouteProfile.Transit.next())
        assertEquals(RouteProfile.Bicycle, RouteProfile.Walk.next())
        assertEquals(RouteProfile.Car, RouteProfile.Bicycle.next())
    }

    @Test
    fun `transit distances and leg headings are readable`() {
        assertEquals("250 m", formatTransitDistance("250", "m"))
        assertEquals("1.2 km", formatTransitDistance("1.2 ", " km"))
        assertEquals(1200.0, parseTransitDistanceMeters("1.2", "km")!!, 1e-9)
        assertEquals(1609.344, parseTransitDistanceMeters("1", "mi")!!, 1e-9)
        assertEquals(null, parseTransitDistanceMeters("x", "m"))
        assertEquals("Walk", TransitLeg(TransitLegMode.Walk).title)
        assertEquals("Bus 720", TransitLeg(TransitLegMode.Bus, line = "720").title)
        assertEquals("Subway", TransitLeg(TransitLegMode.Subway).title)
    }

    @Test
    fun `place details are separate lines with a compact text form`() {
        assertEquals(listOf("Market hall", "1 Ferry Building, San Francisco"), place.detailLines)
        assertEquals("Market hall, 1 Ferry Building, San Francisco", place.detailText)
        assertTrue(LightPlace("x", "Cafe", "Cafe", "", 1.0, 2.0).detailLines.isEmpty())
        assertTrue(LightPlace("x", "Park", "", "", 1.0, 2.0).detailLines.isEmpty())
    }

    @Test
    fun `toggle starts a ready route`() {
        val ready = snapshot.copy(
            route = RouteState.Planning(
                destination = place,
                profile = RouteProfile.Car,
                phase = PlanningPhase.Ready,
                summary = RouteSummary(3500.0, 720),
            ),
        )
        assertEquals(CarAction.StartNavigation, planCarAction(ready, CarProtocolCommands.TOGGLE))
        assertEquals(CarAction.StartNavigation, planCarAction(ready, CarProtocolCommands.PLAY))
        assertEquals(CarAction.None, planCarAction(ready, CarProtocolCommands.PAUSE))
    }

    @Test
    fun `car toggle does not start turn-by-turn guidance for transit`() {
        val transit = snapshot.copy(
            route = RouteState.Planning(
                destination = place,
                profile = RouteProfile.Transit,
                phase = PlanningPhase.Ready,
                summary = RouteSummary(3500.0, 720),
            ),
        )
        assertEquals(CarAction.None, planCarAction(transit, CarProtocolCommands.TOGGLE))
    }

    @Test
    fun `toggle stops an active navigation and pause also stops`() {
        val navigating = snapshot.copy(route = RouteState.Navigating(place, RouteProfile.Car))
        assertEquals(CarAction.StopNavigation, planCarAction(navigating, CarProtocolCommands.TOGGLE))
        assertEquals(CarAction.StopNavigation, planCarAction(navigating, CarProtocolCommands.PAUSE))
        assertEquals(CarAction.None, planCarAction(navigating, CarProtocolCommands.PLAY))
        assertEquals(CarAction.None, planCarAction(navigating, CarProtocolCommands.NEXT))
        assertEquals(CarAction.None, planCarAction(navigating, CarProtocolCommands.PREVIOUS))
    }

    @Test
    fun `toggle with a selected place needs a location and plans a route`() {
        assertEquals(CarAction.PlanSelected(place), planCarAction(snapshot, CarProtocolCommands.TOGGLE))
        val noFix = snapshot.copy(myPosition = null)
        assertEquals(CarAction.None, planCarAction(noFix, CarProtocolCommands.TOGGLE))
    }

    @Test
    fun `toggle without a selection starts with the most recent place`() {
        val idle = snapshot.copy(selectedPlace = null, recents = listOf(place))
        assertEquals(CarAction.CycleRecent(1), planCarAction(idle, CarProtocolCommands.TOGGLE))
        val noFix = idle.copy(myPosition = null)
        assertEquals(CarAction.None, planCarAction(noFix, CarProtocolCommands.TOGGLE))
    }

    @Test
    fun `next and previous cycle recents when not navigating`() {
        val idle = snapshot.copy(selectedPlace = null, recents = listOf(place))
        assertEquals(CarAction.CycleRecent(1), planCarAction(idle, CarProtocolCommands.NEXT))
        assertEquals(CarAction.CycleRecent(-1), planCarAction(idle, CarProtocolCommands.PREVIOUS))
        assertEquals(CarAction.None, planCarAction(idle.copy(recents = emptyList()), CarProtocolCommands.NEXT))
    }

    @Test
    fun `nothing happens before the backend is ready or after it fails`() {
        assertEquals(CarAction.None, planCarAction(snapshot.copy(backendReady = false), CarProtocolCommands.TOGGLE))
        assertEquals(CarAction.None, planCarAction(snapshot.copy(backendError = "boom"), CarProtocolCommands.TOGGLE))
        assertEquals(CarAction.None, planCarAction(snapshot, "unknown-command"))
    }

    @Test
    fun `backend error is not overwritten by place state`() {
        val failed = MapsSnapshot(backendReady = true, backendError = "no storage", selectedPlace = place)
        assertTrue(failed.backendError != null)
        assertIs<CarAction.None>(planCarAction(failed, CarProtocolCommands.NEXT))
    }

    @Test
    fun `supported command set covers all navigation endpoint commands`() {
        assertEquals(
            setOf(
                "toggle",
                "play",
                "pause",
                "next",
                "previous",
                "select_result",
                "project_start",
                "project_stop",
            ),
            CarProtocolCommands.supported,
        )
    }
}
