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
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.qtekfun.ultimatemaps.MapasApp
import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.nav.NavTrip
import com.qtekfun.ultimatemaps.core.routing.RouteRequest
import com.qtekfun.ultimatemaps.nav.CoMapsGuidedRouteBackend
import com.qtekfun.ultimatemaps.nav.RouteFailure
import com.qtekfun.ultimatemaps.nav.RouteFailureKind
import com.qtekfun.ultimatemaps.nav.RouteAdvice
import com.qtekfun.ultimatemaps.nav.RouteFailureMessages
import com.qtekfun.ultimatemaps.nav.RouteRunner
import com.qtekfun.ultimatemaps.nav.planGuidedRoute
import com.qtekfun.ultimatemaps.places.openPlacesService
import com.qtekfun.ultimatemaps.platform.PlatformServices
import com.qtekfun.ultimatemaps.search.DirectoryInstalledRegions
import com.qtekfun.ultimatemaps.voice.VoiceModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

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
    private var map: CarMap? = null
    private var reported = false

    /** The desktop simulator and Google's reviewers ask for a simulated drive; a real car never does. */
    private var simulate = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = connect()

            override fun onStart(owner: LifecycleOwner) {
                if (hasLocationPermission()) location.start { fix -> lifecycleScope.launch { map?.showPlace(fix.point) } }
                location.lastKnown()?.let { map?.showPlace(it.point) }
            }

            override fun onStop(owner: LifecycleOwner) = location.stop()

            override fun onDestroy(owner: LifecycleOwner) {
                // The host ends the navigation of an app that goes away by itself; the phone goes on guiding.
                carContext.getCarService(NavigationManager::class.java).let {
                    if (reported) it.navigationEnded()
                    it.clearNavigationManagerCallback()
                }
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val home = CarHomeScreen(carContext, this)
        if (guidance() == null) return home
        carContext.getCarService(ScreenManager::class.java).push(home)
        return CarDriveScreen(carContext, this, templates)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        map?.onThemeChanged()
    }

    private fun connect() {
        val drawn = CarMap(carContext, this, lifecycleScope, app.navScreen)
        map = drawn
        lifecycle.addObserver(drawn)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(drawn)
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(object : NavigationManagerCallback {
            // Another app starts guiding in the car: two voices at once would be worse than none.
            override fun onStopNavigation() = stop()
            override fun onAutoDriveEnabled() {
                simulate = true
            }
        })
        lifecycleScope.launch { app.navScreen.ui.collect { drawn.render(it) } }
        lifecycleScope.launch {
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

    /** Puts the right screen on top and tells the host about the trip. */
    private fun show(now: CarGuidance?) {
        val screens = carContext.getCarService(ScreenManager::class.java)
        val manager = carContext.getCarService(NavigationManager::class.java)
        val driving = screens.top is CarDriveScreen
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
            manager.updateTrip(templates.trip(now))
        }
        if (driving) {
            screens.top.invalidate()
        } else {
            screens.popToRoot()
            screens.push(CarDriveScreen(carContext, this, templates))
        }
    }

    // --- CarActions ---

    override fun position(): LatLon? = location.lastKnown()?.point

    override fun hasLocationPermission(): Boolean =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { carContext.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override suspend fun places(limit: Int): List<CarPlace> {
        val near = position()
        return withContext(Dispatchers.IO) {
            runCatching {
                val service = openPlacesService(app)
                try {
                    CarPlaces.load(service, near, limit)
                } finally {
                    service.close()
                }
            }.getOrDefault(emptyList())
        }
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
        CarGuidance.of(app.navScreen.ui.value, VoiceModule.settings(app).settings.value.units.resolve(Locale.getDefault()))

    override fun stop() = app.navScreen.stop()

    override fun setVoice(on: Boolean) = app.navScreen.setVoice(on)

    private companion object {
        /** The host allows about one refresh a second. */
        const val REFRESH_MILLIS = 1_000L
    }
}
