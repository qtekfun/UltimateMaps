package com.qtekfun.ultimatemaps.auto

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.OnClickDelegate
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.car.app.ScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.qtekfun.ultimatemaps.core.data.SpecialSlot
import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.routing.Lane
import com.qtekfun.ultimatemaps.core.routing.LaneDirection
import com.qtekfun.ultimatemaps.core.routing.Maneuver
import com.qtekfun.ultimatemaps.core.routing.TurnType
import com.qtekfun.ultimatemaps.core.voice.DistanceUnits
import com.qtekfun.ultimatemaps.nav.NavPhase
import com.qtekfun.ultimatemaps.nav.NavUi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeActions : CarActions {
    var where: LatLon? = LatLon(40.0, -3.0)
    var permission = true
    var saved = listOf(CarPlace("My flat", LatLon(40.1, -3.1), SpecialSlot.HOME), CarPlace("Beach", LatLon(41.0, -4.0)))
    var answer: String? = null
    var now: CarGuidance? = null
    val drives = mutableListOf<Pair<LatLon, LatLon>>()
    var stops = 0
    var voice: Boolean? = null

    override fun position() = where
    override fun hasLocationPermission() = permission
    override suspend fun places(limit: Int) = saved.take(limit)
    override suspend fun drive(from: LatLon, to: LatLon): String? {
        drives += from to to
        return answer
    }
    override fun guidance() = now
    override fun stop() { stops++ }
    override fun setVoice(on: Boolean) { voice = on }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en", application = android.app.Application::class)
class CarScreensTest {
    private val car = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
    private val actions = FakeActions()
    private val templates = CarTemplates(car)

    private fun click(d: OnClickDelegate?) = assertNotNull(d).sendClick(object : OnDoneCallback {})

    private fun guidance(m: Maneuver, lanes: List<Lane> = emptyList()) =
        CarGuidance.of(NavUi(phase = NavPhase.ON_ROUTE, nav = navState(maneuver = m).copy(lanes = lanes), etaMillis = 6_000_000L), DistanceUnits.METRIC)!!

    private fun list(screen: CarHomeScreen): ListTemplate {
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        return assertIs<ListTemplate>(assertIs<MapWithContentTemplate>(screen.onGetTemplate()).contentTemplate)
    }

    @Test
    fun `home lists the places and a tap calculates the route from where the car is`() {
        val rows = assertNotNull(list(CarHomeScreen(car, actions)).singleList).items.map { assertIs<Row>(it) }
        assertEquals(listOf("Home", "Beach"), rows.map { it.title.toString() })

        click(rows[1].onClickDelegate)
        val pushed = assertIs<TestScreenManager>(car.getCarService(ScreenManager::class.java)).screensPushed.last()
        assertIs<CarRouteScreen>(pushed)
        ScreenController(pushed).moveToState(Lifecycle.State.RESUMED)
        assertEquals(listOf(LatLon(40.0, -3.0) to LatLon(41.0, -4.0)), actions.drives)
    }

    @Test
    fun `an empty home says how to fill it`() {
        actions.saved = emptyList()
        val items = assertNotNull(list(CarHomeScreen(car, actions)).singleList)
        assertTrue(items.items.isEmpty())
        assertNotNull(items.noItemsMessage)
    }

    private fun route(): Pair<CarRouteScreen, () -> MessageTemplate> {
        val screen = CarRouteScreen(car, actions, LatLon(41.0, -4.0), "Beach")
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        return screen to { assertIs<MessageTemplate>(assertIs<MapWithContentTemplate>(screen.onGetTemplate()).contentTemplate) }
    }

    @Test
    fun `a failed route says why and can be tried again`() {
        actions.answer = "No route"
        val (_, message) = route()
        assertEquals("No route", message().message.toString())
        click(message().actions.single().onClickDelegate)
        assertEquals(2, actions.drives.size)
    }

    @Test
    fun `without a position or the permission no route is asked`() {
        actions.where = null
        assertTrue(!route().second().isLoading)
        actions.permission = false
        assertEquals("Allow", route().second().actions.single().title.toString())
        assertTrue(actions.drives.isEmpty())
    }

    @Test
    fun `guiding shows the maneuver, the distance and the arrival`() {
        actions.now = guidance(Maneuver(1, TurnType.RIGHT, "Calle Mayor"), listOf(Lane(setOf(LaneDirection.THROUGH), false), Lane(setOf(LaneDirection.RIGHT), true)))
        val t = assertIs<NavigationTemplate>(CarDriveScreen(car, actions, templates).onGetTemplate())
        val info = assertIs<RoutingInfo>(t.navigationInfo)
        assertEquals(340.0, info.currentDistance?.displayDistance)
        val step = assertNotNull(info.currentStep)
        assertTrue(step.cue.toString().contains("Calle Mayor"))
        assertEquals(CarManeuver.TYPE_TURN_NORMAL_RIGHT, step.maneuver?.type)
        assertNotNull(step.maneuver?.icon)
        assertEquals(2, step.lanes.size)
        assertEquals(900L, t.destinationTravelEstimate?.remainingTimeSeconds)

        val strip = assertNotNull(t.actionStrip).actions.map { assertIs<androidx.car.app.model.Action>(it) }
        click(strip[0].onClickDelegate)
        assertEquals(false, actions.voice)
        click(strip[1].onClickDelegate)
        assertEquals(1, actions.stops)
    }

    @Test
    fun `every kind of maneuver and lane can be sent to the car`() {
        for (type in TurnType.entries) {
            for (exit in listOf(null, 2)) {
                val g = guidance(Maneuver(1, type, null, roundaboutExit = exit), LaneDirection.entries.map { Lane(setOf(it), true) })
                assertIs<RoutingInfo>(templates.navigationInfo(g))
                assertEquals(1, templates.trip(g).steps.size)
            }
        }
    }

    @Test
    fun `arriving replaces the maneuver and leaves no estimate`() {
        val g = guidance(Maneuver(1, TurnType.ARRIVE)).copy(notice = CarNotice.ARRIVED)
        assertEquals("You have arrived", assertIs<MessageInfo>(templates.navigationInfo(g)).title.toString())
        assertNull(templates.travelEstimate(g))
        assertTrue(templates.trip(g).isLoading)
    }
}
