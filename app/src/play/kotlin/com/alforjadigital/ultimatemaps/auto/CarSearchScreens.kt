package com.alforjadigital.ultimatemaps.auto

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.search.PlaceCategory
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A place found: its name, and below how far it is and its address. A tap calculates the route. */
private fun Screen.hitRow(hit: CarHit, actions: CarActions, templates: CarTemplates, onChosen: () -> Unit = {}): Row {
    val row = Row.Builder().setTitle(hit.name).setBrowsable(true).setOnClickListener {
        onChosen()
        screenManager.push(CarRouteScreen(carContext, actions, templates, hit.point, hit.name))
    }
    val detail = hit.address?.takeIf { it.isNotBlank() && it != hit.name }
    val meters = hit.meters
    if (meters != null) {
        // The host writes the distance over the first character, in its own style.
        val text = SpannableString(listOfNotNull(" ", detail).joinToString(" · "))
        text.setSpan(DistanceSpan.create(actions.distance(meters).toCar()), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        row.addText(text)
    } else if (detail != null) {
        row.addText(detail)
    }
    return row.build()
}

private fun CarFound.emptyText(): Int = when (this) {
    CarFound.NoMaps -> R.string.search_no_regions_body
    CarFound.Failed -> R.string.search_error
    is CarFound.Hits -> R.string.search_no_results
}

/** Where to, in words: with the car's keyboard or dictated. Shows the recent searches until something is written. */
class CarSearchScreen(
    car: CarContext,
    private val actions: CarActions,
    private val templates: CarTemplates,
    private val initial: String = "",
) : Screen(car) {
    private var text = initial
    private var recents: List<String> = emptyList()
    private var found: CarFound? = null
    private var job: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                if (initial.isNotBlank()) search(initial, submitted = true)
                lifecycleScope.launch {
                    recents = actions.recentSearches(listLimit())
                    invalidate()
                }
            }
        })
    }

    private fun search(query: String, submitted: Boolean) {
        text = query
        job?.cancel()
        found = null
        if (query.isNotBlank()) {
            job = lifecycleScope.launch {
                if (!submitted) delay(TYPING_MILLIS)
                found = actions.search(query, listLimit(), submitted)
                invalidate()
            }
        }
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val b = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                if (searchText.trim() != text.trim()) search(searchText, submitted = false)
            }

            override fun onSearchSubmitted(searchText: String) = search(searchText, submitted = true)
        }).setHeaderAction(Action.BACK).setSearchHint(carContext.getString(R.string.search_hint)).setShowKeyboardByDefault(initial.isBlank())
        if (initial.isNotBlank()) b.setInitialSearchText(initial)
        if (text.isBlank()) return b.setItemList(recentList()).build()
        val result = found ?: return b.setLoading(true).build()
        val items = ItemList.Builder().setNoItemsMessage(carContext.getString(result.emptyText()))
        (result as? CarFound.Hits)?.list?.forEach { hit ->
            items.addItem(hitRow(hit, actions, templates) { remember() })
        }
        return b.setItemList(items.build()).build()
    }

    /** Kept only when it led somewhere: not every half-written word. */
    private fun remember() {
        val query = text.trim()
        lifecycleScope.launch { actions.rememberSearch(query) }
    }

    /** A tap opens the search already written: the template cannot change what is in the box. */
    private fun recentList(): ItemList {
        val items = ItemList.Builder().setNoItemsMessage(carContext.getString(R.string.search_hint))
        recents.forEach { query ->
            items.addItem(
                Row.Builder().setTitle(query).setOnClickListener { screenManager.push(CarSearchScreen(carContext, actions, templates, query)) }.build(),
            )
        }
        return items.build()
    }

    private companion object {
        const val TYPING_MILLIS = 400L
    }
}

/** What to look for near the car; the ones of a trip first, since the car decides how many fit. */
class CarCategoriesScreen(car: CarContext, private val actions: CarActions, private val templates: CarTemplates) : Screen(car) {
    override fun onGetTemplate(): Template {
        val items = ItemList.Builder()
        ORDER.take(listLimit()).forEach { category ->
            val label = carContext.getString(category.label)
            items.addItem(
                Row.Builder().setTitle(label).setBrowsable(true).setOnClickListener {
                    screenManager.push(CarNearbyScreen(carContext, actions, templates, label, carContext.getString(category.query)))
                }.build(),
            )
        }
        val header = Header.Builder().setTitle(carContext.getString(R.string.car_nearby)).setStartHeaderAction(Action.BACK).build()
        return overMap(ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build(), actions, templates)
    }

    companion object {
        private val FIRST = listOf(
            PlaceCategory.FUEL, PlaceCategory.PARKING, PlaceCategory.RESTAURANT, PlaceCategory.CAFE, PlaceCategory.TOILETS, PlaceCategory.LODGING,
        )
        val ORDER = FIRST + (PlaceCategory.entries - FIRST.toSet())
    }
}

/** The nearest places of one category. */
class CarNearbyScreen(
    car: CarContext,
    private val actions: CarActions,
    private val templates: CarTemplates,
    private val title: String,
    private val query: String,
) : Screen(car) {
    private var found: CarFound? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                lifecycleScope.launch {
                    found = actions.category(query, listLimit())
                    invalidate()
                }
            }
        })
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).build()
        val result = found ?: return overMap(ListTemplate.Builder().setHeader(header).setLoading(true).build(), actions, templates)
        val hits = (result as? CarFound.Hits)?.list.orEmpty()
        if (hits.isEmpty()) {
            val text = if (result is CarFound.Hits) R.string.category_none else result.emptyText()
            return overMap(MessageTemplate.Builder(carContext.getString(text)).setHeader(header).build(), actions, templates)
        }
        val items = ItemList.Builder()
        hits.forEach { items.addItem(hitRow(it, actions, templates)) }
        return overMap(ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build(), actions, templates)
    }
}
