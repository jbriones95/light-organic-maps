package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaceCollectionsTest {
    private val home = LightPlace(id = "home", title = "Home", lat = 34.0, lon = -118.0)
    private val work = LightPlace(id = "work", title = "Work", lat = 34.1, lon = -118.1)
    private val park = LightPlace(id = "park", title = "Park", lat = 34.2, lon = -118.2)

    @Test
    fun `favorite toggle pins at top, removes on second toggle and trims`() {
        val added = PlaceCollections.withFavorite(emptyList(), home, fallbackId = "fallback", limit = 2)
        assertEquals(listOf(home), added)
        val addedTop = PlaceCollections.withFavorite(added, work, fallbackId = "fallback", limit = 2)
        assertEquals(listOf(work, home), addedTop)
        val trimmed = PlaceCollections.withFavorite(addedTop, park, fallbackId = "fallback", limit = 2)
        assertEquals(listOf(park, work), trimmed)
        val removed = PlaceCollections.withFavorite(trimmed, work, fallbackId = "fallback", limit = 2)
        assertEquals(listOf(park), removed)
    }

    @Test
    fun `favorite matches by title and coordinates and fills a missing id`() {
        val unnamedId = home.copy(id = "")
        val added = PlaceCollections.withFavorite(emptyList(), unnamedId, fallbackId = "34.00000,-118.00000", limit = 5)
        assertEquals(listOf(home.copy(id = "34.00000,-118.00000")), added)
        val sameSpot = LightPlace(id = "other", title = "HOME", lat = 34.0, lon = -118.0)
        val removed = PlaceCollections.withFavorite(added, sameSpot, fallbackId = "unused", limit = 5)
        assertEquals(emptyList(), removed)
    }

    @Test
    fun `recent moves to top without duplicates and respects limit`() {
        val recent = PlaceCollections.withRecent(listOf(home, work), home, fallbackId = "unused", limit = 2)
        assertEquals(listOf(home, work), recent)
        val added = PlaceCollections.withRecent(recent, park, fallbackId = "unused", limit = 2)
        assertEquals(listOf(park, home), added)
        assertEquals(emptyList(), PlaceCollections.withRecent(listOf(home), park, fallbackId = "unused", limit = 0))
    }

    @Test
    fun `recent selection cycles, wraps and starts at the expected end`() {
        val recents = listOf(home, work, park)
        assertEquals(home, PlaceCollections.nextRecent(null, recents, delta = 1))
        assertEquals(park, PlaceCollections.nextRecent(null, recents, delta = -1))
        assertEquals(work, PlaceCollections.nextRecent(home, recents, delta = 1))
        assertEquals(park, PlaceCollections.nextRecent(home, recents, delta = -1))
        assertEquals(home, PlaceCollections.nextRecent(park, recents, delta = 1))
        assertNull(PlaceCollections.nextRecent(home, emptyList(), delta = 1))
    }
}
