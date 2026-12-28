package com.alforjadigital.ultimatemaps.auto

import android.os.Looper
import androidx.car.app.model.SearchTemplate
import com.alforjadigital.ultimatemaps.search.PlaceCategory
import org.robolectric.Shadows.shadowOf
import java.time.Duration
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
import com.alforjadigital.ultimatemaps.core.data.SpecialSlot
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.routing.Lane
import com.alforjadigital.ultimatemaps.core.routing.LaneDirection
import com.alforjadigital.ultimatemaps.core.routing.Maneuver
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import com.alforjadigital.ultimatemaps.core.voice.DistanceUnits
import com.alforjadigital.ultimatemaps.nav.NavPhase
import com.alforjadigital.ultimatemaps.nav.NavUi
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

    var found: CarFound = CarFound.Hits(emptyList())
    var recents = listOf("museum")
    val searches = mutableListOf<Pair<String, Boolean>>()
    val categories = mutableListOf<String>()
    val remembered = mutableListOf<String>()
    var zoomed = 0.0
    var recentred = 0
    override suspend fun search(query: String, limit: Int, submitted: Boolean): CarFound {
        searches += query to submitted
        return found
    }
    override suspend fun category(name: String, limit: Int): CarFound {
        categories += name
        return found
    }
    override suspend fun recentSearches(limit: Int) = recents.take(limit)
    override suspend fun rememberSearch(query: String) { remembered += query }
    override fun distance(meters: Double) = CarDistance.of(meters, DistanceUnits.METRIC)
    override fun zoom(levels: Double) { zoomed += levels }
    override fun recenter() { recentred++ }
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
        val rows = assertNotNull(list(CarHomeScreen(car, actions, templates)).singleList).items.map { assertIs<Row>(it) }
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
        val items = assertNotNull(list(CarHomeScreen(car, actions, templates)).singleList)
        assertTrue(items.items.isEmpty())
        assertNotNull(items.noItemsMessage)
    }

    private fun route(): Pair<CarRouteScreen, () -> MessageTemplate> {
        val screen = CarRouteScreen(car, actions, templates, LatLon(41.0, -4.0), "Beach")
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

    private val pushed get() = assertIs<TestScreenManager>(car.getCarService(ScreenManager::class.java)).screensPushed.last()

    private fun <T : androidx.car.app.Screen> T.shown(): T = also { ScreenController(it).moveToState(Lifecycle.State.RESUMED) }

    private fun rows(items: androidx.car.app.model.ItemList?) = assertNotNull(items).items.map { assertIs<Row>(it) }

    private fun CarSearchScreen.template() = assertIs<SearchTemplate>(onGetTemplate())

    private fun write(screen: CarSearchScreen, text: String, submit: Boolean) {
        val box = screen.template().searchCallbackDelegate
        if (submit) box.sendSearchSubmitted(text, object : OnDoneCallback {}) else box.sendSearchTextChanged(text, object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    @Test
    fun `searching lists what was found with its distance, and a tap goes there and is remembered`() {
        actions.found = CarFound.Hits(listOf(CarHit("Prado", LatLon(40.41, -3.69), "Paseo del Prado", 1_500.0)))
        val screen = CarSearchScreen(car, actions, templates).shown()
        assertEquals(listOf("museum"), rows(screen.template().itemList).map { it.title.toString() })

        write(screen, "pra", submit = false)
        write(screen, "prado", submit = true)
        assertEquals(listOf("pra" to false, "prado" to true), actions.searches)
        val row = rows(screen.template().itemList).single()
        assertEquals("Prado", row.title.toString())
        assertTrue(row.texts.single().toString().contains("Paseo del Prado"))

        click(row.onClickDelegate)
        assertIs<CarRouteScreen>(pushed).shown()
        assertEquals(LatLon(40.41, -3.69), actions.drives.single().second)
        assertEquals(listOf("prado"), actions.remembered)
    }

    @Test
    fun `a search that finds nothing says why, and a recent one is searched at once`() {
        actions.found = CarFound.NoMaps
        val screen = CarSearchScreen(car, actions, templates).shown()
        click(rows(screen.template().itemList).single().onClickDelegate)
        val again = assertIs<CarSearchScreen>(pushed).shown()
        assertEquals(listOf("museum" to true), actions.searches)
        assertEquals("museum", again.template().initialSearchText)
        assertEquals("Download a region to search offline.", again.template().itemList?.noItemsMessage.toString())
    }

    @Test
    fun `nearby offers fuel first and lists the nearest`() {
        actions.found = CarFound.Hits(listOf(CarHit("Station", LatLon(40.0, -3.1), null, 300.0)))
        val menu = assertIs<MapWithContentTemplate>(CarCategoriesScreen(car, actions, templates).shown().onGetTemplate())
        val first = rows(assertIs<ListTemplate>(menu.contentTemplate).singleList).first()
        assertEquals("Fuel", first.title.toString())
        click(first.onClickDelegate)
        val near = assertIs<CarNearbyScreen>(pushed).shown()
        assertEquals(listOf("fuel"), actions.categories)
        val list = assertIs<ListTemplate>(assertIs<MapWithContentTemplate>(near.onGetTemplate()).contentTemplate)
        assertEquals("Station", rows(list.singleList).single().title.toString())
        assertEquals(PlaceCategory.entries.toSet(), CarCategoriesScreen.ORDER.toSet())
    }

    @Test
    fun `the buttons on the map move it`() {
        val strip = mapButtons(actions, templates).actions.map { assertIs<androidx.car.app.model.Action>(it) }
        assertEquals(androidx.car.app.model.Action.PAN, strip[0])
        click(strip[1].onClickDelegate)
        click(strip[2].onClickDelegate)
        assertEquals(1, actions.recentred)
        assertEquals(1.0, actions.zoomed)
        click(strip[3].onClickDelegate)
        assertEquals(0.0, actions.zoomed)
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
