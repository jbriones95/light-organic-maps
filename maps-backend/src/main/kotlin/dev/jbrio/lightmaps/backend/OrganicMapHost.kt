package dev.jbrio.lightmaps.backend

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.MapController
import app.organicmaps.sdk.MapRenderingListener
import app.organicmaps.sdk.MapView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hosts the shared MapView in a container with a native attribution overlay.
 * The overlay stays above the SurfaceView in the Android view hierarchy.
 */
fun mapHostContainer(viewContext: Context, mapView: MapView): FrameLayout {
    val container = FrameLayout(viewContext).apply {
        setBackgroundColor(Color.BLACK)
    }
    (mapView.parent as? ViewGroup)?.removeView(mapView)
    val density = viewContext.resources.displayMetrics.density
    val attribution = TextView(viewContext).apply {
        text = viewContext.getString(R.string.maps_attribution)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        setLineSpacing(0f, 0.95f)
        setBackgroundColor(Color.argb(150, 0, 0, 0))
        setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
    }
    container.addView(
        attribution,
        FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START,
        ).apply {
            setMargins((8 * density).toInt(), 0, 0, (6 * density).toInt())
        },
    )
    attachMapViewWhenLaidOut(container, mapView)
    return container
}

/**
 * Adds [mapView] behind an already laid-out container at its real size. This
 * keeps the first SurfaceView surface at the final viewport instead of
 * creating a tiny surface and immediately resizing it (a visible reinit on the
 * phone and in the projected stream).
 */
internal fun attachMapViewWhenLaidOut(container: FrameLayout, mapView: MapView) {
    fun attach() {
        if (mapView.parent === container) return
        if (!container.isAttachedToWindow || container.width <= 0 || container.height <= 0) return
        val width = container.width
        val height = container.height
        (mapView.parent as? ViewGroup)?.removeView(mapView)
        mapView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        mapView.layout(0, 0, width, height)
        container.addView(
            mapView,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }
    if (container.isAttachedToWindow && container.width > 0 && container.height > 0) {
        attach()
    } else {
        container.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                view: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                if (view.width > 0 && view.height > 0 && view.isAttachedToWindow) {
                    view.removeOnLayoutChangeListener(this)
                    view.post { attach() }
                }
            }
        })
    }
}

/**
 * Owns one Organic Maps [MapView] and binds it to the Host lifecycle for the
 * Compose `AndroidView` that displays it. Creating the host is only valid after
 * [OrganicMapsBackend.state] reports `backendReady`.
 */
class OrganicMapHost(context: Context, private val onGraphicsError: (String) -> Unit = {}) {
    private val owner = HostLifecycleOwner()
    private val destroyed = AtomicBoolean(false)
    private val controller: MapController

    val view: MapView

    init {
        val appContext = context.applicationContext
        OrganicMapsBackend.prepareMapStyle()
        val maps = requireNotNull(OrganicMapsBackend.organicMapsInstance()) {
            "OrganicMapHost created before the maps backend was ready"
        }
        view = MapView(appContext)
        controller = MapController(
            view,
            maps.locationHelper,
            object : MapRenderingListener {
                override fun onRenderingCreated() {
                    OrganicMapsBackend.onRendererCreated()
                }

                override fun onRenderingRestored() = Unit

                override fun onRenderingInitializationFinished() {
                    OrganicMapsBackend.onRendererInitialized()
                }
            },
            {
                onGraphicsError("This phone's graphics could not display the map")
            },
            false,
        )
        owner.addObserver(controller)
        owner.moveToResumed()
        // The native ruler/copyright widget is hidden; Maps draws its own
        // Directions-style attribution overlay in a consistent corner.
        controller.updateBottomWidgetsOffset(10_000, 0)
        // The Organic Maps engine is process-wide. When a new host is created
        // after an Activity recreation or permission screen, the engine already
        // exists and MapView takes its "attach to existing engine" path, which
        // does not repeat onRenderingCreated. Mark the renderer ready here too.
        if (Map.isEngineCreated()) {
            OrganicMapsBackend.onRendererCreated()
        }
    }

    /** Releases the rendering callbacks. Safe to call more than once. */
    fun destroy() {
        if (!destroyed.compareAndSet(false, true)) return
        runCatching { owner.destroy() }
    }

    /** Removes the MapView from its window so ownership of the engine surface can move. */
    fun detachFromWindow() {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private class HostLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun addObserver(observer: LifecycleObserver) {
            registry.addObserver(observer)
        }

        fun moveToResumed() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}

/**
 * Keeps one [OrganicMapHost] for the life of the process, using the application
 * context. Compose's AndroidView is disposed while the Light tool is paused
 * (for example while Light's full-screen keyboard is open) and the Activity may
 * be recreated; reusing the same MapView avoids attaching a second Organic Maps
 * Map instance to the same process-wide engine and losing the rendered surface.
 */
object OrganicMapHostHolder {
    private var host: OrganicMapHost? = null

    /** Returns the single map view, creating it on first use. Main thread only. */
    @Synchronized
    fun acquire(context: Context): MapView {
        val existing = host
        if (existing != null && !existing.view.isAttachedToWindow) {
            (existing.view.parent as? android.view.ViewGroup)?.removeView(existing.view)
            return existing.view
        }
        // The old MapView is still attached to another screen. Detach it
        // first so its SurfaceView can tear down cleanly, then create a fresh
        // host instead of reparenting a live surface between two screens.
        existing?.let { old ->
            (old.view.parent as? android.view.ViewGroup)?.removeView(old.view)
            old.destroy()
        }
        val created = OrganicMapHost(context.applicationContext) { message ->
            OrganicMapsBackend.postNotice(message)
        }
        host = created
        return created.view
    }

    /**
     * Detaches the phone MapView before the car projector attaches its own
     * surface. The shared native engine only has one surface; leaving the phone
     * view in a window lets its later surface destruction detach the car map.
     */
    @Synchronized
    fun detachForProjection() {
        host?.detachFromWindow()
    }
}
