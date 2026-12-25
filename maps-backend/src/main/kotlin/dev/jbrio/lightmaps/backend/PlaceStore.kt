package dev.jbrio.lightmaps.backend

/**
 * Owns Favorites and Recents plus their persistence. Storage is injected as
 * read/write callbacks so the store can be exercised without Android prefs.
 */
internal class PlaceStore(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
    private val maxRecents: Int = DEFAULT_MAX_RECENTS,
    private val maxFavorites: Int = DEFAULT_MAX_FAVORITES,
) {
    private val recents = ArrayList<LightPlace>()
    private val favorites = ArrayList<LightPlace>()

    fun load() {
        recents.clear()
        recents.addAll(PlaceCodec.decode(read(KEY_RECENTS), maxRecents))
        favorites.clear()
        favorites.addAll(PlaceCodec.decode(read(KEY_FAVORITES), maxFavorites))
    }

    fun recents(): List<LightPlace> = recents.toList()

    fun favorites(): List<LightPlace> = favorites.toList()

    fun clearRecents(): List<LightPlace> {
        recents.clear()
        write(KEY_RECENTS, PlaceCodec.encode(recents))
        return emptyList()
    }

    /** Returns the updated favorites, or null when [place] is not worth saving. */
    fun toggleFavorite(place: LightPlace, fallbackId: String): List<LightPlace>? {
        if (!PlaceCollections.canPin(place)) return null
        val updated = PlaceCollections.withFavorite(favorites, place, fallbackId, maxFavorites)
        replace(favorites, updated)
        write(KEY_FAVORITES, PlaceCodec.encode(favorites))
        return updated
    }

    fun remember(place: LightPlace, fallbackId: String): List<LightPlace> {
        val updated = PlaceCollections.withRecent(recents, place, fallbackId, maxRecents)
        replace(recents, updated)
        write(KEY_RECENTS, PlaceCodec.encode(recents))
        return updated
    }

    private fun replace(target: MutableList<LightPlace>, updated: List<LightPlace>) {
        target.clear()
        target.addAll(updated)
    }

    companion object {
        const val KEY_RECENTS = "recents"
        const val KEY_FAVORITES = "favorites"
        const val DEFAULT_MAX_RECENTS = 8
        const val DEFAULT_MAX_FAVORITES = 20
    }
}
