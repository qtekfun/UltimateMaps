package com.alforjadigital.ultimatemaps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatemaps.cameras.CameraAlertBanner
import com.alforjadigital.ultimatemaps.cameras.LocalAlertBanner
import com.alforjadigital.ultimatemaps.cameras.LocalIncidentBanner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.map.CameraState
import com.alforjadigital.ultimatemaps.core.map.MapTheme
import com.alforjadigital.ultimatemaps.link.LinkHandler
import com.alforjadigital.ultimatemaps.link.LinkOutcome
import com.alforjadigital.ultimatemaps.link.ShortLinkResult
import com.alforjadigital.ultimatemaps.link.pinPoint
import com.alforjadigital.ultimatemaps.core.map.AvailableLocationSource
import com.alforjadigital.ultimatemaps.platform.PlatformServices
import com.alforjadigital.ultimatemaps.map.MapFiles
import com.alforjadigital.ultimatemaps.map.MapLibreEngine
import com.alforjadigital.ultimatemaps.map.PrefsCameraStateStore
import com.alforjadigital.ultimatemaps.nav.NavHost
import com.alforjadigital.ultimatemaps.regions.RegionsActivity
import com.alforjadigital.ultimatemaps.settings.SettingsActivity
import com.alforjadigital.ultimatemaps.ui.MapScreen
import com.alforjadigital.ultimatemaps.ui.MapScreenState
import com.alforjadigital.ultimatemaps.ui.Notice
import com.alforjadigital.ultimatemaps.link.toPlaceInfo
import com.alforjadigital.ultimatemaps.search.PanelHost
import com.alforjadigital.ultimatemaps.ui.fold.FoldPosture
import com.alforjadigital.ultimatemaps.ui.fold.LocalFoldFeature
import com.alforjadigital.ultimatemaps.ui.fold.WindowManagerFoldPosture
import com.alforjadigital.ultimatemaps.ui.theme.MapasTheme
import com.alforjadigital.ultimatemaps.cameras.HazardDescriber
import com.alforjadigital.ultimatemaps.cameras.HazardsEnv

class MainActivity : ComponentActivity() {
    private val state = MapScreenState()
    private lateinit var files: MapFiles
    private lateinit var engine: MapLibreEngine
    private lateinit var location: AvailableLocationSource
    private var centerOnNextFix = false

    /** The phone's compass: the last heading and when it arrived (SystemClock.elapsedRealtime). Null/old: not available. */
    private var compassHeading: Float? = null
    private var compassAt = 0L
    private var started = false
    private var lastPoint: LatLon? = null

    private fun compassOn() = com.alforjadigital.ultimatemaps.voice.VoiceModule.settings(this).settings.value.compassArrow

    private fun freshCompass(): Float? =
        compassHeading?.takeIf { compassOn() && android.os.SystemClock.elapsedRealtime() - compassAt < COMPASS_FRESH_MILLIS }

    private var compassRunning = false
    private var shownHeading: Float? = null

    /**
     * The compass runs only while something shows it: a navigation (the arrow turns by it while the vehicle stands) or the map's own
     * dot (an arrow that follows the phone's direction). With no position there is nothing to turn, so the sensor stays off.
     */
    private fun updateCompass() {
        val app = application as MapasApp
        val want = compassOn() && started && (navHost.active || (state.locating && lastPoint != null))
        if (!want) {
            if (compassRunning) app.headingSource.stop()
            compassRunning = false
            compassHeading = null
            shownHeading = null
            if (!compassOn() && !navHost.active) engine.setUserHeading(null)
            return
        }
        if (compassRunning) return
        compassRunning = app.headingSource.start { h ->
            compassHeading = h
            compassAt = android.os.SystemClock.elapsedRealtime()
            if (navHost.active) {
                navHost.onDeviceHeadingChanged()
            } else lastPoint?.let { // the map's own dot becomes an arrow that follows the phone's direction
                // A redraw of the whole map for every degree of sensor noise is not worth it: the dot's arrow moves in steps of a few degrees.
                val shown = shownHeading
                if (shown != null && kotlin.math.abs(com.alforjadigital.ultimatemaps.core.map.CompassMath.delta(shown, h)) < IDLE_COMPASS_MIN_DEGREES) return@let
                shownHeading = h
                engine.setUserHeading(h)
                engine.showUserLocation(it)
            }
        }
    }

    private lateinit var panel: PanelHost
    private lateinit var navHost: NavHost

    /** The movement hint's permission (`play` flavor only), asked once per run when a transit trip starts; the trip works either way. */
    private var movementPermissionAsked = false
    private val movementPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) (application as MapasApp).transitTripRestartHint()
    }

    private fun askMovementPermissionOnce() {
        val permission = (application as MapasApp).movementHint.permission ?: return
        if (movementPermissionAsked || checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        movementPermissionAsked = true
        movementPermissionLauncher.launch(permission)
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        (application as MapasApp).refreshCameraAlerts() // free-driving alerts need the permission too
        if (grants.values.any { it }) startLocation() else state.notice = Notice.LocationDenied
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        files = MapFiles(this)
        location = PlatformServices.locationSource(this)
        // The engine is built before the first composition so the first frame shows the last saved camera.
        engine = MapLibreEngine(
            context = this,
            files = files,
            store = PrefsCameraStateStore(this),
            initialTheme = if (isNight()) MapTheme.DARK else MapTheme.LIGHT,
            onCameraIdle = state::onCamera,
        )
        lifecycle.addObserver(engine)
        // The navigation voice prompts use the media volume: the volume keys must control it.
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        val app = application as MapasApp
        panel = PanelHost(
            this, engine, state,
            fuelRepository = app.fuel.repository,
            fuelSettings = app.fuelSettings,
            fuelName = { id -> com.alforjadigital.ultimatemaps.fuel.FuelNames.name(this, id) },
            hazards = HazardsEnv(
                app.cameraSettings.settings, app.cameraData.repository, app.incidents.repository,
                HazardDescriber(this, app.cameraData.repository, app.incidents.repository),
            ),
            chargers = com.alforjadigital.ultimatemaps.chargers.ChargersEnv(app.chargerSettings.settings, app.chargerData.repository),
            trails = com.alforjadigital.ultimatemaps.trails.TrailsEnv(app.routeSettings.settings, app.routeData.repository),
            bikeShare = com.alforjadigital.ultimatemaps.bikeshare.BikeShareEnv(app.bikeShareSettings.settings, app.bikeShareData.repository, live = app.bikeAvailability::availability),
            navScreen = app.navScreen,
        )
        navHost = NavHost(
            this, engine, app.navScreen,
            coveredPx = { state.windowLayout.coveredPadding(resources.displayMetrics.density) },
        )
        // Low-emission zones: drawn under the route line while the switch and the map toggle are on.
        com.alforjadigital.ultimatemaps.zbe.ZbeMapLayer(lifecycleScope, app.zbeData.repository, app.zbeSettings.settings, engine::showLowEmissionZones).start()
        panel.onRequestLocation = ::onLocate
        state.onToggleTraffic = {
            app.trafficSettings.mapLayer = !app.trafficSettings.mapLayer
            syncTrafficButton()
            panel.refreshTraffic()
        }
        state.onOpenMaps = { startActivity(Intent(this, RegionsActivity::class.java)) }
        state.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        state.onCamera(engine.cameraState())

        // The fold (hinge position, half-open): read while the activity is started; the layout follows it without recreating anything.
        val posture: FoldPosture = WindowManagerFoldPosture(this, this)
        setContent {
            val dark = isSystemInDarkTheme()
            val fold by posture.feature.collectAsState()
            LaunchedEffect(dark) { engine.setTheme(if (dark) MapTheme.DARK else MapTheme.LIGHT) }
            val navUi by navHost.uiState()
            val tripUi by app.transitTrip.ui.collectAsState()
            LaunchedEffect(tripUi.active) { if (tripUi.active) askMovementPermissionOnce() }
            LaunchedEffect(navUi.active) { updateCompass() } // the sensor is only registered while a navigation or the map's dot shows it
            CompositionLocalProvider(
                LocalAlertBanner provides app.alertBanner.state, LocalIncidentBanner provides app.incidentBanner,
                LocalFoldFeature provides fold,
                com.alforjadigital.ultimatemaps.zbe.LocalZbeBanner provides app.zbeBanner,
            ) {
            MapasTheme(darkTheme = dark) {
                MapScreen(
                    state = state, onLocate = ::onLocate, onResetNorth = engine::resetNorth, sheetPanel = { panel.Content() },
                    navigating = navUi.active || tripUi.active, navSheet = panel.cardOverNavigation, overlay = {
                        navHost.Overlay(dark)
                        com.alforjadigital.ultimatemaps.transit.follow.TransitTripOverlay(app.transitTrip, dark, panel.tripFraming) { legs -> engine.showTransitItinerary(legs, fit = false) }
                        // Driving without a navigation: the same alert, under the map controls (the navigation screen draws its own).
                        // Weather warning (AEMET) at the centre of the view: draws nothing unless the feature is on and a warning applies.
                        if (!navUi.active && state.cameraKnown) com.alforjadigital.ultimatemaps.weather.WeatherChip(
                            app.weatherAlerts, { com.alforjadigital.ultimatemaps.core.geo.LatLon.ofOrNull(state.centerLatitude, state.centerLongitude) },
                            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars)
                                .padding(start = com.alforjadigital.ultimatemaps.ui.LocalSidePanelReserve.current, top = 52.dp),
                        )
                        if (!navUi.active) CameraAlertBanner(
                            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars)
                                .padding(start = com.alforjadigital.ultimatemaps.ui.LocalSidePanelReserve.current, top = 96.dp),
                        )
                    },
                ) {
                    AndroidView(factory = { engine.view }, modifier = Modifier.fillMaxSize())
                }
            }
            }
        }
        if (savedInstanceState == null) {
            handleLink(intent)
            panel.handleShortcut(intent?.action)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLink(intent)
        panel.handleShortcut(intent.action)
    }

    /** The traffic button follows the Settings (switch on, key stored) and the layer's own switch; read again whenever the map comes back. */
    private fun syncTrafficButton() {
        val app = application as MapasApp
        state.trafficAvailable = app.trafficProvider.enabled
        state.trafficShown = app.trafficSettings.mapLayer
    }

    override fun onStart() {
        super.onStart()
        syncTrafficButton()
        state.hasTiles = files.pmtilesList().isNotEmpty()
        panel.onStart()
        panel.refreshTraffic() // the Settings may have changed the switch, the key or the layer
        engine.refreshTilesIfChanged() // back from "Maps" with a region downloaded or deleted
        (application as MapasApp).navScreen.refreshResumable() // a trip interrupted by the process dying
        (application as MapasApp).transitTrip.refreshResumable() // the same for a step-by-step transit trip
        if (state.locating && hasLocationPermission()) startLocation()
        started = true
        navHost.setDeviceHeading(::freshCompass)
        updateCompass()
    }

    override fun onDestroy() {
        panel.onDestroy()
        super.onDestroy()
    }

    override fun onStop() {
        location.stop() // no background location in the viewer; navigation will use a foreground service
        started = false
        updateCompass()
        super.onStop()
    }

    // --- Links (RF-11) ---

    /** The expansion of a shortened link that is in flight; a newer link replaces it. */
    private var shortLinkJob: kotlinx.coroutines.Job? = null

    private val shortLinkResolver by lazy { PlatformServices.shortLinkResolver((application as MapasApp).networkPolicy) }

    /**
     * An incoming link: `ACTION_VIEW` of a map URL or `geo:`, or `ACTION_SEND` of text that contains one (Google Maps, a browser
     * or any app's "Share" > UltimateMaps). Both end in the same place card as a search result.
     */
    private fun handleLink(intent: Intent?) {
        val outcome = when (intent?.action) {
            Intent.ACTION_VIEW, ACTION_CAR_NAVIGATE -> LinkHandler.classify(intent.dataString, null)
            Intent.ACTION_SEND ->
                if (intent.type?.startsWith("text/") == true) LinkHandler.handleShared(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
                else return
            else -> return
        }
        shortLinkJob?.cancel()
        apply(outcome)
    }

    private fun apply(result: LinkOutcome) {
        engine.showPin(result.pinPoint()) // always replaces (or clears) the pin of the previous link
        when (val outcome = result) {
            is LinkOutcome.ShowPlace -> {
                // The same card as a search result (Save, Route, Share, Home/Work); it also moves the map and clears the notice.
                panel.showLinkPlace(outcome.toPlaceInfo(), (outcome.zoom ?: DEFAULT_LINK_ZOOM).coerceIn(0.0, 22.0))
            }
            is LinkOutcome.Search -> {
                outcome.near?.let { engine.animateTo(CameraState(it, (outcome.zoom ?: DEFAULT_LINK_ZOOM).coerceIn(0.0, 22.0))) }
                // Offline search runs as if the text had been typed in the search box. With no region installed
                // (known only after the first scan) a neutral notice says the link could only move the map.
                state.notice = if (panel.search.state.regionsAvailable == false) Notice.Search(outcome.query) else null
                panel.runLinkSearch(outcome.query)
            }
            is LinkOutcome.ShortLink -> resolveShortLink(outcome)
            LinkOutcome.ShortLinkNotResolved -> state.notice = Notice.ShortLink
            LinkOutcome.Unrecognized -> state.notice = Notice.Unrecognized
        }
    }

    /** Expands a short link (play flavor, through NetworkPolicy), then handles the long link like any other. */
    private fun resolveShortLink(link: LinkOutcome.ShortLink) {
        state.notice = Notice.ShortLinkResolving
        shortLinkJob = lifecycleScope.launch {
            when (val r = shortLinkResolver.expand(link.url)) {
                is ShortLinkResult.Expanded -> {
                    val next = LinkHandler.classify(r.url, link.name)
                    // A resolved link that is still short, or not a place, is not worth another round trip.
                    apply(if (next is LinkOutcome.ShortLink) LinkOutcome.Unrecognized else next)
                }
                ShortLinkResult.Unavailable -> state.notice = Notice.ShortLink
                ShortLinkResult.Offline -> state.notice = Notice.ShortLinkOffline
                ShortLinkResult.Failed -> state.notice = Notice.ShortLinkFailed
            }
        }
    }

    // --- Location ---

    private fun onLocate() {
        when {
            !location.isAvailable -> state.notice = Notice.LocationUnavailable
            hasLocationPermission() -> {
                centerOnNextFix = true
                startLocation()
            }
            else -> {
                centerOnNextFix = true
                permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }
    }

    private fun startLocation() {
        state.locating = true
        location.lastKnown()?.let { onFix(it.point) }
        location.start { fix ->
            (application as MapasApp).recording.onFix(fix) // only queued while a recording is running
            onFix(fix.point)
        }
    }

    private fun onFix(point: LatLon) {
        val first = lastPoint == null
        lastPoint = point
        if (first) updateCompass() // there is a dot to turn now
        (application as MapasApp).lastKnownPlace = point
        panel.userLocation = point
        if (navHost.active) return // while navigating the map shows the follower's position and camera
        engine.showUserLocation(point)
        if (centerOnNextFix) {
            centerOnNextFix = false
            engine.animateTo(CameraState(point, maxOf(engine.cameraState().zoom, 15.0)))
        }
    }

    private fun hasLocationPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isNight() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private companion object {
        /** `CarContext.ACTION_NAVIGATE`: "navigate to…" said to the assistant while the phone is not in a car. */
        const val ACTION_CAR_NAVIGATE = "androidx.car.app.action.NAVIGATE"

        /** A compass reading older than this is not shown (the sensor stopped, the screen was off). */
        const val COMPASS_FRESH_MILLIS = 3_000L

        /** The idle map's arrow follows the compass in steps of at least this many degrees (each step redraws the map). */
        const val IDLE_COMPASS_MIN_DEGREES = 4f
        const val DEFAULT_LINK_ZOOM = 15.0
    }
}
