package dev.jbrio.lightmaps.backend

import java.util.Base64

/**
 * Versioned local storage for favorite and recent places.
 *
 * Version 1 starts with a `v1` header followed by one Base64-encoded place per
 * line. Unversioned lines from earlier builds still decode, and the next save
 * upgrades them to the current header.
 */
internal object PlaceCodec {
    const val CURRENT_VERSION = 1
    private const val HEADER = "v1"
    private const val FIELD_COUNT = 6
    private val base64Encoder = Base64.getEncoder()
    private val base64Decoder = Base64.getDecoder()

    fun encode(places: List<LightPlace>): String = buildString {
        append(HEADER)
        for (place in places) {
            append('\n')
            append(encodePlace(place))
        }
    }

    fun decode(raw: String?, limit: Int): List<LightPlace> {
        if (raw.isNullOrBlank() || limit <= 0) return emptyList()
        val lines = raw.lineSequence().filter { it.isNotBlank() }.iterator()
        if (!lines.hasNext()) return emptyList()
        val first = lines.next().trim()
        val versioned = isVersionHeader(first)
        if (versioned && first != HEADER) return emptyList()
        val places = ArrayList<LightPlace>()
        if (!versioned) {
            decodePlace(first)?.let { places += it }
        }
        while (places.size < limit && lines.hasNext()) {
            decodePlace(lines.next())?.let { places += it }
        }
        return places
    }

    private fun isVersionHeader(line: String): Boolean =
        line.length > 1 && line[0] == 'v' && line.substring(1).all { it.isDigit() }

    private fun encodePlace(place: LightPlace): String =
        listOf(place.title, place.subtitle, place.address, place.lat.toString(), place.lon.toString(), place.id)
            .joinToString("|") { value ->
                base64Encoder.encodeToString(value.toByteArray(Charsets.UTF_8))
            }

    private fun decodePlace(line: String): LightPlace? {
        val fields = line.split("|")
        if (fields.size < FIELD_COUNT) return null
        val values = Array(FIELD_COUNT) { index ->
            val bytes = runCatching { base64Decoder.decode(fields[index]) }.getOrNull() ?: return null
            String(bytes, Charsets.UTF_8)
        }
        val lat = values[3].toDoubleOrNull() ?: return null
        val lon = values[4].toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        return LightPlace(
            id = values[5],
            title = values[0],
            subtitle = values[1],
            address = values[2],
            lat = lat,
            lon = lon,
        )
    }
}
