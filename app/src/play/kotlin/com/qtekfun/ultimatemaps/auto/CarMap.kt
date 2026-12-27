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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.geo.distanceTo
import com.qtekfun.ultimatemaps.core.map.CameraPadding
import com.qtekfun.ultimatemaps.core.map.CameraState
import com.qtekfun.ultimatemaps.core.map.CameraStateStore
import com.qtekfun.ultimatemaps.core.map.MapTheme
import com.qtekfun.ultimatemaps.core.nav.NavState
import com.qtekfun.ultimatemaps.core.nav.NavStatus
import com.qtekfun.ultimatemaps.core.nav.RouteGeometry
import com.qtekfun.ultimatemaps.core.traffic.TrafficProvider
import com.qtekfun.ultimatemaps.map.MapFiles
import com.qtekfun.ultimatemaps.map.MapLibreEngine
import com.qtekfun.ultimatemaps.map.PrefsCameraStateStore
import com.qtekfun.ultimatemaps.map.TrafficMapLayer
import com.qtekfun.ultimatemaps.nav.CruiseDetector
import com.qtekfun.ultimatemaps.nav.NavCamera
import com.qtekfun.ultimatemaps.nav.NavPoseDriver
import com.qtekfun.ultimatemaps.nav.NavScreenController
import com.qtekfun.ultimatemaps.nav.NavUi
import kotlin.math.log2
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
    private val traffic: TrafficProvider,
    private val trafficWanted: () -> Boolean,
) : SurfaceCallback, DefaultLifecycleObserver {
    private val files = MapFiles(car.applicationContext)
    private val camera = NavCamera()
    private val cruise = CruiseDetector()
    private var geometry: RouteGeometry? = null
    private val store = MemoryCameraStore(PrefsCameraStateStore(car.applicationContext).load())

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var engine: MapLibreEngine? = null
    private var pose: NavPoseDriver? = null
    private var opening: Job? = null
    private var frames: Job? = null
    private var trafficLayer: TrafficMapLayer? = null

    /** The driver moved the map: it stays there until they recentre it or, while guiding, for [FREE_MILLIS]. */
    private var free = false
    private var backToCar: Job? = null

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
            free = false
            val lines = TrafficMapLayer(scope, Dispatchers.IO, traffic, trafficWanted, map::showTraffic)
            trafficLayer = lines
            map.setViewportListener(lines::onViewport)
            lines.start()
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

    /** Another app is on the car screen: nothing is drawn until ours comes back. */
    override fun onStop(owner: LifecycleOwner) {
        frames?.cancel()
    }

    override fun onStart(owner: LifecycleOwner) {
        lastNav = null
        render(screen.ui.value)
    }

    fun onThemeChanged() {
        engine?.setTheme(theme())
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val map = engine ?: return
        moveByHand()
        map.panBy(-distanceX, -distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val map = engine ?: return
        if (scaleFactor <= 0f) return
        moveByHand()
        // The host sends a negative focus when it does not know it.
        val known = focusX >= 0 && focusY >= 0
        map.zoomBy(log2(scaleFactor.toDouble()), focusX.takeIf { known }, focusY.takeIf { known })
    }

    /** The zoom buttons. */
    fun zoom(levels: Double) {
        val map = engine ?: return
        moveByHand()
        map.zoomBy(levels)
    }

    /** Back to the car. */
    fun recenter() {
        backToCar?.cancel()
        free = false
        easePending = true
        lastNav = null
        if (screen.ui.value.active) render(screen.ui.value) else centre()
    }

    private fun moveByHand() {
        free = true
        pose?.release()
        backToCar?.cancel()
        backToCar = scope.launch {
            delay(FREE_MILLIS)
            if (screen.ui.value.active) recenter()
        }
    }

    private fun centre() {
        place?.let { engine?.animateTo(CameraState(it, IDLE_ZOOM, padding = covered())) }
    }

    /** Where the car is while there is no trip. */
    fun showPlace(point: LatLon) {
        val moved = place?.let { it.distanceTo(point) >= FOLLOW_METERS } ?: true
        place = point
        val map = engine ?: return
        if (screen.ui.value.active) return
        map.showUserLocation(point)
        if (moved && !free) centre()
    }

    /** One snapshot of the trip: the line, the arrow and the camera. */
    fun render(ui: NavUi) {
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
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
            geometry = line.takeIf { it.size >= 2 }?.let(::RouteGeometry)
            driver.setRoute(geometry)
            map.setNavigating(true)
            if (revision == NONE) free = false // a new trip starts at the car
            revision = nav.routeRevision
        }
        if (nav !== lastNav) {
            driver.onFix(nav, SystemClock.elapsedRealtime())
            cruise.update(
                SystemClock.elapsedRealtime(), nav.speedMps, nav.nextManeuver?.distanceMeters,
                geometry?.let { CruiseDetector.headingChange(it, nav.traveledMeters) } ?: Double.MAX_VALUE,
                steady = nav.status == NavStatus.ON_ROUTE && !nav.estimated && !nav.inTunnel,
            )
            if (!free) {
                val target = camera.target(nav, mode3d = ui.view3d, screenHeightPx = height, covered = covered())
                driver.retarget(target, transition = easePending, current = map.cameraState())
                easePending = false
            }
            lastNav = nav
        }
        startFrames(driver)
    }

    private fun leaveTrip(map: MapLibreEngine, driver: NavPoseDriver) {
        frames?.cancel()
        driver.reset()
        camera.forget()
        cruise.reset()
        geometry = null
        if (revision != NONE) {
            free = false
            map.clearRoute()
            map.setNavigating(false)
            map.setUserHeading(null)
        }
        revision = NONE
        lastNav = null
        easePending = true
        place?.let(map::showUserLocation)
        if (!free) centre()
    }

    /** Glides the arrow and the camera between fixes; ends by itself when nothing moves. */
    private fun startFrames(driver: NavPoseDriver) {
        if (frames?.isActive == true) return
        frames = scope.launch {
            while (driver.needsFrames(SystemClock.elapsedRealtime())) {
                driver.frame(SystemClock.elapsedRealtime())
                delay(if (cruise.cruising) CRUISE_FRAME_MILLIS else FRAME_MILLIS)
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
        backToCar?.cancel()
        trafficLayer?.stop()
        trafficLayer = null
        engine?.let {
            it.setViewportListener(null) // stopping the map reports its view once more, and that would wake the traffic layer up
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
        /** Drawing the map is what a trip in the car costs most: 20 redraws a second, and 10 on a straight fast road. */
        private const val FRAME_MILLIS = 50L
        private const val CRUISE_FRAME_MILLIS = 100L
        private const val NONE = -1
        private const val FREE_MILLIS = 20_000L
        private const val FOLLOW_METERS = 10.0

        /** What the host's cards cover of a [width] x [height] surface, given the rectangle it leaves free. */
        fun coveredPadding(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int) = CameraPadding(
            left.coerceIn(0, width), top.coerceIn(0, height),
            (width - right).coerceIn(0, width), (height - bottom).coerceIn(0, height),
        )
    }
}
