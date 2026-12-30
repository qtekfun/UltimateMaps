package com.alforjadigital.ultimatemaps.auto

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.car.app.ScreenManager
import androidx.car.app.model.Template
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.nav.NavTrip
import com.alforjadigital.ultimatemaps.core.routing.Maneuver
import com.alforjadigital.ultimatemaps.core.routing.RouteGuidance
import com.alforjadigital.ultimatemaps.core.routing.RouteOptions
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import com.alforjadigital.ultimatemaps.nav.NavPhase
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The whole connection to a car, with the real application behind it and no map surface. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en", application = MapasApp::class)
class CarSessionTest {
    private val crashes = mutableListOf<Throwable>()
    private var before: Thread.UncaughtExceptionHandler? = null

    @Before
    fun watch() {
        before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        Thread.currentThread().setUncaughtExceptionHandler { _, e -> crashes += e }
    }

    @After
    fun nothingCrashed() {
        Thread.currentThread().uncaughtExceptionHandler = null
        Thread.setDefaultUncaughtExceptionHandler(before)
        crashes.firstOrNull()?.let { throw AssertionError("the app would have closed", it) }
    }

    private val car = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
    private val session = CarSession()

    private fun settle() = repeat(5) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        Thread.sleep(50)
    }

    private fun move(event: Lifecycle.Event) = car.lifecycleOwner.registry.handleLifecycleEvent(event)

    /** The order of a real car: the session is created first, and only then gets its first screen. */
    private fun open(intent: Intent) {
        SessionController(session, car, intent)
        move(Lifecycle.Event.ON_CREATE)
        car.getCarService(ScreenManager::class.java).push(session.onCreateScreen(intent))
        move(Lifecycle.Event.ON_START)
        move(Lifecycle.Event.ON_RESUME)
        settle()
    }

    private fun top(): Template = assertNotNull(car.getCarService(ScreenManager::class.java).top.onGetTemplate())

    @Test
    fun `it opens from the launcher, is opened again and closes`() {
        open(Intent(Intent.ACTION_MAIN))
        assertIs<CarHomeScreen>(car.getCarService(ScreenManager::class.java).top)
        top()
        session.onNewIntent(Intent(Intent.ACTION_MAIN))
        settle()
        move(Lifecycle.Event.ON_PAUSE)
        move(Lifecycle.Event.ON_STOP)
        move(Lifecycle.Event.ON_DESTROY)
        settle()
    }

    @Test
    fun `a place and a search from the assistant open their screens`() {
        open(Intent("androidx.car.app.action.NAVIGATE", Uri.parse("geo:40.4,-3.7?q=40.4,-3.7(Casa)")))
        assertIs<CarRouteScreen>(car.getCarService(ScreenManager::class.java).top)
        top()
        session.onNewIntent(Intent("androidx.car.app.action.NAVIGATE", Uri.parse("geo:0,0?q=museo")))
        settle()
        assertIs<CarSearchScreen>(car.getCarService(ScreenManager::class.java).top)
        top()
        settle()
    }

    @Test
    fun `a trip already started on the phone appears when the car connects`() {
        val app = ApplicationProvider.getApplicationContext<MapasApp>()
        val line = (0..20).map { LatLon(40.4 + it * 0.001, -3.7) }
        val plan = RoutePlan(line, 2_224.0, 200.0, RouteGuidance(listOf(Maneuver(10, TurnType.LEFT, "Calle A"), Maneuver(20, TurnType.ARRIVE))))
        assertTrue(app.navScreen.begin(plan, emptyList(), NavTrip(RoutingProfile.CAR, RouteOptions()), true))
        settle()
        assertNotNull(app.navScreen.ui.value.nav, "the trip is on")
        open(Intent(Intent.ACTION_MAIN))
        assertIs<CarDriveScreen>(car.getCarService(ScreenManager::class.java).top)
        top()
        app.navScreen.stop()
        settle()
        assertIs<CarHomeScreen>(car.getCarService(ScreenManager::class.java).top)
    }

    @Test
    fun `after the arrival the car goes back to the places by itself and takes another route`() {
        val app = ApplicationProvider.getApplicationContext<MapasApp>()
        val line = listOf(LatLon(40.4, -3.7), LatLon(40.4002, -3.7), LatLon(40.4004, -3.7))
        val short = RoutePlan(line, 44.0, 5.0, RouteGuidance(listOf(Maneuver(2, TurnType.ARRIVE))))
        open(Intent(Intent.ACTION_MAIN))
        val screens = car.getCarService(ScreenManager::class.java)
        assertTrue(app.navScreen.begin(short, emptyList(), NavTrip(RoutingProfile.CAR, RouteOptions()), true))
        for (i in 0 until 100) {
            if (app.navScreen.ui.value.phase == NavPhase.ARRIVED) break
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(100)
        }
        assertEquals(NavPhase.ARRIVED, app.navScreen.ui.value.phase)
        settle()
        assertIs<CarDriveScreen>(screens.top)
        top()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12))
        settle()
        assertIs<CarHomeScreen>(screens.top)
        assertTrue(app.navScreen.begin(short, emptyList(), NavTrip(RoutingProfile.CAR, RouteOptions()), true))
        settle()
        assertIs<CarDriveScreen>(screens.top)
        app.navScreen.stop()
        settle()
    }

    @Test
    fun `with the phone put away, the car's screen is enough to warn without a trip`() {
        val app = ApplicationProvider.getApplicationContext<MapasApp>()
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        app.cameraSettings.update { it.copy(fixedEnabled = true, acknowledged = true) }
        open(Intent(Intent.ACTION_MAIN))
        assertEquals("running", app.alertStats.freeFeed)
        move(Lifecycle.Event.ON_PAUSE)
        move(Lifecycle.Event.ON_STOP)
        settle()
        assertEquals("stopped (app not on screen)", app.alertStats.freeFeed)
        app.cameraSettings.update { it.copy(fixedEnabled = false) }
        settle()
    }

    @Test
    fun `every category can be opened`() {
        open(Intent(Intent.ACTION_MAIN))
        val screens = assertIs<TestScreenManager>(car.getCarService(ScreenManager::class.java))
        screens.push(CarCategoriesScreen(car, session, CarTemplates(car)))
        settle()
        top()
        screens.push(CarNearbyScreen(car, session, CarTemplates(car), "Fuel", "fuel"))
        settle()
        top()
    }
}
