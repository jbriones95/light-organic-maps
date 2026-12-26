package com.thelightphone.sdk.car

/**
 * Light Car app protocol, version 1.
 *
 * An installed Light tool appears on the projected screen by exporting a bound
 * Service with the [ACTION_APP] intent filter and these meta-data values on
 * the service:
 *
 * - [META_PROTOCOL] = `1`
 * - [META_KIND] = [KIND_MEDIA], [KIND_NAVIGATION] or [KIND_OTHER]
 *
 * `onBind` returns an [android.os.Messenger]. Light Car sends
 * [MSG_STATE_REQUEST] with a `replyTo` Messenger; the app answers with
 * [MSG_STATE_REPLY] carrying the state extras below. Transport and app
 * commands arrive as [MSG_COMMAND] with [KEY_COMMAND] in its data, again with
 * `replyTo`, and the app answers with a fresh [MSG_STATE_REPLY].
 *
 * The string values are the on-wire contract and must stay stable.
 */
object LightCarProtocol {
    const val ACTION_APP = "dev.jbrio.lightcar.action.APP"
    const val META_PROTOCOL = "dev.jbrio.lightcar.protocol"
    const val META_KIND = "dev.jbrio.lightcar.kind"
    const val PROTOCOL_VERSION = 1

    const val KIND_MEDIA = "MEDIA"
    const val KIND_NAVIGATION = "NAVIGATION"
    const val KIND_OTHER = "OTHER"

    const val MSG_STATE_REQUEST = 1
    const val MSG_STATE_REPLY = 2
    const val MSG_COMMAND = 3

    const val KEY_READY = "ready"
    const val KEY_STATUS = "status"
    const val KEY_TITLE = "title"
    const val KEY_SUBTITLE = "subtitle"
    const val KEY_ALBUM = "album"
    const val KEY_PLAYING = "playing"
    const val KEY_BUFFERING = "buffering"
    const val KEY_HAS_QUEUE = "has_queue"
    const val KEY_POSITION_MS = "position_ms"
    const val KEY_DURATION_MS = "duration_ms"
    const val KEY_ERROR = "error"
    const val KEY_COMMAND = "command"
    const val KEY_ITEM_IDS = "item_ids"
    const val KEY_ITEM_TITLES = "item_titles"
    const val KEY_ITEM_SUBTITLES = "item_subtitles"
    const val KEY_ACTIVE_ITEM = "active_item"
    const val KEY_SHUFFLE = "shuffle"
    const val KEY_ITEM_INDEX = "item_index"
    const val KEY_MAP_IMAGE = "map_image"
    const val KEY_MAP_REVISION = "map_revision"
    const val KEY_MAP_KNOWN_REVISION = "map_known_revision"
    const val KEY_MAP_MIME = "map_mime"
    /** Structured turn direction key; clients fall back to title text when absent. */
    const val KEY_MANEUVER = "maneuver"
    const val KEY_TEXT = "text"
    const val KEY_SPEED_MPS = "speed_mps"
    const val KEY_SPEED_LIMIT_MPS = "speed_limit_mps"
    const val KEY_MAP_DX = "map_dx"
    const val KEY_MAP_DY = "map_dy"
    const val KEY_MAP_SCALE = "map_scale"
    const val KEY_MAP_FOCUS_X = "map_focus_x"
    const val KEY_MAP_FOCUS_Y = "map_focus_y"
    const val KEY_MAP_LEFT = "map_left"
    const val KEY_MAP_TOP = "map_top"
    const val KEY_MAP_RIGHT = "map_right"
    const val KEY_MAP_BOTTOM = "map_bottom"
    /** Same visible rectangle in the map image frame, after the host's center crop. */
    const val KEY_MAP_FRAME_LEFT = "map_frame_left"
    const val KEY_MAP_FRAME_TOP = "map_frame_top"
    const val KEY_MAP_FRAME_RIGHT = "map_frame_right"
    const val KEY_MAP_FRAME_BOTTOM = "map_frame_bottom"

    const val CMD_TOGGLE = "toggle"
    const val CMD_PLAY = "play"
    const val CMD_PAUSE = "pause"
    const val CMD_NEXT = "next"
    const val CMD_PREVIOUS = "previous"
    const val CMD_PLAY_ITEM = "play_item"
    const val CMD_SHUFFLE = "shuffle"

    /** Navigation apps: search addresses, pick a result, start/stop map frames. */
    const val CMD_SEARCH = "search"
    const val CMD_SELECT_RESULT = "select_result"
    const val CMD_PROJECT_START = "project_start"
    const val CMD_PROJECT_STOP = "project_stop"

    /** Interactive projected map gestures (normalized to the map frame). */
    const val CMD_MAP_SCROLL = "map_scroll"
    const val CMD_MAP_SCALE = "map_scale"
    const val CMD_MAP_VIEWPORT = "map_viewport"
    const val CMD_MAP_LOCATE = "map_locate"
}

/** State a Light Car protocol app returns for the projected screen. */
data class LightCarAppState(
    val ready: Boolean = false,
    val status: String = "",
    val title: String = "",
    val subtitle: String = "",
    val album: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val hasQueue: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String = "",
    val itemIds: List<String> = emptyList(),
    val itemTitles: List<String> = emptyList(),
    val itemSubtitles: List<String> = emptyList(),
    val activeItem: Int = -1,
    val shuffle: Boolean = false,
    /** Latest JPEG map frame projected by the app, if it sends one. */
    val mapImage: ByteArray? = null,
    val mapRevision: Int = 0,
    val mapMime: String = "",
    /** Structured turn direction for navigation guidance, e.g. "left", "slight_right". */
    val maneuver: String = "",
    /** Current GPS speed and road speed limit in m/s (limit < 0 when unknown). */
    val speedMps: Float = 0f,
    val speedLimitMps: Float = -1f,
)
