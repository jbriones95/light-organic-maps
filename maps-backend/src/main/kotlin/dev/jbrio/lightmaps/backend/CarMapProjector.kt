package dev.jbrio.lightmaps.backend

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager as AndroidDisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.MapController
import app.organicmaps.sdk.MapRenderingListener
import app.organicmaps.sdk.MapView
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.display.DisplayType
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private sealed interface FrameEncode {
    data class Encoded(val jpeg: ByteArray) : FrameEncode
    data object Unchanged : FrameEncode
    data object Failed : FrameEncode
}

/**
 * Renders Organic Maps' car display off-screen and emits JPEG frames for
 * Light Car's projected map page.
 *
 * This follows the renderer architecture of Organic Maps / CoMaps' Android
 * Auto integration:
 * - a real [MapView] with [DisplayType.Car] and [MapController] is hosted in a
 *   [Presentation] on a [VirtualDisplay] whose output is an [ImageReader]
 *   surface (their SurfaceRenderer/SurfaceCallback do the same with the head
 *   unit's SurfaceContainer);
 * - the visible map rectangle is forwarded to the engine through
 *   [Framework.nativeSetVisibleRect] so route position and vehicle arrow sit in
 *   the part of the frame not covered by Light Car's guidance band and bar;
 * - if a Presentation cannot be shown (for example in a headless test process)
 *   it falls back to attaching the low-level [Map] surface directly.
 */
internal class CarMapProjector(
    private val context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val readyNotified = AtomicBoolean(false)
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null

    // Presentation/MapView path.
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var mapController: MapController? = null
    private var lifecycleOwner: ProjectorLifecycleOwner? = null
    private var usedPresentation = false

    // Direct Map surface fallback.
    private var map: Map? = null
    private var surface: Surface? = null

    @Volatile
    private var lastCaptureAt = 0L
    @Volatile
    private var framesReadyAtMs = 0L

    @Volatile
    private var framesReady = false
    // Written from both the image worker (normal frames) and the main thread
    // (a frame staged before renderer-ready publication).
    private val publishedFrames = AtomicInteger(0)
    private val frameLock = Any()
    private var pendingJpeg: ByteArray? = null
    private val firstFrameWatchdog = Runnable { onFirstFrameTimeout() }

    @Volatile
    private var navigating = false

    @Volatile
    private var fastUntilMs = 0L

    @Volatile
    private var followUntilMs = 0L

    @Volatile
    private var idlePaused = false
    private var surfaceResumed = false

    // Worker-thread buffers reused between frames. Encoding only happens after
    // the incoming pixels are compared with the last published frame.
    private val pixelBytes = ByteArray(WIDTH * HEIGHT * 4)
    private val lastPublishedPixels = ByteArray(WIDTH * HEIGHT * 4)
    private var hasPublishedPixels = false
    private val pixelBuffer = ByteBuffer.wrap(pixelBytes)
    private val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val jpegBuffer = ByteArrayOutputStream(96 * 1024)
    private val idlePauseRunnable = Runnable { checkIdlePause() }
    private val stats = CarMapProjectorStats { SystemClock.uptimeMillis() }

    @Volatile
    private var visibleLeft = 0f
    @Volatile
    private var visibleTop = 0f
    @Volatile
    private var visibleRight = 1f
    @Volatile
    private var visibleBottom = 1f

    /** Main thread only. */
    fun start() {
        val maps = OrganicMapsBackend.organicMapsInstance() ?: run {
            onError("Maps are still loading")
            return
        }
        try {
            val imageReader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3)
            val thread = HandlerThread("LightMapsCarMap").apply { start() }
            imageReader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, Handler(thread.looper))
            reader = imageReader
            worker = thread
            lastCaptureAt = 0L
            framesReady = false
            framesReadyAtMs = 0L
            followUntilMs = 0L
            idlePaused = false
            surfaceResumed = false
            hasPublishedPixels = false
            publishedFrames.set(0)
            synchronized(frameLock) { pendingJpeg = null }
            readyNotified.set(false)
            mainHandler.removeCallbacks(idlePauseRunnable)
            fastUntilMs = CarMapPacing.extendFastUntil(
                SystemClock.uptimeMillis(),
                0L,
                CarMapPacing.STARTUP_PULSE_MS,
            )
            stats.start()
            if (!startPresentation(maps)) {
                Log.w(TAG, "Car Presentation unavailable; using direct Map surface")
                startRawMap(maps)
            }
            mainHandler.removeCallbacks(firstFrameWatchdog)
            mainHandler.postDelayed(firstFrameWatchdog, FIRST_FRAME_TIMEOUT_MS)
        } catch (error: Throwable) {
            Log.e(TAG, "Could not start car map projector", error)
            onError("Could not start the projected map")
            stop()
        }
    }

    /** Main thread only. Returns false when Presentation/VirtualDisplay cannot be used. */
    private fun startPresentation(maps: OrganicMaps): Boolean {
        val imageSurface = reader?.surface ?: return false
        val androidDisplayManager =
            context.getSystemService(Context.DISPLAY_SERVICE) as? AndroidDisplayManager ?: return false
        val display = try {
            val config = VirtualDisplayConfig.Builder(VIRTUAL_DISPLAY_NAME, WIDTH, HEIGHT, DPI)
                .setFlags(AndroidDisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION)
                .setSurface(imageSurface)
                .setRequestedRefreshRate(CAR_DISPLAY_FPS)
                .build()
            androidDisplayManager.createVirtualDisplay(config)
        } catch (error: Throwable) {
            Log.w(TAG, "VirtualDisplay config failed: ${error.message}; trying legacy")
            runCatching {
                androidDisplayManager.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    WIDTH,
                    HEIGHT,
                    DPI,
                    imageSurface,
                    AndroidDisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                )
            }.onFailure { Log.w(TAG, "VirtualDisplay legacy failed: ${it.message}") }.getOrNull()
        } ?: return false

        val carPresentation = try {
            Presentation(context, display.display)
        } catch (error: Throwable) {
            Log.w(TAG, "Presentation creation failed: ${error.message}")
            runCatching { display.release() }
            return false
        }
        val view = MapView(context, DisplayType.Car)
        val owner = ProjectorLifecycleOwner()
        val controller = try {
            MapController(
                view,
                maps.locationHelper,
                object : MapRenderingListener {
                    override fun onRenderingCreated() {
                        mainHandler.post { OrganicMapsBackend.onRendererCreated() }
                    }

                    override fun onRenderingRestored() = Unit

                    override fun onRenderingInitializationFinished() {
                        mainHandler.post { notifyRendererReady() }
                    }
                },
                {
                    onError("This phone's graphics could not render the map")
                },
                false,
            )
        } catch (error: Throwable) {
            Log.w(TAG, "MapController creation failed: ${error.message}")
            runCatching { owner.destroy() }
            runCatching { display.release() }
            return false
        }
        owner.addObserver(controller)
        owner.moveToResumed()
        val container = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        carPresentation.setContentView(container)
        try {
            carPresentation.show()
        } catch (error: Throwable) {
            Log.w(TAG, "Presentation.show failed: ${error.message}")
            runCatching { owner.destroy() }
            runCatching { display.release() }
            return false
        }
        attachMapViewWhenLaidOut(container, view)

        virtualDisplay = display
        presentation = carPresentation
        mapView = view
        mapController = controller
        lifecycleOwner = owner
        usedPresentation = true
        surfaceResumed = true
        controller.updateMyPositionRoutingOffset(0)
        controller.updateBottomWidgetsOffset(10_000, 0)
        if (Map.isEngineCreated()) {
            OrganicMapsBackend.onRendererCreated()
            // When the process-wide engine already existed, the init-finished
            // callback above may not repeat for this new surface.
            mainHandler.postDelayed({ notifyRendererReady() }, READY_FALLBACK_DELAY_MS)
        }
        return true
    }

    /** Direct surface fallback, used when a Presentation cannot be shown. */
    private fun startRawMap(maps: OrganicMaps) {
        val imageSurface = reader?.surface ?: return
        val carMap = Map(DisplayType.Car)
        carMap.setLocationHelper(maps.locationHelper)
        carMap.setMapRenderingListener(object : MapRenderingListener {
            override fun onRenderingCreated() {
                OrganicMapsBackend.onRendererCreated()
            }

            override fun onRenderingRestored() = Unit

            override fun onRenderingInitializationFinished() {
                mainHandler.post { notifyRendererReady() }
            }
        })
        carMap.setCallbackUnsupported {
            onError("This phone's graphics could not render the map")
        }
        carMap.onStart()
        carMap.onResume()
        carMap.updateBottomWidgetsOffset(context, 10_000, 0)
        carMap.onSurfaceCreated(context, imageSurface, Rect(0, 0, WIDTH, HEIGHT), DPI)
        map = carMap
        surface = imageSurface
        surfaceResumed = true
        if (Map.isEngineCreated()) {
            OrganicMapsBackend.onRendererCreated()
            mainHandler.postDelayed({ notifyRendererReady() }, READY_FALLBACK_DELAY_MS)
        }
    }

    /** Main thread. Marks the map initialized before the first frame is sent. */
    private fun notifyRendererReady() {
        if (closed.get() || !readyNotified.compareAndSet(false, true)) return
        applyVisibleRect()
        OrganicMapsBackend.onCarProjectorReady()
        framesReadyAtMs = SystemClock.uptimeMillis() + READY_FRAME_DELAY_MS
        framesReady = true
        lastCaptureAt = 0L
        pulse()
        // The engine may have finished drawing its first frame before the
        // surface was marked ready and then gone idle; publish that stashed
        // frame (or one from the short startup delay) instead of waiting for
        // a redraw that may never come while the map is static.
        publishPendingIfAny()
        mainHandler.postDelayed({ publishPendingIfAny() }, READY_FRAME_DELAY_MS + 20L)
    }

    private fun publishPendingIfAny() {
        if (closed.get() || !active.get() || idlePaused || publishedFrames.get() > 0) return
        val pending = synchronized(frameLock) { pendingJpeg.also { pendingJpeg = null } } ?: return
        lastCaptureAt = SystemClock.uptimeMillis()
        publishFrame(pending)
    }

    /** Worker or main thread. Hands a JPEG to the backend and reminds it of the first frame. */
    private fun publishFrame(jpeg: ByteArray) {
        val published = publishedFrames.incrementAndGet()
        stats.published()
        onFrame(jpeg)
        if (published == 1) {
            Log.i(TAG, "First projected map frame published")
            mainHandler.post {
                if (!closed.get()) {
                    OrganicMapsBackend.onCarProjectorFramePublished()
                    scheduleIdleCheck()
                }
            }
        }
        mainHandler.removeCallbacks(firstFrameWatchdog)
    }

    /**
     * A Presentation that never laid out, or a surface that never rendered,
     * would otherwise leave Light Car on "Waiting for the map..." forever.
     * Switch to the direct surface once, then report an error if that stalls too.
     */
    private fun onFirstFrameTimeout() {
        if (closed.get() || publishedFrames.get() > 0 || !active.get()) return
        val maps = OrganicMapsBackend.organicMapsInstance()
        if (maps == null) {
            onError("Maps are still loading")
            return
        }
        if (usedPresentation) {
            Log.w(TAG, "No projected frame after ${FIRST_FRAME_TIMEOUT_MS}ms; using direct Map surface")
            releasePresentation()
            readyNotified.set(false)
            framesReady = false
            framesReadyAtMs = 0L
            // Let the dismissed Presentation's surface finish tearing down
            // before the ImageReader surface is attached to the engine.
            mainHandler.postDelayed({
                if (closed.get() || publishedFrames.get() > 0) return@postDelayed
                val current = OrganicMapsBackend.organicMapsInstance() ?: return@postDelayed
                runCatching { startRawMap(current) }
                    .onFailure {
                        Log.e(TAG, "Direct car map surface failed", it)
                        onError("Could not start the projected map")
                    }
                mainHandler.postDelayed(firstFrameWatchdog, FIRST_FRAME_TIMEOUT_MS)
            }, 300L)
        } else {
            Log.w(TAG, "Car map produced no frames after ${FIRST_FRAME_TIMEOUT_MS}ms")
            onError("The projected map did not start rendering")
        }
    }

    /** Main thread. Releases Presentation resources without closing the reader/worker. */
    private fun releasePresentation() {
        usedPresentation = false
        runCatching { presentation?.dismiss() }
        runCatching { lifecycleOwner?.destroy() }
        runCatching { virtualDisplay?.release() }
        presentation = null
        lifecycleOwner = null
        mapController = null
        mapView = null
        virtualDisplay = null
        surfaceResumed = false
    }

    fun setActive(value: Boolean) {
        active.set(value)
        if (value) {
            val now = SystemClock.uptimeMillis()
            fastUntilMs = CarMapPacing.extendFastUntil(now, fastUntilMs)
            wakeFromIdlePause()
            mainHandler.post {
                if (closed.get() || !active.get()) return@post
                if (!surfaceResumed) resumeSurface()
                applyVisibleRect()
                if (publishedFrames.get() == 0) {
                    mainHandler.removeCallbacks(firstFrameWatchdog)
                    mainHandler.postDelayed(firstFrameWatchdog, FIRST_FRAME_TIMEOUT_MS)
                }
                scheduleIdleCheck()
            }
        } else {
            mainHandler.post {
                if (closed.get() || active.get()) return@post
                mainHandler.removeCallbacks(idlePauseRunnable)
                pauseSurface()
            }
        }
    }

    /** Turns on continuous guidance-rate frames while turn-by-turn navigation runs. */
    fun setNavigating(value: Boolean) {
        navigating = value
        if (value) {
            wakeFromIdlePause()
            scheduleIdleCheck()
        } else {
            // Give the finished route one short active window so its final
            // redraw is published before the idle pause kicks in.
            pulse()
        }
    }

    /** Keeps gesture-rate frames briefly after a map gesture or programmatic move. */
    fun pulse() {
        val now = SystemClock.uptimeMillis()
        fastUntilMs = CarMapPacing.extendFastUntil(now, fastUntilMs)
        wakeFromIdlePause()
        scheduleIdleCheck()
    }

    /** Keeps live-follow cadence while location fixes show real movement. */
    fun follow() {
        val now = SystemClock.uptimeMillis()
        followUntilMs = CarMapPacing.extendFollowUntil(now, followUntilMs)
        wakeFromIdlePause()
        scheduleIdleCheck()
    }

    /** Main thread. Resumes a paused renderer after idle or on new activity. */
    private fun wakeFromIdlePause() {
        if (!idlePaused) return
        idlePaused = false
        mainHandler.post {
            if (closed.get() || !active.get()) return@post
            resumeSurface()
            scheduleIdleCheck()
        }
    }

    private fun resumeSurface() {
        if (surfaceResumed) return
        surfaceResumed = true
        lifecycleOwner?.moveToResumed()
        if (!usedPresentation) map?.onResume()
        applyVisibleRect()
        lastCaptureAt = 0L
    }

    private fun pauseSurface() {
        if (!surfaceResumed) return
        surfaceResumed = false
        lifecycleOwner?.moveToStarted()
        if (!usedPresentation) map?.onPause()
    }

    /** Main thread. Arms one idle-pause check for the current activity deadlines. */
    private fun scheduleIdleCheck() {
        mainHandler.removeCallbacks(idlePauseRunnable)
        if (closed.get() || !active.get() || navigating) return
        val now = SystemClock.uptimeMillis()
        val pauseAt = CarMapPacing.idlePauseAtMs(fastUntilMs, followUntilMs)
        mainHandler.postDelayed(idlePauseRunnable, (pauseAt - now).coerceAtLeast(0L))
    }

    /** Main thread. Stops the native map renderer once the visible map is static. */
    private fun checkIdlePause() {
        if (closed.get() || !active.get() || navigating || idlePaused) return
        if (publishedFrames.get() == 0) return
        val now = SystemClock.uptimeMillis()
        if (!CarMapPacing.shouldPauseForIdle(now, navigating, fastUntilMs, followUntilMs)) {
            scheduleIdleCheck()
            return
        }
        idlePaused = true
        pauseSurface()
        stats.idlePause()
        Log.d(TAG, "Projected map idle; paused rendering")
        Log.i(TAG, "Projection stats (idle): ${stats.snapshot().summary()}")
    }

    /**
     * Visible map area as fractions (0..1) of the projected map frame. Light
     * Car sends this so the engine knows which part is not covered by its
     * guidance band and bottom bar, like Android Auto's onVisibleAreaChanged.
     */
    fun setVisibleArea(left: Float, top: Float, right: Float, bottom: Float) {
        if (left < 0f || top < 0f || right > 1.001f || bottom > 1.001f || right - left < 0.05f || bottom - top < 0.05f) return
        visibleLeft = left
        visibleTop = top
        visibleRight = right
        visibleBottom = bottom
        stats.viewport(left, top, right, bottom)
        mainHandler.post {
            if (!closed.get()) applyVisibleRect()
        }
    }

    private fun applyVisibleRect() {
        if (!Map.isEngineCreated()) return
        val left = (visibleLeft * WIDTH).toInt().coerceIn(0, WIDTH - 1)
        val top = (visibleTop * HEIGHT).toInt().coerceIn(0, HEIGHT - 1)
        val right = (visibleRight * WIDTH).toInt().coerceIn(left + 1, WIDTH)
        val bottom = (visibleBottom * HEIGHT).toInt().coerceIn(top + 1, HEIGHT)
        runCatching { Framework.nativeSetVisibleRect(left, top, right, bottom) }
            .onFailure { Log.w(TAG, "Could not set visible rect: ${it.message}") }
    }

    /** Main thread only. */
    fun stop() {
        if (!closed.compareAndSet(false, true)) return
        active.set(false)
        stats.stop()
        framesReady = false
        idlePaused = false
        surfaceResumed = false
        mainHandler.removeCallbacks(firstFrameWatchdog)
        mainHandler.removeCallbacks(idlePauseRunnable)
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        if (usedPresentation) {
            releasePresentation()
        } else {
            runCatching {
                map?.let { m ->
                    m.onPause()
                    m.onSurfaceDestroyed(false)
                    m.onStop()
                    m.setMapRenderingListener(null)
                }
            }.onFailure { Log.w(TAG, "Car map projector stop: ${it.message}") }
        }
        runCatching { surface?.release() }
        runCatching { reader?.close() }
        val thread = worker
        if (thread != null) {
            runCatching { thread.quitSafely() }
        }
        // Joining the encoder worker can take up to WORKER_JOIN_MS. Do it off
        // the main thread so leaving the map page never stalls UI input.
        releaseWorker(thread)
        map = null
        reader = null
        surface = null
        worker = null
    }

    private fun releaseWorker(thread: HandlerThread?) {
        if (thread == null) {
            runCatching { bitmap.recycle() }
            return
        }
        val cleanup = Thread({
            runCatching { thread.join(WORKER_JOIN_MS) }
            // A slow encoder may still be holding the bitmap after the join
            // timeout; leave it for garbage collection instead of recycling
            // memory it may still be reading.
            if (!thread.isAlive) runCatching { bitmap.recycle() }
            val metrics = stats.snapshot()
            if (metrics.observedFrames > 0) {
                Log.i(TAG, "Projection stats (stopped): ${metrics.summary()}")
            }
        }, "LightMapsCarMapStop").apply { isDaemon = true }
        cleanup.start()
    }

    private fun canRender(): Boolean = !closed.get() && active.get() && !idlePaused

    private fun onImageAvailable(source: ImageReader) {
        if (closed.get()) return
        val image = try {
            source.acquireLatestImage()
        } catch (error: Throwable) {
            Log.w(TAG, "acquireLatestImage: ${error.message}")
            null
        } ?: return
        stats.observed()
        try {
            if (!canRender()) {
                stats.inactive()
                return
            }
            val now = SystemClock.uptimeMillis()
            if (!framesReady || now < framesReadyAtMs) {
                // Startup frames arrive before visible area/zoom are settled.
                // Keep the newest changed frame so a static map still gives
                // the car a first frame once initialization finishes.
                val staged = when (val frame = encodeIfChanged(image)) {
                    is FrameEncode.Encoded -> frame.jpeg
                    FrameEncode.Unchanged, FrameEncode.Failed -> return
                }
                var kept = false
                synchronized(frameLock) {
                    if (!framesReady || SystemClock.uptimeMillis() < framesReadyAtMs) {
                        pendingJpeg = staged
                        commitPixels()
                        kept = true
                    }
                }
                if (kept) return
                if (!canRender()) {
                    stats.inactive()
                    return
                }
                if (!pacingDue(now)) {
                    stats.paced()
                    return
                }
                commitPixels()
                publishFrame(staged)
                return
            }
            if (!pacingDue(now)) {
                stats.paced()
                return
            }
            val frame = encodeIfChanged(image)
            if (frame !is FrameEncode.Encoded) return
            if (!canRender()) {
                stats.inactive()
                return
            }
            commitPixels()
            publishFrame(frame.jpeg)
        } catch (error: Throwable) {
            Log.w(TAG, "Could not encode car map frame: ${error.message}")
        } finally {
            image.close()
        }
    }

    private fun pacingDue(now: Long): Boolean {
        val interval = CarMapPacing.intervalMs(now, navigating, fastUntilMs, followUntilMs)
        if (now - lastCaptureAt < interval) return false
        lastCaptureAt = now
        return true
    }

    private fun commitPixels() {
        System.arraycopy(pixelBytes, 0, lastPublishedPixels, 0, pixelBytes.size)
        hasPublishedPixels = true
    }

    /** Copies raw pixels and returns a JPEG only when they differ from the last published frame. */
    private fun encodeIfChanged(image: Image): FrameEncode {
        if (!readPixels(image)) return FrameEncode.Failed
        if (hasPublishedPixels && pixelBytes.contentEquals(lastPublishedPixels)) {
            stats.unchanged()
            return FrameEncode.Unchanged
        }
        pixelBuffer.clear()
        pixelBuffer.put(pixelBytes)
        pixelBuffer.flip()
        bitmap.copyPixelsFromBuffer(pixelBuffer)
        jpegBuffer.reset()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegBuffer)) return FrameEncode.Failed
        val jpeg = jpegBuffer.toByteArray()
        stats.encoded(jpeg.size)
        return FrameEncode.Encoded(jpeg)
    }

    private fun readPixels(image: Image): Boolean {
        val plane = image.planes.firstOrNull() ?: return false
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val limit = buffer.limit()
        if (width != WIDTH || height != HEIGHT) return false

        // ImageReader's RGBA_8888 plane and Android's ARGB_8888 bitmap both use
        // R, G, B, A byte order in memory, so the channels are copied as-is.
        // The only transformation is stripping any row padding.
        if (pixelStride == 4 && rowStride == WIDTH * 4 && limit >= pixelBytes.size) {
            buffer.rewind()
            buffer.get(pixelBytes, 0, pixelBytes.size)
            return true
        }
        var dst = 0
        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val src = rowStart + x * pixelStride
                if (src + 3 < limit) {
                    pixelBytes[dst] = buffer.get(src)
                    pixelBytes[dst + 1] = buffer.get(src + 1)
                    pixelBytes[dst + 2] = buffer.get(src + 2)
                    pixelBytes[dst + 3] = buffer.get(src + 3)
                } else {
                    pixelBytes[dst] = 0xFF.toByte()
                    pixelBytes[dst + 1] = 0xFF.toByte()
                    pixelBytes[dst + 2] = 0xFF.toByte()
                    pixelBytes[dst + 3] = 0xFF.toByte()
                }
                dst += 4
            }
        }
        return true
    }

    private class ProjectorLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun addObserver(observer: LifecycleObserver) {
            registry.addObserver(observer)
        }

        fun moveToStarted() {
            registry.currentState = Lifecycle.State.STARTED
        }

        fun moveToResumed() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    companion object {
        const val WIDTH = 960
        const val HEIGHT = 540
        const val MIME = "image/jpeg"
        // 960x540 at 120 dpi keeps the same logical map layout as 1280x720
        // at 160 dpi while removing ~44% of the rasterized and encoded pixels.
        private const val DPI = 120
        // Active capture runs at 5 fps. A 10 fps display refresh holds that
        // cadence and short gesture bursts without rendering at 60 fps.
        private const val CAR_DISPLAY_FPS = 10f
        private const val JPEG_QUALITY = 55
        private const val READY_FALLBACK_DELAY_MS = 450L
        private const val FIRST_FRAME_TIMEOUT_MS = 2_500L
        private const val READY_FRAME_DELAY_MS = 80L
        private const val WORKER_JOIN_MS = 600L
        private const val VIRTUAL_DISPLAY_NAME = "LightMapsCarMap"
        private const val TAG = "LightMapsCarMap"
    }
}
