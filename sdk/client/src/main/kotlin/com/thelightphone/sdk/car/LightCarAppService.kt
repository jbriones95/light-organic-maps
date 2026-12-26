package com.thelightphone.sdk.car

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log

/** Implemented by a tool opting into the SDK's `light-car` capability. */
interface LightCarAppHandler {
    /** The service was created in this process; bring up any background state. */
    fun onServiceCreated() {}

    /** Current state for Light Car's next poll. Called on the main thread. */
    fun state(): LightCarAppState

    /** A transport/app command from Light Car; [itemIndex] is set for `play_item`. */
    fun onCommand(command: String, itemIndex: Int = -1)

    /** An address query typed on the projected screen (`search` command). */
    fun onSearch(query: String) {}

    /** Pan the projected map (`map_scroll` command; deltas are fractions of the map frame). */
    fun onMapScroll(dx: Float, dy: Float) {}

    /** Pinch-zoom the projected map (`map_scale` command; focus is normalized 0..1). */
    fun onMapScale(factor: Float, focusX: Float, focusY: Float) {}

    /** Visible map area as fractions of the video frame (`map_viewport` command). */
    fun onMapViewport(left: Float, top: Float, right: Float, bottom: Float) {}

    /**
     * Visible map area with the optional map-frame coordinates sent by hosts
     * that account for their center crop of the map image. Defaults to the
     * video-frame viewport so older handlers keep working.
     */
    fun onMapViewport(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        mapLeft: Float,
        mapTop: Float,
        mapRight: Float,
        mapBottom: Float,
    ) {
        onMapViewport(left, top, right, bottom)
    }

    /** Recenter/cycle the map location mode (`map_locate` command). */
    fun onMapLocate() {}

    /** Light Car unbound from this app service; stop any projected work. */
    fun onClientDisconnected() {}
}

/** Process-local registration point for the tool's [LightCarAppHandler]. */
object LightCarAppRegistry {
    @Volatile
    var handler: LightCarAppHandler? = null
        private set

    fun register(handler: LightCarAppHandler) {
        this.handler = handler
    }
}

/**
 * Exported bound service implementing the Light Car app protocol. Declared by
 * the `light-car` capability in the tool's generated manifest; tools only
 * register a [LightCarAppHandler] with [LightCarAppRegistry].
 */
class LightCarAppService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        onProtocolMessage(message)
        true
    })
    private val replyThread = HandlerThread("LightCarAppReplies").apply { start() }
    private val replyHandler = Handler(replyThread.looper)

    override fun onCreate() {
        super.onCreate()
        runCatching { LightCarAppRegistry.handler?.onServiceCreated() }
            .onFailure { Log.e(TAG, "Light Car app setup failed", it) }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        runCatching { LightCarAppRegistry.handler?.onClientDisconnected() }
            .onFailure { Log.w(TAG, "Light Car app disconnect cleanup failed: ${it.message}") }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { LightCarAppRegistry.handler?.onClientDisconnected() }
            .onFailure { Log.w(TAG, "Light Car app disconnect cleanup failed: ${it.message}") }
        replyThread.quitSafely()
        super.onDestroy()
    }

    private fun isAllowedCaller(uid: Int): Boolean =
        LightCarCallerPolicy.isAllowed(uid, Process.myUid()) { packageManager.getPackagesForUid(it) }

    // Messenger fills sendingUid from Binder.getCallingUid() on its binder
    // thread before posting to this handler, so it identifies the real caller.
    private fun onProtocolMessage(message: Message) {
        if (!isAllowedCaller(message.sendingUid)) {
            Log.w(TAG, "Rejected Light Car message from uid ${message.sendingUid}")
            return
        }
        when (message.what) {
            LightCarProtocol.MSG_STATE_REQUEST -> replyState(message)
            LightCarProtocol.MSG_COMMAND -> {
                val command = message.data?.getString(LightCarProtocol.KEY_COMMAND)
                val itemIndex = message.data?.getInt(LightCarProtocol.KEY_ITEM_INDEX, -1) ?: -1
                val data = message.data ?: Bundle()
                val text = data.getString(LightCarProtocol.KEY_TEXT).orEmpty()
                val handler = LightCarAppRegistry.handler
                if (command != null && handler != null) {
                    runCatching {
                        when (command) {
                            LightCarProtocol.CMD_SEARCH -> handler.onSearch(text)
                            LightCarProtocol.CMD_MAP_SCROLL -> handler.onMapScroll(
                                data.getFloat(LightCarProtocol.KEY_MAP_DX),
                                data.getFloat(LightCarProtocol.KEY_MAP_DY),
                            )
                            LightCarProtocol.CMD_MAP_SCALE -> handler.onMapScale(
                                data.getFloat(LightCarProtocol.KEY_MAP_SCALE, 1f),
                                data.getFloat(LightCarProtocol.KEY_MAP_FOCUS_X, 0.5f),
                                data.getFloat(LightCarProtocol.KEY_MAP_FOCUS_Y, 0.5f),
                            )
                            LightCarProtocol.CMD_MAP_VIEWPORT -> {
                                val left = data.getFloat(LightCarProtocol.KEY_MAP_LEFT, 0f)
                                val top = data.getFloat(LightCarProtocol.KEY_MAP_TOP, 0f)
                                val right = data.getFloat(LightCarProtocol.KEY_MAP_RIGHT, 1f)
                                val bottom = data.getFloat(LightCarProtocol.KEY_MAP_BOTTOM, 1f)
                                val hasMapFrame = data.containsKey(LightCarProtocol.KEY_MAP_FRAME_LEFT) &&
                                    data.containsKey(LightCarProtocol.KEY_MAP_FRAME_TOP) &&
                                    data.containsKey(LightCarProtocol.KEY_MAP_FRAME_RIGHT) &&
                                    data.containsKey(LightCarProtocol.KEY_MAP_FRAME_BOTTOM)
                                if (hasMapFrame) {
                                    handler.onMapViewport(
                                        left,
                                        top,
                                        right,
                                        bottom,
                                        data.getFloat(LightCarProtocol.KEY_MAP_FRAME_LEFT, 0f),
                                        data.getFloat(LightCarProtocol.KEY_MAP_FRAME_TOP, 0f),
                                        data.getFloat(LightCarProtocol.KEY_MAP_FRAME_RIGHT, 1f),
                                        data.getFloat(LightCarProtocol.KEY_MAP_FRAME_BOTTOM, 1f),
                                    )
                                } else {
                                    handler.onMapViewport(left, top, right, bottom)
                                }
                            }
                            LightCarProtocol.CMD_MAP_LOCATE -> handler.onMapLocate()
                            else -> handler.onCommand(command, itemIndex)
                        }
                    }.onFailure { Log.e(TAG, "Light Car app command failed: $command", it) }
                }
                replyState(message)
            }
        }
    }

    private fun replyState(message: Message) {
        val replyTo = message.replyTo ?: return
        val knownRevision = message.data?.getInt(LightCarProtocol.KEY_MAP_KNOWN_REVISION, 0) ?: 0
        val state = runCatching { LightCarAppRegistry.handler?.state() }
            .getOrNull()
            ?: LightCarAppState(ready = false, status = "Starting")
        val includeMapImage = knownRevision <= 0 || knownRevision != state.mapRevision
        val reply = Message.obtain(null, LightCarProtocol.MSG_STATE_REPLY).apply {
            data = state.toBundle(includeMapImage)
        }
        // Marshalling a map frame copies its bytes; keep that off the app's
        // main thread. One reply thread preserves request/response order.
        replyHandler.post {
            runCatching { replyTo.send(reply) }
                .onFailure { Log.w(TAG, "Light Car app state reply failed: ${it.message}") }
        }
    }

    private fun LightCarAppState.toBundle(includeMapImage: Boolean = true): Bundle = Bundle().apply {
        putBoolean(LightCarProtocol.KEY_READY, ready)
        putString(LightCarProtocol.KEY_STATUS, status)
        putString(LightCarProtocol.KEY_TITLE, title)
        putString(LightCarProtocol.KEY_SUBTITLE, subtitle)
        putString(LightCarProtocol.KEY_ALBUM, album)
        putBoolean(LightCarProtocol.KEY_PLAYING, playing)
        putBoolean(LightCarProtocol.KEY_BUFFERING, buffering)
        putBoolean(LightCarProtocol.KEY_HAS_QUEUE, hasQueue)
        putLong(LightCarProtocol.KEY_POSITION_MS, positionMs)
        putLong(LightCarProtocol.KEY_DURATION_MS, durationMs)
        putString(LightCarProtocol.KEY_ERROR, error)
        putStringArrayList(LightCarProtocol.KEY_ITEM_IDS, ArrayList(itemIds))
        putStringArrayList(LightCarProtocol.KEY_ITEM_TITLES, ArrayList(itemTitles))
        putStringArrayList(LightCarProtocol.KEY_ITEM_SUBTITLES, ArrayList(itemSubtitles))
        putInt(LightCarProtocol.KEY_ACTIVE_ITEM, activeItem)
        putBoolean(LightCarProtocol.KEY_SHUFFLE, shuffle)
        putInt(LightCarProtocol.KEY_MAP_REVISION, mapRevision)
        putString(LightCarProtocol.KEY_MAP_MIME, mapMime)
        putString(LightCarProtocol.KEY_MANEUVER, maneuver)
        putFloat(LightCarProtocol.KEY_SPEED_MPS, speedMps)
        putFloat(LightCarProtocol.KEY_SPEED_LIMIT_MPS, speedLimitMps)
        if (includeMapImage && mapImage != null) putByteArray(LightCarProtocol.KEY_MAP_IMAGE, mapImage)
    }

    private companion object {
        const val TAG = "LightCarAppService"
    }
}
