package dev.jbrio.lightmaps.backend

/** Pure list operations for Favorites and Recents. */
internal object PlaceCollections {
    fun canPin(place: LightPlace): Boolean =
        place.title.isNotBlank() || place.address.isNotBlank() || place.hasCoordinates

    fun withFavorite(
        favorites: List<LightPlace>,
        place: LightPlace,
        fallbackId: String,
        limit: Int,
    ): List<LightPlace> {
        val normalized = normalize(place, fallbackId)
        val existing = favorites.indexOfFirst { it.samePlaceAs(normalized) }
        if (existing >= 0) {
            return favorites.toMutableList().also { it.removeAt(existing) }
        }
        if (limit <= 0) return emptyList()
        return (listOf(normalized) + favorites).take(limit)
    }

    fun withRecent(
        recents: List<LightPlace>,
        place: LightPlace,
        fallbackId: String,
        limit: Int,
    ): List<LightPlace> {
        if (limit <= 0) return emptyList()
        val normalized = normalize(place, fallbackId)
        return (listOf(normalized) + recents.filterNot { it.samePlaceAs(normalized) }).take(limit)
    }

    fun nextRecent(current: LightPlace?, recents: List<LightPlace>, delta: Int): LightPlace? {
        if (recents.isEmpty()) return null
        val index = current?.let { place -> recents.indexOfFirst { it.samePlaceAs(place) } } ?: -1
        val nextIndex = if (index < 0) {
            if (delta >= 0) 0 else recents.lastIndex
        } else {
            ((index + delta) % recents.size + recents.size) % recents.size
        }
        return recents[nextIndex]
    }

    private fun normalize(place: LightPlace, fallbackId: String): LightPlace =
        if (place.id.isBlank()) place.copy(id = fallbackId) else place
}
