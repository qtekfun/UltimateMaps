package com.alforjadigital.ultimatemaps.auto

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
import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.geo.distanceTo
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import com.alforjadigital.ultimatemaps.core.map.CameraState
import com.alforjadigital.ultimatemaps.core.map.CameraStateStore
import com.alforjadigital.ultimatemaps.core.map.CompassMath
import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.map.MapTheme
import com.alforjadigital.ultimatemaps.core.map.VehicleHeading
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.nav.NavStatus
import com.alforjadigital.ultimatemaps.core.nav.RouteGeometry
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.location.AndroidHeadingSource
import com.alforjadigital.ultimatemaps.map.MapFiles
import com.alforjadigital.ultimatemaps.map.MapLibreEngine
import com.alforjadigital.ultimatemaps.map.PrefsCameraStateStore
import com.alforjadigital.ultimatemaps.nav.CruiseDetector
import com.alforjadigital.ultimatemaps.nav.NavCamera
import com.alforjadigital.ultimatemaps.nav.NavPoseDriver
import com.alforjadigital.ultimatemaps.nav.NavScreenController
import com.alforjadigital.ultimatemaps.nav.NavUi
import com.alforjadigital.ultimatemaps.nav.asDriven
import com.alforjadigital.ultimatemaps.voice.VoiceModule
import kotlin.math.abs
import kotlin.math.log2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Our own map on the car screen: the surface the host gives us becomes a virtual display with a window that holds a second map view.
 * It draws the map with the layers switched on for the phone, the route, the arrow and the warnings; the instructions are the host's templates. The camera is its own (kept in
 * memory), so the phone's last view is not touched. Main thread only.
 */
class CarMap(
    private val car: CarContext,
    private val owner: LifecycleOwner,
    private val scope: CoroutineScope,
    private val screen: NavScreenController,
    private val app: MapasApp,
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
    private var layers: CarLayers? = null
    private var notices: CarNoticeWindow? = null

    private val heading = VehicleHeading()
    private val compass = AndroidHeadingSource(app, place = { place })
    private var compassOn = false
    private var drawnHeading: Float? = null

    /** The driver moved the map: it stays there until they recentre it or, while guiding, for [FREE_MILLIS]. */
    private var free = false
    private var backToCar: Job? = null

    private var width = 0
    private var height = 0
    private var visible = Rect()

    private var place: LatLon? = null
    private var lastNav: NavState? = null
    private var revision = NONE
    private var planShown: RoutePlan? = null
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
            val map = MapLibreEngine(window.context, files, store, theme(), textureMode = true, hazardScale = HAZARD_SCALE)
            val over = CarNoticeWindow(window.context, app)
            over.cover(covered())
            over.attach(window, map.view)
            notices = over
            window.show()
            map.onStart(owner)
            map.onResume(owner)
            presentation = window
            engine = map
            pose = NavPoseDriver(map).also { it.deviceHeading = heading::standing }
            startCompass()
            free = false
            layers = CarLayers(app, scope, map).also { it.start() }
            revision = NONE
            easePending = true
            lastNav = null
            render(screen.ui.value)
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        if (visibleArea.isEmpty) return
        visible = Rect(visibleArea)
        notices?.cover(covered())
        lastNav = null // the camera centres in what is left free: plan it again
        render(screen.ui.value)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = release()

    override fun onDestroy(owner: LifecycleOwner) = release()

    /** Another app is on the car screen: nothing is drawn until ours comes back. */
    override fun onStop(owner: LifecycleOwner) {
        frames?.cancel()
        stopCompass()
    }

    override fun onStart(owner: LifecycleOwner) {
        if (engine != null) startCompass()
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
    fun showPlace(fix: LocationFix) {
        val point = fix.point
        if (!screen.ui.value.active) heading.onCourse(fix.bearingDegrees, (fix.speedMps ?: 0f).toDouble())
        val moved = place?.let { it.distanceTo(point) >= FOLLOW_METERS } ?: true
        place = point
        val map = engine ?: return
        if (screen.ui.value.active) return
        showArrow(map, point)
        if (moved && !free) centre()
    }

    /** The arrow outside a trip; the plain dot while nothing says which way the car faces. */
    private fun showArrow(map: MapLibreEngine, point: LatLon) {
        drawnHeading = heading.now()
        map.setUserHeading(drawnHeading)
        map.showUserLocation(point)
    }

    private fun startCompass() {
        if (compassOn || !VoiceModule.settings(app).settings.value.compassArrow) return
        compassOn = compass.start(::onCompass)
    }

    private fun stopCompass() {
        if (compassOn) compass.stop()
        compassOn = false
        heading.onCompass(null)
    }

    /** Redrawing the map for every degree of noise is not worth it. */
    private fun onCompass(degrees: Float) {
        heading.onCompass(degrees)
        val now = heading.now() ?: return
        if (drawnHeading?.let { abs(CompassMath.delta(it, now)) < TURN_DEGREES } == true) return
        val map = engine ?: return
        if (screen.ui.value.active) {
            val driver = pose ?: return
            if (!driver.usesCompass) return
            drawnHeading = now
            driver.frame(SystemClock.elapsedRealtime())
        } else {
            place?.let { showArrow(map, it) }
        }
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
        val plan = nav.route ?: screen.navigation.route.value
        if (nav.routeRevision != revision || plan !== planShown) {
            planShown = plan
            val line = plan?.geometry.orEmpty()
            map.showRoute(line, fit = false)
            geometry = line.takeIf { it.size >= 2 }?.let(::RouteGeometry)
            driver.setRoute(geometry)
            map.setNavigating(true)
            if (revision == NONE) free = false // a new trip starts at the car
            revision = nav.routeRevision
        }
        if (nav !== lastNav) {
            driver.onFix(nav, SystemClock.elapsedRealtime())
            if (!nav.estimated) nav.asDriven().let { heading.onCourse(it.bearingDegrees, it.speedMps) }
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
            map.setUserHeading(heading.now())
        }
        revision = NONE
        lastNav = null
        easePending = true
        place?.let { showArrow(map, it) }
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
        stopCompass()
        layers?.stop() // before the map: stopping it reports its view once more, and that would wake them up
        layers = null
        notices?.close()
        notices = null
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
        private const val HAZARD_SCALE = 1.5f
        private const val TURN_DEGREES = 3f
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
