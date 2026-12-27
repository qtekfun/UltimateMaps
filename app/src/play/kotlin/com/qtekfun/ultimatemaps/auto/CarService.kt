package com.qtekfun.ultimatemaps.auto

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.qtekfun.ultimatemaps.MapasApp
import com.qtekfun.ultimatemaps.core.cameras.AlertBannerState
import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.nav.NavTrip
import com.qtekfun.ultimatemaps.core.routing.RouteRequest
import com.qtekfun.ultimatemaps.core.search.OnlineSearch
import com.qtekfun.ultimatemaps.link.LinkHandler
import com.qtekfun.ultimatemaps.link.LinkOutcome
import com.qtekfun.ultimatemaps.link.toPlaceInfo
import com.qtekfun.ultimatemaps.nav.CoMapsGuidedRouteBackend
import com.qtekfun.ultimatemaps.nav.RouteAdvice
import com.qtekfun.ultimatemaps.nav.RouteFailure
import com.qtekfun.ultimatemaps.nav.RouteFailureKind
import com.qtekfun.ultimatemaps.nav.RouteFailureMessages
import com.qtekfun.ultimatemaps.nav.RouteRunner
import com.qtekfun.ultimatemaps.nav.planGuidedRoute
import com.qtekfun.ultimatemaps.places.PlacesService
import com.qtekfun.ultimatemaps.places.openPlacesService
import com.qtekfun.ultimatemaps.platform.PlatformServices
import com.qtekfun.ultimatemaps.search.CoMapsSearchBackend
import com.qtekfun.ultimatemaps.search.DirectoryInstalledRegions
import com.qtekfun.ultimatemaps.search.PrefsHistorySettings
import com.qtekfun.ultimatemaps.search.PrefsPlaceLanguageStore
import com.qtekfun.ultimatemaps.voice.VoiceModule
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The door for the Android Auto app (Google's, on the same phone), which draws our templates on the car screen. Only its known
 * signatures may bind; a debug build also accepts any host, for the desktop simulator.
 */
class CarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
        }

    @Deprecated("The library's own replacement calls this one", ReplaceWith("onCreateSession(sessionInfo)"))
    override fun onCreateSession(): Session = CarSession()
}

/**
 * One connection to a car. The trip itself is the app's ([MapasApp.navScreen]): this only shows it, so a trip started on the phone
 * appears in the car, and unplugging the car leaves the phone guiding.
 */
class CarSession : Session(), CarActions {
    private val app get() = carContext.applicationContext as MapasApp
    private val templates by lazy { CarTemplates(carContext) }
    private val location by lazy { PlatformServices.locationSource(app) }
    private val runner = RouteRunner(Dispatchers.IO)
    private val finder by lazy {
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        val language = PrefsPlaceLanguageStore(app)
        val online = PlatformServices.onlineGeocoder(app.networkPolicy, app.onlineSearchSettings, version) {
            OnlineSearch.photonLanguage(language.preference, Locale.getDefault())
        }
        CarSearch(Dispatchers.IO, DirectoryInstalledRegions(File(app.filesDir, "maps-core")), CoMapsSearchBackend(app), app.coreLock, online)
    }
    private var map: CarMap? = null
    private var reported = false

    /** The warnings shown so far; the last one is the id of the next to replace. */
    internal var alerts = 0
        private set
    private var leaving: Job? = null
    private var locating = false

    /** The desktop simulator and Google's reviewers ask for a simulated drive; a real car never does. */
    private var simulate = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = connect()

            override fun onStart(owner: LifecycleOwner) {
                refreshLocation()
                location.lastKnown()?.let { map?.showPlace(it.point) }
            }

            override fun onStop(owner: LifecycleOwner) = refreshLocation()

            override fun onDestroy(owner: LifecycleOwner) {
                // The host ends the navigation of an app that goes away by itself; the phone goes on guiding.
                carContext.getCarService(NavigationManager::class.java).let {
                    if (reported) it.navigationEnded()
                    it.clearNavigationManagerCallback()
                }
            }
        })
    }

    /** Our own fixes, only for the dot on the map: not behind another app, nor on a trip, which already has its own. */
    private fun refreshLocation() {
        val want = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !app.navScreen.ui.value.active && hasLocationPermission()
        if (want == locating) return
        locating = want
        if (want) location.start { fix -> lifecycleScope.launch { map?.showPlace(fix.point) } } else location.stop()
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val home = CarHomeScreen(carContext, this, templates)
        val asked = screenFor(intent)
        if (asked == null && guidance() == null) return home
        carContext.getCarService(ScreenManager::class.java).push(home)
        if (asked != null) return asked
        return CarDriveScreen(carContext, this, templates)
    }

    /** "Navigate to…" said to the car's assistant, or a place sent by another app while we are already open. */
    override fun onNewIntent(intent: Intent) {
        val asked = screenFor(intent) ?: return
        val screens = carContext.getCarService(ScreenManager::class.java)
        screens.popToRoot()
        screens.push(asked)
    }

    /** A new destination replaces the trip in progress; a search in words does not interrupt it. */
    private fun screenFor(intent: Intent): Screen? = when (val link = LinkHandler.classify(intent.dataString, null)) {
        is LinkOutcome.ShowPlace -> {
            if (guidance() != null) stop()
            CarRouteScreen(carContext, this, templates, link.point, link.toPlaceInfo().name)
        }
        is LinkOutcome.Search -> if (guidance() == null) CarSearchScreen(carContext, this, templates, link.query) else null
        else -> null
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        map?.onThemeChanged()
    }

    private fun connect() {
        val drawn = CarMap(
            carContext, this, lifecycleScope, app.navScreen, app.trafficProvider,
            trafficWanted = { app.trafficProvider.enabled && app.trafficSettings.mapLayer },
        )
        map = drawn
        lifecycle.addObserver(drawn)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(drawn)
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(object : NavigationManagerCallback {
            // Another app starts guiding in the car: two voices at once would be worse than none.
            override fun onStopNavigation() {
                reported = false // the library already took the trip as ended: reporting it again without a new start throws
                stop()
            }

            override fun onAutoDriveEnabled() {
                simulate = true
            }
        })
        lifecycleScope.launch { app.navScreen.ui.collect { drawn.render(it) } }
        lifecycleScope.launch { app.navScreen.ui.map { it.active }.distinctUntilChanged().collect { refreshLocation() } }
        lifecycleScope.launch(Dispatchers.Main) {
            var before: AlertBannerState? = null
            app.alertBanner.state.collect { now ->
                if (now != null && CarAlerts.isNew(before, now)) warn(now)
                before = now
            }
        }
        // Posted, not run now: the library adds the first screen after this, and a trip already in progress needs it.
        lifecycleScope.launch(Dispatchers.Main) {
            var shown: CarGuidance? = null
            app.navScreen.ui.collect {
                val now = guidance()
                if (now != shown) {
                    show(now)
                    shown = now
                    delay(REFRESH_MILLIS) // the state is conflated: the latest one is read after the pause
                }
            }
        }
    }

    /** A camera ahead, over the guidance card: the phone's own notice cannot be seen in the car. */
    private fun warn(alert: AlertBannerState) {
        if (carContext.getCarService(ScreenManager::class.java).run { stackSize > 0 && top !is CarDriveScreen }) return
        carContext.getCarService(AppManager::class.java).showAlert(templates.alert(++alerts, alert, units()))
    }

    /** Puts the right screen on top and tells the host about the trip. */
    private fun show(now: CarGuidance?) {
        val screens = carContext.getCarService(ScreenManager::class.java)
        val manager = carContext.getCarService(NavigationManager::class.java)
        val driving = screens.top is CarDriveScreen
        if (now?.notice != CarNotice.ARRIVED) {
            leaving?.cancel()
        } else if (leaving?.isActive != true) {
            // The host hides the buttons after a few seconds: without this the car stays on "you have arrived".
            leaving = lifecycleScope.launch {
                delay(ARRIVAL_MILLIS)
                if (guidance()?.notice == CarNotice.ARRIVED) stop()
            }
        }
        if (now == null) {
            if (reported) manager.navigationEnded()
            reported = false
            if (driving) screens.popToRoot()
            return
        }
        if (now.notice == CarNotice.ARRIVED) {
            if (reported) manager.navigationEnded()
            reported = false
        } else {
            if (!reported) manager.navigationStarted()
            reported = true
            try {
                manager.updateTrip(templates.trip(now))
            } catch (_: IllegalStateException) {
                reported = false // another app took over the guidance just now; its callback to us is on the way
            }
        }
        if (driving) {
            screens.top.invalidate()
        } else {
            screens.popToRoot()
            screens.push(CarDriveScreen(carContext, this, templates))
        }
    }

    // --- CarActions ---

    override fun position(): LatLon? = app.navScreen.ui.value.nav?.position ?: location.lastKnown()?.point

    override fun hasLocationPermission(): Boolean =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { carContext.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override suspend fun places(limit: Int): List<CarPlace> {
        val near = position()
        return withPlaces(emptyList()) { CarPlaces.load(it, near, limit) }
    }

    private suspend fun <T> withPlaces(otherwise: T, use: (PlacesService) -> T): T = withContext(Dispatchers.IO) {
        runCatching {
            val service = openPlacesService(app)
            try {
                use(service)
            } finally {
                service.close()
            }
        }.getOrDefault(otherwise)
    }

    override suspend fun search(query: String, limit: Int, submitted: Boolean) = finder.text(query, position(), limit, submitted)

    override suspend fun category(name: String, limit: Int) = finder.category(name, position(), limit)

    override suspend fun recentSearches(limit: Int): List<String> =
        if (PrefsHistorySettings(app).enabled) withPlaces(emptyList()) { it.recentSearches(limit) } else emptyList()

    override suspend fun rememberSearch(query: String) {
        // The screen that asks may close at once; the write is short and must finish.
        if (PrefsHistorySettings(app).enabled) withContext(NonCancellable) { withPlaces(Unit) { it.addSearch(query) } }
    }

    override fun distance(meters: Double) = CarDistance.of(meters, units())

    private fun units() = VoiceModule.settings(app).settings.value.units.resolve(Locale.getDefault())

    override fun zoom(levels: Double) {
        map?.zoom(levels)
    }

    override fun recenter() {
        map?.recenter()
    }

    override suspend fun drive(from: LatLon, to: LatLon): String? {
        val request = RouteRequest(from, to, options = VoiceModule.settings(app).settings.value.routeOptions())
        val run = planGuidedRoute(
            request, Dispatchers.IO, DirectoryInstalledRegions(File(app.filesDir, "maps-core")), CoMapsGuidedRouteBackend(app), runner, app.coreLock,
        )
        val plan = run.plan
        if (plan != null && app.navScreen.begin(plan, emptyList(), NavTrip(request.profile, request.options), simulate)) return null
        return RouteFailureMessages.of(carContext, run.failure ?: RouteFailure(RouteFailureKind.INTERNAL, RouteAdvice.RETRY), catalog = null)
    }

    override fun guidance(): CarGuidance? =
        CarGuidance.of(app.navScreen.ui.value, units())

    override fun stop() = app.navScreen.stop()

    override fun setVoice(on: Boolean) = app.navScreen.setVoice(on)

    private companion object {
        /** The host allows about one refresh a second. */
        const val REFRESH_MILLIS = 1_000L

        /** How long "you have arrived" stays before the car goes back to the list of places. */
        const val ARRIVAL_MILLIS = 10_000L
    }
}
