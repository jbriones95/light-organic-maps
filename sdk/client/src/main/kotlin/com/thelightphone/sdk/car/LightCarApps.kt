package com.thelightphone.sdk.car

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import com.thelightphone.sdk.SealedLightContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One installed tool that implements the Light Car app protocol. */
data class LightCarAppInfo(
    val packageName: String,
    val label: String,
    val kind: String,
    val protocol: Int = LightCarProtocol.PROTOCOL_VERSION,
)

/** Snapshot returned by a Light Car app's state reply. */
/**
 * Host for the Light Car app protocol. Lives in the SDK because tools are not
 * allowed to touch Android's package manager or bind services directly.
 */
class LightCarApps internal constructor(context: Context) {
    private val appContext: Context = context.applicationContext

    /**
     * Lists installed tools exporting [LightCarProtocol.ACTION_APP] with a
     * compatible protocol version, in no particular order.
     */
    fun discover(): List<LightCarAppInfo> {
        val pm = appContext.packageManager
        val intent = Intent(LightCarProtocol.ACTION_APP)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
        }.getOrElse { error ->
            Log.w(TAG, "Light Car app discovery failed: ${error.message}")
            emptyList()
        }
        return resolved.mapNotNull { info ->
            val service = info.serviceInfo ?: return@mapNotNull null
            val meta = service.metaData ?: return@mapNotNull null
            val protocol = meta.getInt(LightCarProtocol.META_PROTOCOL, 0)
            if (protocol != LightCarProtocol.PROTOCOL_VERSION || !service.exported) return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: runCatching { service.applicationInfo.loadLabel(pm).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                ?: service.packageName
            val kind = meta.getString(LightCarProtocol.META_KIND)
                ?.uppercase()
                ?: LightCarProtocol.KIND_OTHER
            LightCarAppInfo(service.packageName, label, kind, protocol)
        }.distinctBy { it.packageName }
    }

    /** Connects to [info]'s exported service and starts receiving state. */
    fun connect(info: LightCarAppInfo): LightCarAppClient = LightCarAppClient(appContext, info)
}

/** One bound protocol app. Call [connect] before use and [disconnect] when done. */
class LightCarAppClient internal constructor(
    context: Context,
    val info: LightCarAppInfo,
) {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(LightCarAppState(status = "Starting…"))
    val state: StateFlow<LightCarAppState> = _state.asStateFlow()

    private var remote: Messenger? = null
    private var bound = false
    private val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == LightCarProtocol.MSG_STATE_REPLY) {
            applyState(message.data)
            true
        } else {
            false
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remote = service?.let(::Messenger)
            clearCachedMap()
            Log.i(TAG, "Light Car app connected: ${info.packageName}")
            if (remote == null) {
                _state.value = _state.value.copy(ready = false, status = "Not available", error = "Empty service binder")
            } else {
                requestState()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            clearCachedMap()
            _state.value = _state.value.copy(ready = false, status = "Reconnecting…")
        }

        override fun onBindingDied(name: ComponentName?) {
            remote = null
            clearCachedMap()
            _state.value = _state.value.copy(ready = false, status = "Reconnecting…")
        }
    }

    /** Binds the app service. Safe to call from any thread; must be balanced by [disconnect]. */
    fun connect() {
        if (bound) return
        val bind = Runnable {
            if (bound) return@Runnable
            val intent = Intent(LightCarProtocol.ACTION_APP).setPackage(info.packageName)
            bound = runCatching {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrElse { error ->
                Log.w(TAG, "Could not bind ${info.packageName}: ${error.message}")
                false
            }
            if (!bound) {
                _state.value = _state.value.copy(ready = false, status = "Not available", error = "Could not connect")
            } else {
                Log.i(TAG, "Bound to Light Car app ${info.packageName}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) bind.run() else mainHandler.post(bind)
    }

    /** Unbinds the service. Safe to call from any thread. */
    fun disconnect() {
        val unbind = Runnable {
            if (!bound) return@Runnable
            bound = false
            remote = null
            runCatching { appContext.unbindService(connection) }
            clearCachedMap()
            _state.value = _state.value.copy(ready = false, status = "Not connected")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) unbind.run() else mainHandler.post(unbind)
    }

    /** Asks the app for a fresh state snapshot; the reply lands in [state]. */
    fun requestState() {
        val messenger = remote ?: return
        val request = Message.obtain(null, LightCarProtocol.MSG_STATE_REQUEST).apply {
            data = Bundle().apply {
                putInt(LightCarProtocol.KEY_MAP_KNOWN_REVISION, knownMapRevision())
            }
            replyTo = replyMessenger
        }
        try {
            messenger.send(request)
        } catch (_: RemoteException) {
            remote = null
            _state.value = _state.value.copy(ready = false, status = "Reconnecting…")
        }
    }

    /** Sends a protocol command such as [LightCarProtocol.CMD_TOGGLE]. */
    fun sendCommand(command: String, itemIndex: Int = -1) {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, command)
            if (itemIndex >= 0) putInt(LightCarProtocol.KEY_ITEM_INDEX, itemIndex)
        }
        sendCommandBundle(data)
    }

    /** Sends a `search` command carrying an address query typed on the car screen. */
    fun sendSearch(query: String) {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, LightCarProtocol.CMD_SEARCH)
            putString(LightCarProtocol.KEY_TEXT, query)
        }
        sendCommandBundle(data)
    }

    /** Projects the map pan gesture to the app; deltas are fractions of the map frame. */
    fun sendMapScroll(dx: Float, dy: Float) {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, LightCarProtocol.CMD_MAP_SCROLL)
            putFloat(LightCarProtocol.KEY_MAP_DX, dx)
            putFloat(LightCarProtocol.KEY_MAP_DY, dy)
        }
        sendCommandBundle(data)
    }

    /** Projects a pinch-zoom delta and normalized focus point to the app. */
    fun sendMapScale(factor: Float, focusX: Float, focusY: Float) {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, LightCarProtocol.CMD_MAP_SCALE)
            putFloat(LightCarProtocol.KEY_MAP_SCALE, factor)
            putFloat(LightCarProtocol.KEY_MAP_FOCUS_X, focusX)
            putFloat(LightCarProtocol.KEY_MAP_FOCUS_Y, focusY)
        }
        sendCommandBundle(data)
    }

    /** Tells the app which part of its projected map is visible on the car screen. */
    fun sendMapViewport(left: Float, top: Float, right: Float, bottom: Float) {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, LightCarProtocol.CMD_MAP_VIEWPORT)
            putFloat(LightCarProtocol.KEY_MAP_LEFT, left)
            putFloat(LightCarProtocol.KEY_MAP_TOP, top)
            putFloat(LightCarProtocol.KEY_MAP_RIGHT, right)
            putFloat(LightCarProtocol.KEY_MAP_BOTTOM, bottom)
        }
        sendCommandBundle(data)
    }

    /** Recenter the projected map (double-tap on the map page). */
    fun sendMapLocate() {
        val data = Bundle().apply {
            putString(LightCarProtocol.KEY_COMMAND, LightCarProtocol.CMD_MAP_LOCATE)
        }
        sendCommandBundle(data)
    }

    private fun knownMapRevision(): Int {
        val current = _state.value
        return if (current.mapRevision > 0 && current.mapImage?.isNotEmpty() == true) current.mapRevision else 0
    }

    private fun clearCachedMap() {
        val current = _state.value
        if (current.mapImage != null || current.mapRevision != 0 || current.mapMime.isNotEmpty()) {
            _state.value = current.copy(mapImage = null, mapRevision = 0, mapMime = "")
        }
    }

    private fun sendCommandBundle(data: Bundle) {
        val messenger = remote ?: return
        data.putInt(LightCarProtocol.KEY_MAP_KNOWN_REVISION, knownMapRevision())
        val message = Message.obtain(null, LightCarProtocol.MSG_COMMAND).apply {
            this.data = data
            replyTo = replyMessenger
        }
        try {
            messenger.send(message)
        } catch (_: RemoteException) {
            remote = null
            _state.value = _state.value.copy(ready = false, status = "Reconnecting…")
        }
    }

    private fun applyState(data: Bundle?) {
        val ready = data?.getBoolean(LightCarProtocol.KEY_READY, false) ?: false
        val previous = _state.value
        val revision = data?.getInt(LightCarProtocol.KEY_MAP_REVISION, 0) ?: 0
        val incomingImage = data?.getByteArray(LightCarProtocol.KEY_MAP_IMAGE)
        // An app may omit unchanged map bytes when it sees our known revision.
        val mapImage = incomingImage ?: previous.mapImage?.takeIf {
            revision == previous.mapRevision && it.isNotEmpty()
        }
        _state.value = LightCarAppState(
            ready = ready,
            status = data?.getString(LightCarProtocol.KEY_STATUS).orEmpty(),
            title = data?.getString(LightCarProtocol.KEY_TITLE).orEmpty(),
            subtitle = data?.getString(LightCarProtocol.KEY_SUBTITLE).orEmpty(),
            album = data?.getString(LightCarProtocol.KEY_ALBUM).orEmpty(),
            playing = data?.getBoolean(LightCarProtocol.KEY_PLAYING, false) ?: false,
            buffering = data?.getBoolean(LightCarProtocol.KEY_BUFFERING, false) ?: false,
            hasQueue = data?.getBoolean(LightCarProtocol.KEY_HAS_QUEUE, false) ?: false,
            positionMs = data?.getLong(LightCarProtocol.KEY_POSITION_MS, 0L) ?: 0L,
            durationMs = data?.getLong(LightCarProtocol.KEY_DURATION_MS, 0L) ?: 0L,
            error = data?.getString(LightCarProtocol.KEY_ERROR).orEmpty(),
            itemIds = data?.getStringArrayList(LightCarProtocol.KEY_ITEM_IDS).orEmpty(),
            itemTitles = data?.getStringArrayList(LightCarProtocol.KEY_ITEM_TITLES).orEmpty(),
            itemSubtitles = data?.getStringArrayList(LightCarProtocol.KEY_ITEM_SUBTITLES).orEmpty(),
            activeItem = data?.getInt(LightCarProtocol.KEY_ACTIVE_ITEM, -1) ?: -1,
            shuffle = data?.getBoolean(LightCarProtocol.KEY_SHUFFLE, false) ?: false,
            mapImage = mapImage,
            mapRevision = revision,
            mapMime = data?.getString(LightCarProtocol.KEY_MAP_MIME).orEmpty(),
            maneuver = data?.getString(LightCarProtocol.KEY_MANEUVER).orEmpty(),
            speedMps = data?.getFloat(LightCarProtocol.KEY_SPEED_MPS, 0f) ?: 0f,
            speedLimitMps = data?.getFloat(LightCarProtocol.KEY_SPEED_LIMIT_MPS, -1f) ?: -1f,
        )
    }

    private companion object {
        const val TAG = "LightCarApps"
    }
}

/** Light Car app discovery and binding for a Light tool. */
val SealedLightContext.lightCarApps: LightCarApps
    get() = LightCarApps(androidContext)

private const val TAG = "LightCarApps"
