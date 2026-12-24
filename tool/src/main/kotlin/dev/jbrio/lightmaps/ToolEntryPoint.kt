package dev.jbrio.lightmaps

import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.sdk.LightSdkApplication
import com.thelightphone.sdk.car.LightCarAppRegistry
import com.thelightphone.sdk.shared.LightServerData
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import kotlinx.coroutines.flow.StateFlow

@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    init {
        // Runs synchronously when the process starts, before Light Car can bind
        // the exported navigation endpoint, even without the Activity open.
        LightCarAppRegistry.register(MapsCarApp)
    }

    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) {
        OrganicMapsBackend.initialize(LightSdkApplication.appContext)
    }
}
