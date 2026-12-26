package dev.jbrio.lightmaps

import dev.jbrio.lightmaps.backend.LatLon
import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.MapsSnapshot
import dev.jbrio.lightmaps.backend.PlanningPhase
import dev.jbrio.lightmaps.backend.RouteInstruction
import dev.jbrio.lightmaps.backend.RouteManeuver
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.RouteSummary
import dev.jbrio.lightmaps.backend.SearchHit
import dev.jbrio.lightmaps.backend.SearchState
import dev.jbrio.lightmaps.backend.TransitLeg
import dev.jbrio.lightmaps.backend.TransitLegMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MapsCarAppTest {
    private val place = LightPlace(
        id = "ferry",
        title = "Ferry Building",
        subtitle = "Market hall",
        address = "1 Ferry Building",
        lat = 37.7955,
        lon = -122.3937,
    )

    @Test
    fun `starting backend reports not ready with a status`() {
        val car = MapsSnapshot().toCarState(imperial = false)
        assertFalse(car.ready)
        assertEquals("Starting maps…", car.status)
        assertEquals("MAPS", car.title)
    }

    @Test
    fun `backend error is surfaced as an error`() {
        val car = MapsSnapshot(backendError = "storage unavailable").toCarState(imperial = false)
        assertFalse(car.ready)
        assertEquals("Maps unavailable", car.status)
        assertEquals("storage unavailable", car.error)
    }

    @Test
    fun `projected map failure is surfaced to light car`() {
        val car = MapsSnapshot(
            backendReady = true,
            rendererReady = true,
            carProjectionError = "The projected map did not start rendering",
        ).toCarState(imperial = false)
        assertTrue(car.ready)
        assertEquals("Ready offline", car.status)
        assertEquals("The projected map did not start rendering", car.error)
    }

    @Test
    fun `idle ready state suggests picking a destination`() {
        val car = MapsSnapshot(backendReady = true, rendererReady = true).toCarState(imperial = false)
        assertTrue(car.ready)
        assertEquals("Ready offline", car.status)
        assertEquals("MAPS", car.title)
        assertEquals("Pick a destination on your phone", car.subtitle)
        assertFalse(car.playing)
    }

    @Test
    fun `idle state uses the most recent destination`() {
        val car = MapsSnapshot(backendReady = true, rendererReady = true, recents = listOf(place)).toCarState(imperial = false)
        assertEquals("Recent: Ferry Building", car.subtitle)
    }

    @Test
    fun `without a renderer the car asks for the phone to start guidance`() {
        val selected = MapsSnapshot(backendReady = true, selectedPlace = place).toCarState(imperial = false)
        assertEquals("Place selected", selected.status)
        assertEquals("Open Maps on your phone to route", selected.subtitle)
        val readyRoute = MapsSnapshot(
            backendReady = true,
            route = RouteState.Planning(
                destination = place,
                profile = RouteProfile.Car,
                phase = PlanningPhase.Ready,
                summary = RouteSummary(3500.0, 720),
            ),
        ).toCarState(imperial = false)
        assertEquals("Route ready", readyRoute.status)
        assertEquals("Open Maps on your phone, then press Start", readyRoute.subtitle)
    }

    @Test
    fun `map frames and projected address results are exposed to light car`() {
        val other = LightPlace("market", "Market Street", "Street", "San Francisco", 37.79, -122.40)
        val jpeg = byteArrayOf(1, 2, 3, 4)
        val car = MapsSnapshot(
            backendReady = true,
            search = SearchState.Results(
                query = "Market",
                hits = listOf(SearchHit(place, 0), SearchHit(other, 1)),
                complete = true,
            ),
            speedMps = 12.5f,
            speedLimitMps = 13.4f,
        ).toCarState(
            imperial = false,
            carMapImage = jpeg,
            carMapRevision = 7,
            carMapMime = "image/jpeg",
        )
        assertEquals("Search results", car.status)
        assertEquals("“Market”", car.title)
        assertEquals("2 places", car.subtitle)
        assertEquals(listOf("ferry", "market"), car.itemIds)
        assertEquals(listOf("Ferry Building", "Market Street"), car.itemTitles)
        assertEquals(listOf("Market hall, 1 Ferry Building", "Street, San Francisco"), car.itemSubtitles)
        assertEquals(7, car.mapRevision)
        assertEquals("image/jpeg", car.mapMime)
        assertEquals(12.5f, car.speedMps)
        assertEquals(13.4f, car.speedLimitMps)
        assertTrue(car.mapImage!!.contentEquals(jpeg))
    }

    @Test
    fun `projected search shows searching and empty states`() {
        val searching = MapsSnapshot(backendReady = true, search = SearchState.Searching("Ferry")).toCarState(imperial = false)
        assertEquals("Searching", searching.status)
        assertEquals("“Ferry”", searching.title)
        assertTrue(searching.itemTitles.isEmpty())
        val empty = MapsSnapshot(
            backendReady = true,
            search = SearchState.Results("Nowhere", emptyList(), complete = true),
        ).toCarState(imperial = false)
        assertEquals("No places found", empty.status)
        assertEquals("Try another address", empty.subtitle)
    }

    @Test
    fun `selected place is shown as the title`() {
        val car = MapsSnapshot(backendReady = true, rendererReady = true, selectedPlace = place).toCarState(imperial = false)
        assertEquals("Place selected", car.status)
        assertEquals("Ferry Building", car.title)
        assertEquals("Market hall, 1 Ferry Building", car.subtitle)
    }

    @Test
    fun `ready route advertises route ready and summary in album`() {
        val car = MapsSnapshot(
            backendReady = true,
            rendererReady = true,
            route = RouteState.Planning(
                destination = place,
                profile = RouteProfile.Car,
                phase = PlanningPhase.Ready,
                summary = RouteSummary(3500.0, 720),
            ),
        ).toCarState(imperial = false)
        assertTrue(car.ready)
        assertEquals("Route ready", car.status)
        assertEquals("Ferry Building", car.title)
        assertEquals("Press Start to navigate", car.subtitle)
        assertEquals("12 mins / 3.5 km", car.album)
        assertFalse(car.playing)
    }

    @Test
    fun `transit route is ready to view on the phone without starting navigation`() {
        val car = MapsSnapshot(
            backendReady = true,
            rendererReady = true,
            route = RouteState.Planning(
                destination = place,
                profile = RouteProfile.Transit,
                phase = PlanningPhase.Ready,
                summary = RouteSummary(3500.0, 720),
                transitLegs = listOf(TransitLeg(TransitLegMode.Bus, line = "720")),
            ),
        ).toCarState(imperial = false)
        assertEquals("Transit route", car.status)
        assertEquals("Ferry Building", car.title)
        assertEquals("View transit steps on your phone", car.subtitle)
        assertEquals("12 mins / 3.5 km", car.album)
        assertFalse(car.playing)
    }

    @Test
    fun `planning route exposes progress`() {
        val car = MapsSnapshot(
            backendReady = true,
            route = RouteState.Planning(place, RouteProfile.Walk, PlanningPhase.Building, progress = 42),
        ).toCarState(imperial = false)
        assertEquals("Planning route", car.status)
        assertEquals("Finding a walk route (42%)", car.subtitle)
    }

    @Test
    fun `missing maps route explains what to do`() {
        val car = MapsSnapshot(
            backendReady = true,
            route = RouteState.Planning(
                place,
                RouteProfile.Car,
                PlanningPhase.NeedsMaps,
                message = "Download the map for California",
                missingMaps = listOf("California"),
            ),
        ).toCarState(imperial = false)
        assertEquals("Maps needed", car.status)
        assertEquals("Download the map for California", car.subtitle)
    }

    @Test
    fun `navigating route puts the next turn first and summary in the album`() {
        val car = MapsSnapshot(
            backendReady = true,
            route = RouteState.Navigating(
                destination = place,
                profile = RouteProfile.Car,
                instruction = RouteInstruction("Turn left onto Right Fork Road", "in 200 m", RouteManeuver.Left),
                summary = RouteSummary(3500.0, 720),
            ),
        ).toCarState(imperial = false)
        assertTrue(car.ready)
        assertEquals("Navigating", car.status)
        assertEquals("Turn left onto Right Fork Road", car.title)
        assertEquals("in 200 m", car.subtitle)
        assertEquals("12 mins / 3.5 km", car.album)
        assertEquals("left", car.maneuver)
        assertTrue(car.playing)
    }

    @Test
    fun `navigating with only destination still has a usable title`() {
        val car = MapsSnapshot(
            backendReady = true,
            route = RouteState.Navigating(
                destination = place,
                profile = RouteProfile.Walk,
                instruction = null,
                summary = null,
            ),
        ).toCarState(imperial = false)
        assertEquals("To Ferry Building", car.title)
        assertEquals("", car.subtitle)
        assertEquals("", car.album)
        assertTrue(car.playing)
    }

    @Test
    fun `arrival drops the duplicate destination line`() {
        val car = MapsSnapshot(
            backendReady = true,
            route = RouteState.Navigating(
                destination = place,
                profile = RouteProfile.Car,
                instruction = RouteInstruction("You have arrived", "Destination reached"),
                summary = RouteSummary(12.0, 60),
            ),
        ).toCarState(imperial = false)
        assertEquals("You have arrived", car.title)
        assertEquals("Destination reached", car.subtitle)
    }
}
