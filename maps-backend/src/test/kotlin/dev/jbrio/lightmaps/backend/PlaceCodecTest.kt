package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaceCodecTest {
    private val home = LightPlace(
        id = "home",
        title = "Home | 123 Main St",
        subtitle = "Address\nside note",
        address = "123 Main St, Santa Monica",
        lat = 34.0195,
        lon = -118.4912,
    )
    private val cafe = LightPlace(
        id = "cafe",
        title = "Café ☕",
        subtitle = "",
        address = "",
        lat = 34.02,
        lon = -118.49,
    )

    @Test
    fun `encode adds the current version header and round trips arbitrary text`() {
        val encoded = PlaceCodec.encode(listOf(home, cafe))
        assertTrue(encoded.startsWith("v1\n"))
        assertEquals(listOf(home, cafe), PlaceCodec.decode(encoded, limit = 10))
    }

    @Test
    fun `decode respects limit`() {
        val encoded = PlaceCodec.encode(listOf(home, cafe))
        assertEquals(listOf(home), PlaceCodec.decode(encoded, limit = 1))
        assertTrue(PlaceCodec.decode(encoded, limit = 0).isEmpty())
    }

    @Test
    fun `legacy unversioned lines still decode`() {
        fun legacyLine(place: LightPlace): String =
            listOf(place.title, place.subtitle, place.address, place.lat.toString(), place.lon.toString(), place.id)
                .joinToString("|") { value ->
                    java.util.Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
                }

        val encoded = "${legacyLine(home)}\n${legacyLine(home.copy(title = "Work", id = "work"))}"
        assertEquals(
            listOf(home, home.copy(title = "Work", id = "work")),
            PlaceCodec.decode(encoded, limit = 5),
        )
    }

    @Test
    fun `corrupt lines are skipped and unknown versions are rejected`() {
        val encoded = PlaceCodec.encode(listOf(home))
        val damaged = encoded + "\nnot-a-place\n"
        assertEquals(listOf(home), PlaceCodec.decode(damaged, limit = 5))
        assertTrue(PlaceCodec.decode("v2\n${encoded.substringAfter('\n')}", limit = 5).isEmpty())
        assertTrue(PlaceCodec.decode(null, limit = 5).isEmpty())
    }

    @Test
    fun `canPin rejects empty places`() {
        val empty = LightPlace(id = "", title = "", subtitle = "", address = "", lat = 0.0, lon = 0.0)
        assertFalse(PlaceCollections.canPin(empty))
        assertTrue(PlaceCollections.canPin(home))
        assertTrue(PlaceCollections.canPin(empty.copy(title = "Park")))
    }
}
