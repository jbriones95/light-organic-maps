package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CarCommandControllerTest {
    private class FakeHost(private var state: MapsSnapshot) : CarCommandHost {
        var snapshotUpdates = 0
        val calls = mutableListOf<String>()
        var selectedResultIndex = -1
        var routed: Triple<LightPlace, RouteProfile, Boolean>? = null
        var zoomed: Triple<Double, Double, Int>? = null

        override fun snapshot(): MapsSnapshot = state
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            state = transform(state)
            snapshotUpdates++
        }
        override fun startCarProjection() { calls += "project_start" }
        override fun stopCarProjection() { calls += "project_stop" }
        override fun handleCarSelectResult(index: Int) { selectedResultIndex = index }
        override fun startNavigation(): Boolean {
            calls += "start_navigation"
            return true
        }
        override fun stopNavigation() { calls += "stop_navigation" }
        override fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) {
            routed = Triple(destination, profile, autoStart)
        }
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) { zoomed = Triple(lat, lon, zoom) }
    }

    private val place = LightPlace("a", "Alpha", lat = 1.0, lon = 2.0, distanceMeters = 10.0)
    private val other = LightPlace("b", "Beta", lat = 3.0, lon = 4.0, distanceMeters = 20.0)

    @Test
    fun `unsupported commands are ignored`() {
        val host = FakeHost(MapsSnapshot(backendReady = true))
        CarCommandController(host) {}.handle("play_file")
        assertEquals(emptyList(), host.calls)
        assertNull(host.routed)
    }

    @Test
    fun `projection and result commands route directly`() {
        val host = FakeHost(MapsSnapshot(backendReady = true))
        val controller = CarCommandController(host)
        controller.handle(CarProtocolCommands.PROJECT_START)
        controller.handle(CarProtocolCommands.PROJECT_STOP)
        controller.handle(CarProtocolCommands.SELECT_RESULT, itemIndex = 2)
        assertEquals(listOf("project_start", "project_stop"), host.calls)
        assertEquals(2, host.selectedResultIndex)
    }

    @Test
    fun `planned ready route starts navigation and navigating pause stops it`() {
        val ready = MapsSnapshot(
            backendReady = true,
            route = RouteState.Planning(place, RouteProfile.Car, PlanningPhase.Ready),
        )
        val host = FakeHost(ready)
        val controller = CarCommandController(host)
        controller.handle(CarProtocolCommands.PLAY)
        assertEquals(listOf("start_navigation"), host.calls)

        val navigating = ready.copy(route = RouteState.Navigating(place, RouteProfile.Car))
        host.updateSnapshot { navigating }
        controller.handle(CarProtocolCommands.PAUSE)
        assertEquals(listOf("start_navigation", "stop_navigation"), host.calls)
    }

    @Test
    fun `cycle recent selects the next place and plans with the saved profile`() {
        val host = FakeHost(
            MapsSnapshot(
                backendReady = true,
                myPosition = LatLon(1.0, 2.0),
                recents = listOf(place, other),
                selectedPlace = place,
                travelProfile = RouteProfile.Walk,
            ),
        )
        CarCommandController(host).handle(CarProtocolCommands.NEXT)
        assertEquals(other, host.snapshot().selectedPlace)
        assertEquals(Triple(other, RouteProfile.Walk, false), host.routed)
        assertEquals(Triple(3.0, 4.0, 15), host.zoomed)
    }
}
