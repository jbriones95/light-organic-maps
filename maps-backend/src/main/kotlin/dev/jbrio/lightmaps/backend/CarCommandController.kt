package dev.jbrio.lightmaps.backend

import android.util.Log

/** Backend actions that Light Car protocol commands can trigger. */
internal interface CarCommandHost {
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun startCarProjection()
    fun stopCarProjection()
    fun handleCarSelectResult(index: Int)
    fun startNavigation(): Boolean
    fun stopNavigation()
    fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean)
    fun zoomTo(lat: Double, lon: Double, zoom: Int)
}

/** Applies Light Car commands through the pure [planCarAction] mapping. */
internal class CarCommandController(
    private val host: CarCommandHost,
    private val warn: (String) -> Unit = { message -> Log.w(TAG, message) },
) {
    fun handle(command: String, itemIndex: Int = -1) {
        if (command !in CarProtocolCommands.supported) {
            warn("Ignoring unsupported Light Car command: ${command.take(48)}")
            return
        }
        when (command) {
            CarProtocolCommands.PROJECT_START -> {
                host.startCarProjection()
                return
            }
            CarProtocolCommands.PROJECT_STOP -> {
                host.stopCarProjection()
                return
            }
            CarProtocolCommands.SELECT_RESULT -> {
                host.handleCarSelectResult(itemIndex)
                return
            }
        }
        when (val action = planCarAction(host.snapshot(), command)) {
            CarAction.None -> Unit
            CarAction.StartNavigation -> host.startNavigation()
            CarAction.StopNavigation -> host.stopNavigation()
            is CarAction.PlanSelected -> host.requestRoute(action.destination, action.profile, autoStart = true)
            is CarAction.CycleRecent -> cycleRecent(action.delta, autoStart = false)
        }
    }

    private fun cycleRecent(delta: Int, autoStart: Boolean) {
        val snapshot = host.snapshot()
        val place = PlaceCollections.nextRecent(snapshot.selectedPlace, snapshot.recents, delta) ?: return
        host.updateSnapshot {
            it.copy(selectedPlace = place, sheet = Sheet.None, search = SearchState.Idle, notice = null)
        }
        host.zoomTo(place.lat, place.lon, 15)
        if (host.snapshot().myPosition != null) {
            host.requestRoute(place, host.snapshot().travelProfile, autoStart)
        }
    }

    private companion object {
        const val TAG = "LightMaps"
    }
}
