package com.alforjadigital.ultimatemaps.auto

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.core.data.SpecialSlot
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the screens need from the app; a fake in the tests. */
interface CarActions {
    /** The latest known position, or null. */
    fun position(): LatLon?
    fun hasLocationPermission(): Boolean

    /** Home, Work and saved places. */
    suspend fun places(limit: Int): List<CarPlace>

    /** Calculates the route to [to] and starts guiding. Returns the reason, ready to show, when it could not. */
    suspend fun drive(from: LatLon, to: LatLon): String?

    fun guidance(): CarGuidance?
    fun stop()
    fun setVoice(on: Boolean)

    /** [submitted]: the driver finished writing, so the optional online search may be asked too. */
    suspend fun search(query: String, limit: Int, submitted: Boolean): CarFound
    suspend fun category(name: String, limit: Int): CarFound

    /** What was searched lately, on the phone or here; empty while the history is off. */
    suspend fun recentSearches(limit: Int): List<String>
    suspend fun rememberSearch(query: String)
    fun distance(meters: Double): CarDistance

    fun zoom(levels: Double)
    fun recenter()
}

/** The buttons on the map itself. Without the pan one, a car with no touch screen could not move it. */
internal fun mapButtons(actions: CarActions, templates: CarTemplates): ActionStrip {
    fun button(glyph: CarGlyph, act: () -> Unit) = Action.Builder().setIcon(templates.glyph(glyph)).setOnClickListener(act).build()
    return ActionStrip.Builder()
        .addAction(Action.PAN)
        .addAction(button(CarGlyph.RECENTER, actions::recenter))
        .addAction(button(CarGlyph.ZOOM_IN) { actions.zoom(1.0) })
        .addAction(button(CarGlyph.ZOOM_OUT) { actions.zoom(-1.0) })
        .build()
}

/** A list or a message next to the map. */
internal fun overMap(content: Template, actions: CarActions, templates: CarTemplates, strip: ActionStrip? = null): Template {
    val b = MapWithContentTemplate.Builder().setContentTemplate(content)
        .setMapController(MapController.Builder().setMapActionStrip(mapButtons(actions, templates)).build())
    strip?.let(b::setActionStrip)
    return b.build()
}

internal fun Screen.listLimit(): Int =
    carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)

/** The first screen: where to? */
class CarHomeScreen(car: CarContext, private val actions: CarActions, private val templates: CarTemplates) : Screen(car) {
    private var places: List<CarPlace>? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            // Read again every time it is shown: a place may have been saved on the phone meanwhile.
            override fun onStart(owner: LifecycleOwner) {
                lifecycleScope.launch {
                    places = actions.places(listLimit())
                    invalidate()
                }
            }
        })
    }

    override fun onGetTemplate(): Template {
        val list = ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(carContext.getString(R.string.launcher_name)).setStartHeaderAction(Action.APP_ICON).build())
        val shown = places ?: return overMap(list.setLoading(true).build(), actions, templates, buttons())
        val items = ItemList.Builder().setNoItemsMessage(carContext.getString(R.string.car_home_empty))
        shown.forEach { place ->
            items.addItem(Row.Builder().setTitle(label(place)).setBrowsable(true).setOnClickListener { open(place) }.build())
        }
        return overMap(list.setSingleList(items.build()).build(), actions, templates, buttons())
    }

    private fun buttons() = ActionStrip.Builder()
        .addAction(
            Action.Builder().setIcon(templates.glyph(CarGlyph.SEARCH)).setTitle(carContext.getString(R.string.car_search))
                .setOnClickListener { screenManager.push(CarSearchScreen(carContext, actions, templates)) }.build(),
        )
        .addAction(
            Action.Builder().setTitle(carContext.getString(R.string.car_nearby))
                .setOnClickListener { screenManager.push(CarCategoriesScreen(carContext, actions, templates)) }.build(),
        )
        .build()

    private fun open(place: CarPlace) = screenManager.push(CarRouteScreen(carContext, actions, templates, place.point, label(place)))

    private fun label(place: CarPlace): String = when (place.slot) {
        SpecialSlot.HOME -> carContext.getString(R.string.quick_home)
        SpecialSlot.WORK -> carContext.getString(R.string.quick_work)
        else -> place.name.ifBlank { "%.5f, %.5f".format(java.util.Locale.ROOT, place.point.lat, place.point.lon) }
    }
}

/** Calculates the route (up to 40 s for a long one). Once guiding starts, [CarSession] replaces it with [CarDriveScreen]. */
class CarRouteScreen(
    car: CarContext,
    private val actions: CarActions,
    private val templates: CarTemplates,
    private val destination: LatLon,
    private val title: String,
) : Screen(car) {
    private var job: Job? = null
    private var problem: String? = null
    private var needsPermission = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = calculate()
        })
    }

    private fun calculate() {
        if (job?.isActive == true) return
        needsPermission = !actions.hasLocationPermission()
        val from = actions.position()
        problem = when {
            needsPermission -> carContext.getString(R.string.car_need_permission)
            from == null -> carContext.getString(R.string.car_no_location)
            else -> null
        }
        if (problem == null && from != null) {
            // Leaving the screen cancels its scope, and with it the calculation.
            job = lifecycleScope.launch {
                problem = actions.drive(from, destination)
                invalidate()
            }
        }
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).build()
        val text = problem ?: return overMap(
            MessageTemplate.Builder(carContext.getString(R.string.car_calculating)).setHeader(header).setLoading(true).build(), actions, templates,
        )
        val message = MessageTemplate.Builder(text).setHeader(header).addAction(if (needsPermission) allow() else retry()).build()
        return overMap(message, actions, templates)
    }

    private fun retry() = Action.Builder().setTitle(carContext.getString(R.string.voice_retry)).setOnClickListener(::calculate).build()

    /** The question appears on the phone, so the host only lets it be asked while parked. */
    private fun allow() = Action.Builder().setTitle(carContext.getString(R.string.car_allow)).setOnClickListener(
        ParkedOnlyOnClickListener.create {
            carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { _, _ -> calculate() }
        },
    ).build()
}

/** Guiding: the next maneuver, the arrival time, mute and stop, over the map. */
class CarDriveScreen(car: CarContext, private val actions: CarActions, private val templates: CarTemplates) : Screen(car) {
    override fun onGetTemplate(): Template {
        val template = NavigationTemplate.Builder().setBackgroundColor(CARD).setMapActionStrip(mapButtons(actions, templates))
        val g = actions.guidance() ?: return template.setActionStrip(ActionStrip.Builder().addAction(stop()).build()).build()
        template.setNavigationInfo(templates.navigationInfo(g))
        templates.travelEstimate(g)?.let(template::setDestinationTravelEstimate)
        val strip = ActionStrip.Builder()
        if (g.notice != CarNotice.ARRIVED) {
            strip.addAction(Action.Builder().setIcon(templates.voiceIcon(g.voiceOn)).setOnClickListener { actions.setVoice(!g.voiceOn) }.build())
        }
        val leave = if (g.notice == CarNotice.ARRIVED) newRoute() else stop()
        return template.setActionStrip(strip.addAction(leave).build()).build()
    }

    /** After the arrival there is nothing left to stop: the way out is the list of places, where the next trip starts. */
    private fun newRoute() =
        Action.Builder().setTitle(carContext.getString(R.string.car_new_route)).setOnClickListener(actions::stop).build()

    private fun stop() =
        Action.Builder().setTitle(carContext.getString(R.string.nav_notification_stop)).setOnClickListener(actions::stop).build()

    private companion object {
        /** A dark green in day and night: the arrows and lanes are white. */
        val CARD: CarColor = CarColor.createCustom(0xFF0B5D3B.toInt(), 0xFF0B5D3B.toInt())
    }
}
