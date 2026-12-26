package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class MapsStateSplitTest {
    private val place = LightPlace(
        id = "home",
        title = "Home",
        subtitle = "Address",
        address = "1 Example Street",
        lat = 10.0,
        lon = 20.0,
    )

    private fun fullSnapshot(): MapsSnapshot = MapsSnapshot(
        backendReady = true,
        backendError = null,
        rendererReady = true,
        componentReady = true,
        myPosition = LatLon(10.0, 20.0),
        locationActive = true,
        selectedPlace = place,
        search = SearchState.Results("cafe", listOf(SearchHit(place, 0)), complete = true),
        route = RouteState.Planning(place, RouteProfile.Car, PlanningPhase.Ready),
        sheet = Sheet.Recents,
        recents = listOf(place),
        offline = OfflineState(downloaded = listOf(OfflineRegion("us", "USA")), query = "us"),
        notice = "Ready",
        mapTone = MapTone.Clear,
        voiceGuidanceEnabled = false,
        initialViewApplied = true,
        travelProfile = RouteProfile.Walk,
        speedMps = 12f,
        speedLimitMps = 25f,
        carProjectionActive = true,
        carProjectionError = "Projected map did not start",
        favorites = listOf(place),
    )

    @Test
    fun `narrow snapshots carry their own fields`() {
        val snapshot = fullSnapshot()
        assertEquals(LocationSnapshot(LatLon(10.0, 20.0), true, 12f, 25f), snapshot.toLocationSnapshot())
        assertEquals(LocationStatus(hasPosition = true, active = true), snapshot.toLocationStatus())
        assertEquals(
            NavigationSnapshot(snapshot.route, place, initialViewApplied = true),
            snapshot.toNavigationSnapshot(),
        )
        assertEquals(PlacesSnapshot(listOf(place), listOf(place)), snapshot.toPlacesSnapshot())
        assertEquals(
            ProjectionSnapshot(
                backendReady = true,
                backendError = null,
                rendererReady = true,
                componentReady = true,
                carProjectionActive = true,
            ),
            snapshot.toProjectionSnapshot(),
        )
        assertEquals(
            SettingsSnapshot(MapTone.Clear, voiceGuidanceEnabled = false, travelProfile = RouteProfile.Walk),
            snapshot.toSettingsSnapshot(),
        )
    }

    @Test
    fun `location updates only change location slices`() {
        val before = fullSnapshot()
        val after = before.copy(
            myPosition = LatLon(11.0, 21.0),
            locationActive = true,
            speedMps = 18f,
            speedLimitMps = 30f,
        )
        assertNotEquals(before.toLocationSnapshot(), after.toLocationSnapshot())
        assertEquals(before.toLocationStatus(), after.toLocationStatus())
        assertEquals(before.toNavigationSnapshot(), after.toNavigationSnapshot())
        assertEquals(before.toPlacesSnapshot(), after.toPlacesSnapshot())
        assertEquals(before.toProjectionSnapshot(), after.toProjectionSnapshot())
        assertEquals(before.toSettingsSnapshot(), after.toSettingsSnapshot())
        assertEquals(before.search, after.search)
        assertEquals(before.offline, after.offline)
        assertEquals(before.notice, after.notice)

        val fixAppeared = after.copy(myPosition = LatLon(12.0, 22.0))
        assertEquals(LocationStatus(hasPosition = true, active = true), fixAppeared.toLocationStatus())
        val fixLost = after.copy(myPosition = null)
        assertNotEquals(fixAppeared.toLocationStatus(), fixLost.toLocationStatus())
    }

    @Test
    fun `route guidance updates leave static slices untouched`() {
        val before = fullSnapshot()
        val navigating = RouteState.Navigating(destination = place, profile = RouteProfile.Car)
        val after = before.copy(
            route = navigating,
            notice = "Turn left",
        )
        assertNotEquals(before.toNavigationSnapshot(), after.toNavigationSnapshot())
        assertEquals(before.toLocationSnapshot(), after.toLocationSnapshot())
        assertEquals(before.toLocationStatus(), after.toLocationStatus())
        assertEquals(before.toPlacesSnapshot(), after.toPlacesSnapshot())
        assertEquals(before.toProjectionSnapshot(), after.toProjectionSnapshot())
        assertEquals(before.toSettingsSnapshot(), after.toSettingsSnapshot())
        assertEquals(before.search, after.search)
        assertEquals(before.offline, after.offline)
    }

    @Test
    fun `preference and projection changes stay in their slices`() {
        val before = fullSnapshot()
        val changed = before.copy(
            mapTone = MapTone.Dark,
            voiceGuidanceEnabled = true,
            travelProfile = RouteProfile.Bicycle,
            carProjectionActive = false,
            rendererReady = false,
        )
        assertNotEquals(before.toSettingsSnapshot(), changed.toSettingsSnapshot())
        assertNotEquals(before.toProjectionSnapshot(), changed.toProjectionSnapshot())
        assertEquals(before.toLocationSnapshot(), changed.toLocationSnapshot())
        assertEquals(before.toNavigationSnapshot(), changed.toNavigationSnapshot())
        assertEquals(before.toPlacesSnapshot(), changed.toPlacesSnapshot())
    }

    @Test
    fun `projection errors stay out of phone state slices`() {
        val before = fullSnapshot().copy(carProjectionError = null)
        val failed = before.copy(carProjectionError = "Projected map did not start")
        assertEquals(before.toLocationSnapshot(), failed.toLocationSnapshot())
        assertEquals(before.toLocationStatus(), failed.toLocationStatus())
        assertEquals(before.toNavigationSnapshot(), failed.toNavigationSnapshot())
        assertEquals(before.toPlacesSnapshot(), failed.toPlacesSnapshot())
        assertEquals(before.toProjectionSnapshot(), failed.toProjectionSnapshot())
        assertEquals(before.toSettingsSnapshot(), failed.toSettingsSnapshot())
    }
}
