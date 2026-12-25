package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaceStoreTest {
    private val storage = mutableMapOf<String, String>()
    private val store = PlaceStore(
        read = { storage[it] },
        write = { key, value -> storage[key] = value },
        maxRecents = 2,
        maxFavorites = 2,
    )
    private val home = LightPlace(id = "home", title = "Home", lat = 34.0, lon = -118.0)
    private val work = LightPlace(id = "work", title = "Work", lat = 34.1, lon = -118.1)
    private val park = LightPlace(id = "park", title = "Park", lat = 34.2, lon = -118.2)

    @Test
    fun `favorites and recents survive a reload`() {
        store.toggleFavorite(home, fallbackId = "unused")
        store.remember(home, fallbackId = "unused")
        store.remember(work, fallbackId = "unused")
        val reloaded = PlaceStore(
            read = { storage[it] },
            write = { key, value -> storage[key] = value },
            maxRecents = 2,
            maxFavorites = 2,
        )
        reloaded.load()
        assertEquals(listOf(home), reloaded.favorites())
        assertEquals(listOf(work, home), reloaded.recents())
    }

    @Test
    fun `clearRecents leaves favorites and storage untouched`() {
        store.toggleFavorite(home, fallbackId = "unused")
        store.remember(work, fallbackId = "unused")
        val cleared = store.clearRecents()
        assertTrue(cleared.isEmpty())
        assertTrue(store.recents().isEmpty())
        assertEquals(listOf(home), store.favorites())
        assertTrue(storage.getValue(PlaceStore.KEY_RECENTS).startsWith("v1"))
    }

    @Test
    fun `limits trim old entries and invalid favorites are ignored`() {
        store.toggleFavorite(home, fallbackId = "unused")
        store.toggleFavorite(work, fallbackId = "unused")
        assertEquals(listOf(park, work), store.toggleFavorite(park, fallbackId = "unused"))

        store.remember(home, fallbackId = "unused")
        store.remember(work, fallbackId = "unused")
        assertEquals(listOf(park, work), store.remember(park, fallbackId = "unused"))

        val empty = LightPlace(id = "", title = "", address = "", lat = 0.0, lon = 0.0)
        assertNull(store.toggleFavorite(empty, fallbackId = "unused"))
    }

    @Test
    fun `legacy storage is upgraded on the next write`() {
        val legacy = listOf(home.title, home.subtitle, home.address, home.lat.toString(), home.lon.toString(), home.id)
            .joinToString("|") { value ->
                java.util.Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            }
        storage[PlaceStore.KEY_FAVORITES] = legacy
        store.load()
        assertEquals(listOf(home), store.favorites())
        store.toggleFavorite(work, fallbackId = "unused")
        assertTrue(storage.getValue(PlaceStore.KEY_FAVORITES).startsWith("v1\n"))
    }
}
