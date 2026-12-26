package com.qtekfun.ultimatemaps.auto

import android.app.Presentation
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.map.CameraPadding
import com.qtekfun.ultimatemaps.core.map.CameraState
import com.qtekfun.ultimatemaps.core.map.CameraStateStore
import com.qtekfun.ultimatemaps.core.map.MapTheme
import com.qtekfun.ultimatemaps.core.nav.NavState
import com.qtekfun.ultimatemaps.core.nav.RouteGeometry
import com.qtekfun.ultimatemaps.map.MapFiles
import com.qtekfun.ultimatemaps.map.MapLibreEngine
import com.qtekfun.ultimatemaps.map.PrefsCameraStateStore
import com.qtekfun.ultimatemaps.nav.NavCamera
import com.qtekfun.ultimatemaps.nav.NavPoseDriver
import com.qtekfun.ultimatemaps.nav.NavScreenController
import com.qtekfun.ultimatemaps.nav.NavUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Our own map on the car screen: the surface the host gives us becomes a virtual display with a window that holds a second map view.
 * It draws only the map, the route and the arrow; the instructions are the host's templates. The camera is its own (kept in
 * memory), so the phone's last view is not touched. Main thread only.
 */
class CarMap(
    private val car: CarContext,
    private val owner: LifecycleOwner,
    private val scope: CoroutineScope,
    private val screen: NavScreenController,
) : SurfaceCallback, DefaultLifecycleObserver {
    private val files = MapFiles(car.applicationContext)
    private val camera = NavCamera()
    private val store = MemoryCameraStore(PrefsCameraStateStore(car.applicationContext).load())

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var engine: MapLibreEngine? = null
    private var pose: NavPoseDriver? = null
    private var opening: Job? = null
    private var frames: Job? = null

    private var width = 0
    private var height = 0
    private var visible = Rect()

    private var place: LatLon? = null
    private var lastNav: NavState? = null
    private var revision = NONE
    private var easePending = true

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        release()
        val surface = surfaceContainer.surface ?: return
        width = surfaceContainer.width
        height = surfaceContainer.height
        if (width <= 0 || height <= 0) return
        val created = car.getSystemService(DisplayManager::class.java)
            .createVirtualDisplay(DISPLAY_NAME, width, height, surfaceContainer.dpi, surface, 0) ?: return
        display = created
        opening = scope.launch {
            withContext(Dispatchers.IO) { runCatching { files.install() } } // the phone app may never have been opened
            val window = Presentation(car, created.display)
            val map = MapLibreEngine(window.context, files, store, theme(), textureMode = true)
            window.setContentView(map.view)
            window.show()
            map.onStart(owner)
            map.onResume(owner)
            presentation = window
            engine = map
            pose = NavPoseDriver(map)
            revision = NONE
            easePending = true
            lastNav = null
            render(screen.ui.value)
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        if (visibleArea.isEmpty) return
        visible = Rect(visibleArea)
        lastNav = null // the camera centres in what is left free: plan it again
        render(screen.ui.value)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = release()

    override fun onDestroy(owner: LifecycleOwner) = release()

    fun onThemeChanged() {
        engine?.setTheme(theme())
    }

    /** Where the car is while there is no trip. */
    fun showPlace(point: LatLon) {
        val first = place == null
        place = point
        val map = engine ?: return
        if (screen.ui.value.active) return
        map.showUserLocation(point)
        if (first) map.animateTo(CameraState(point, IDLE_ZOOM, padding = covered()))
    }

    /** One snapshot of the trip: the line, the arrow and the camera. */
    fun render(ui: NavUi) {
        val map = engine ?: return
        val driver = pose ?: return
        val nav = ui.nav
        if (!ui.active || nav == null) {
            if (revision != NONE || lastNav != null || !ui.active) leaveTrip(map, driver)
            return
        }
        if (nav.routeRevision != revision) {
            val line = screen.navigation.route.value?.geometry.orEmpty()
            map.showRoute(line, fit = false)
            driver.setRoute(line.takeIf { it.size >= 2 }?.let(::RouteGeometry))
            map.setNavigating(true)
            revision = nav.routeRevision
        }
        if (nav !== lastNav) {
            driver.onFix(nav, SystemClock.elapsedRealtime())
            val target = camera.target(nav, mode3d = ui.view3d, screenHeightPx = height, covered = covered())
            driver.retarget(target, transition = easePending, current = map.cameraState())
            easePending = false
            lastNav = nav
        }
        startFrames(driver)
    }

    private fun leaveTrip(map: MapLibreEngine, driver: NavPoseDriver) {
        frames?.cancel()
        driver.reset()
        camera.forget()
        if (revision != NONE) {
            map.clearRoute()
            map.setNavigating(false)
            map.setUserHeading(null)
        }
        revision = NONE
        lastNav = null
        easePending = true
        place?.let {
            map.showUserLocation(it)
            map.animateTo(CameraState(it, IDLE_ZOOM, padding = covered()))
        }
    }

    /** Glides the arrow and the camera between fixes; ends by itself when nothing moves. */
    private fun startFrames(driver: NavPoseDriver) {
        if (frames?.isActive == true) return
        frames = scope.launch {
            while (driver.needsFrames(SystemClock.elapsedRealtime())) {
                driver.frame(SystemClock.elapsedRealtime())
                delay(FRAME_MILLIS)
            }
        }
    }

    private fun covered(): CameraPadding {
        if (visible.isEmpty) return CameraPadding.NONE
        return coveredPadding(width, height, visible.left, visible.top, visible.right, visible.bottom)
    }

    private fun theme() = if (car.isDarkMode) MapTheme.DARK else MapTheme.LIGHT

    private fun release() {
        opening?.cancel()
        frames?.cancel()
        engine?.let {
            it.onPause(owner)
            it.onStop(owner)
            it.close()
        }
        engine = null
        pose = null
        presentation?.dismiss()
        presentation = null
        display?.release()
        display = null
    }

    private class MemoryCameraStore(private var state: CameraState?) : CameraStateStore {
        override fun load() = state
        override fun save(state: CameraState) {
            this.state = state
        }
    }

    companion object {
        private const val DISPLAY_NAME = "UltimateMaps car"
        private const val IDLE_ZOOM = 14.0
        private const val FRAME_MILLIS = 33L
        private const val NONE = -1

        /** What the host's cards cover of a [width] x [height] surface, given the rectangle it leaves free. */
        fun coveredPadding(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int) = CameraPadding(
            left.coerceIn(0, width), top.coerceIn(0, height),
            (width - right).coerceIn(0, width), (height - bottom).coerceIn(0, height),
        )
    }
}
