package dev.jbrio.lightmaps.backend

import android.content.Context
import android.util.Log
import app.organicmaps.sdk.downloader.CountryItem
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.search.MapSearchListener
import app.organicmaps.sdk.search.SearchEngine
import java.util.Locale

/** Backend services the offline-region controller needs. */
internal interface OfflineRegionHost {
    fun appContext(): Context?
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun refreshNavigationInfo()
}

/**
 * Owns downloaded-region listings, offline region search and map-download
 * progress. Download callbacks arrive on the main thread like the rest of the
 * backend.
 */
internal class OfflineRegionController(private val host: OfflineRegionHost) {
    private var regionTimestamp = 0L
    private var storageSlot = -1

    val mapSearchListener = MapSearchListener { results, timestamp, isLast ->
        if (timestamp == regionTimestamp) {
            val options = results.map { result ->
                val item = CountryItem.fill(result.countryId())
                optionFor(result.countryId(), result.matchedString(), item)
            }
            host.updateSnapshot { snapshot ->
                snapshot.copy(
                    offline = snapshot.offline.copy(
                        matches = options,
                        searching = !isLast,
                        searched = isLast,
                    ),
                )
            }
        }
    }

    private val storageCallback = object : MapManager.StorageCallback {
        override fun onStatusChanged(data: MutableList<MapManager.StorageCallbackData>) {
            refreshAll()
            host.refreshNavigationInfo()
        }

        override fun onProgress(countryId: String, progress: MapManager.Progress) {
            host.updateSnapshot { snapshot ->
                val matches = snapshot.offline.matches.map { option ->
                    if (option.id == countryId) {
                        val downloaded = progress.downloadedBytes
                        val total = progress.totalBytes
                        option.copy(
                            downloadedBytes = downloaded,
                            totalBytes = total,
                            progress = if (total > 0) (downloaded * 95.0 / total).toFloat().coerceIn(0f, 95f) else option.progress,
                            status = if (option.status == CountryItem.STATUS_ENQUEUED ||
                                option.status == CountryItem.STATUS_DOWNLOADABLE ||
                                option.status == CountryItem.STATUS_UNKNOWN
                            ) {
                                CountryItem.STATUS_PROGRESS
                            } else {
                                option.status
                            },
                        )
                    } else option
                }
                snapshot.copy(offline = snapshot.offline.copy(matches = matches))
            }
        }
    }

    fun subscribeToStorage() {
        if (storageSlot < 0) storageSlot = MapManager.nativeSubscribe(storageCallback)
    }

    fun refreshAll() {
        refreshDownloadedRegions()
        refreshRegionMatches()
    }

    fun searchRegions(query: String) {
        val text = query.trim()
        if (text.isEmpty()) {
            host.updateSnapshot {
                it.copy(offline = it.offline.copy(query = "", matches = emptyList(), searching = false, searched = false))
            }
            return
        }
        val appContext = host.appContext() ?: return
        if (!host.snapshot().backendReady) {
            host.updateSnapshot { it.copy(notice = "Maps are still loading") }
            return
        }
        regionTimestamp = nextTimestamp(regionTimestamp)
        host.updateSnapshot {
            it.copy(
                offline = it.offline.copy(query = text, matches = emptyList(), searching = true, searched = false),
            )
        }
        SearchEngine.searchMaps(appContext, text, regionTimestamp)
    }

    fun clearRegionSearch() {
        regionTimestamp = 0L
        host.updateSnapshot {
            it.copy(offline = it.offline.copy(query = "", matches = emptyList(), searching = false, searched = false))
        }
    }

    fun downloadRegion(regionId: String) {
        if (regionId.isBlank()) return
        runCatching { MapManager.startDownload(regionId) }
            .onFailure { Log.w(TAG, "Could not start map download: ${it.message}") }
        host.updateSnapshot { snapshot ->
            val matches = snapshot.offline.matches.map {
                if (it.id == regionId && it.status == CountryItem.STATUS_DOWNLOADABLE) {
                    it.copy(status = CountryItem.STATUS_ENQUEUED)
                } else it
            }
            snapshot.copy(offline = snapshot.offline.copy(matches = matches))
        }
        refreshRegionMatches()
    }

    fun downloadMissingMaps() {
        val route = host.snapshot().route as? RouteState.Planning ?: return
        if (route.missingMaps.isEmpty()) return
        val options = route.missingMaps.map { id ->
            val item = runCatching { CountryItem.fill(id) }.getOrNull()
            RegionOption(
                id = id,
                name = item?.name?.takeIf { it.isNotBlank() } ?: regionName(id),
                status = CountryItem.STATUS_ENQUEUED,
                sizeBytes = item?.size ?: 0L,
            )
        }
        host.updateSnapshot {
            it.copy(
                offline = it.offline.copy(
                    query = "Needed for this route",
                    matches = options,
                    searching = false,
                    searched = true,
                ),
            )
        }
        runCatching { MapManager.startDownload(route.missingMaps.toTypedArray(), false) }
            .onFailure { Log.w(TAG, "Could not download missing maps: ${it.message}") }
    }

    fun cancelRegionDownload(regionId: String) {
        runCatching { MapManager.cancel(regionId) }
        refreshAll()
    }

    private fun refreshDownloadedRegions() {
        if (!host.snapshot().backendReady) return
        val items = mutableListOf<CountryItem>()
        runCatching { MapManager.nativeListItems(null, 0.0, 0.0, false, true, items) }
            .onFailure { Log.w(TAG, "Could not read downloaded maps: ${it.message}"); return }
        val regions = items
            .filter { it.id.isNotBlank() && it.status != CountryItem.STATUS_UNKNOWN }
            .map { item ->
                OfflineRegion(
                    id = item.id,
                    name = item.name.ifBlank { item.id },
                    sizeBytes = if (item.size > 0) item.size else item.downloadSize,
                    status = item.status,
                    progress = if (item.status == CountryItem.STATUS_PROGRESS) item.progress else if (item.status == CountryItem.STATUS_DONE || item.status == CountryItem.STATUS_UPDATABLE) 100f else 0f,
                )
            }
            .sortedBy { it.name.lowercase(Locale.getDefault()) }
        host.updateSnapshot { snapshot ->
            if (snapshot.offline.downloaded == regions) snapshot else snapshot.copy(offline = snapshot.offline.copy(downloaded = regions))
        }
    }

    private fun refreshRegionMatches() {
        val ids = host.snapshot().offline.matches.map { it.id }
        if (ids.isEmpty()) return
        val updated = host.snapshot().offline.matches.map { option ->
            val item = runCatching { CountryItem.fill(option.id) }.getOrNull() ?: return@map option
            optionFor(option.id, option.name, item)
        }
        host.updateSnapshot { it.copy(offline = it.offline.copy(matches = updated)) }
    }

    private fun optionFor(id: String, matchedName: String, item: CountryItem): RegionOption {
        val current = host.snapshot().offline.matches.firstOrNull { it.id == id }
        val total = maxOf(item.downloadSize, current?.totalBytes ?: 0L)
        val downloaded = if (current != null && current.status == item.status) {
            maxOf(item.downloadedBytes, current.downloadedBytes)
        } else item.downloadedBytes
        return RegionOption(
            id = id,
            name = item.name.ifBlank { matchedName.ifBlank { id } },
            status = item.status,
            progress = when (item.status) {
                CountryItem.STATUS_DONE, CountryItem.STATUS_UPDATABLE -> 100f
                CountryItem.STATUS_PROGRESS -> if (total > 0) (downloaded * 95.0 / total).toFloat().coerceIn(0f, 95f) else item.progress
                else -> 0f
            },
            sizeBytes = maxOf(item.size, item.downloadSize),
            downloadedBytes = downloaded,
            totalBytes = total,
        )
    }

    private fun regionName(id: String): String = runCatching {
        CountryItem.fill(id).name.takeIf { it.isNotBlank() } ?: id
    }.getOrDefault(id)

    private fun nextTimestamp(previous: Long): Long {
        val candidate = System.nanoTime()
        return if (candidate > previous) candidate else previous + 1
    }

    private companion object {
        const val TAG = "LightMaps"
    }
}
