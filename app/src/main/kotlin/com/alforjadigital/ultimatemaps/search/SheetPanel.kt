package com.alforjadigital.ultimatemaps.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.core.fuel.FuelStation
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.fuel.FuelCardState
import com.alforjadigital.ultimatemaps.fuel.FuelStationCard
import androidx.compose.foundation.lazy.LazyListScope
import com.alforjadigital.ultimatemaps.core.data.SpecialSlot
import com.alforjadigital.ultimatemaps.places.ListsPanel
import com.alforjadigital.ultimatemaps.places.QuickPlacesController
import com.alforjadigital.ultimatemaps.places.QuickPlacesRow
import com.alforjadigital.ultimatemaps.places.quickMessageText
import com.alforjadigital.ultimatemaps.places.GeoFormat
import com.alforjadigital.ultimatemaps.places.PanelButton
import com.alforjadigital.ultimatemaps.places.PanelMode
import com.alforjadigital.ultimatemaps.places.PanelNote
import com.alforjadigital.ultimatemaps.places.PanelRow
import com.alforjadigital.ultimatemaps.places.PanelTextField
import androidx.compose.ui.platform.LocalFocusManager
import com.alforjadigital.ultimatemaps.places.PlaceCard
import com.alforjadigital.ultimatemaps.places.TrackLayerController
import com.alforjadigital.ultimatemaps.places.PlaceInfo
import com.alforjadigital.ultimatemaps.places.PlacesController
import com.alforjadigital.ultimatemaps.places.PlacesMessage
import com.alforjadigital.ultimatemaps.places.subtitleOf
import com.alforjadigital.ultimatemaps.nav.NavStartHost
import com.alforjadigital.ultimatemaps.cameras.HazardCard
import com.alforjadigital.ultimatemaps.bikeshare.BikeCard
import com.alforjadigital.ultimatemaps.bikeshare.BikeCardHost
import com.alforjadigital.ultimatemaps.chargers.ChargerCard
import com.alforjadigital.ultimatemaps.chargers.ChargerCardHost
import com.alforjadigital.ultimatemaps.trails.TrailCard
import com.alforjadigital.ultimatemaps.trails.TrailCardHost
import com.alforjadigital.ultimatemaps.cameras.HazardCardState
import com.alforjadigital.ultimatemaps.route.RoutePanel
import com.alforjadigital.ultimatemaps.route.RoutePreviewController
import com.alforjadigital.ultimatemaps.ui.theme.Mapas

/** What the sheet needs to show the petrol-station card; built by [PanelHost]. */
class FuelCardHost(
    val state: FuelCardState,
    val mapFuelId: () -> String?,
    val fuelName: (String) -> String,
    val updatedMillis: () -> Long?,
    val now: () -> Long,
    val onGo: (FuelStation) -> Unit,
    val onAddStop: (FuelStation) -> Unit,
    val onSave: (FuelStation) -> Unit,
    /** True while a navigation is running: "Add stop" then adds to the trip in progress (see `FuelCardController`). */
    val navigating: () -> Boolean = { false },
)

/** Callbacks of the panel that need the activity or the map. */
class PanelActions(
    val onPickResult: (SearchResult) -> Unit,
    val onShowSaved: (PlaceInfo) -> Unit,
    val onRoute: (PlaceInfo) -> Unit,
    val onShare: (PlaceInfo) -> Unit,
    val onImport: () -> Unit,
    val onExport: (GeoFormat) -> Unit,
    val onFocusField: () -> Unit,
    val onUseLocation: () -> Unit = {},
    /** A category chip was tapped (the host raises the sheet so the list is visible). */
    val onCategoryOpened: () -> Unit = {},
    /** Opens the dialer with a `tel:` URI / the browser with an `https:` link from the place card. */
    val onDial: (String) -> Unit = {},
    val onOpenWebsite: (String) -> Unit = {},
    /**
     * The `play` flavor's hand-off of the typed text to Google Maps in the browser (null elsewhere, which hides the row).
     * Offered only when the offline search has nothing to show.
     */
    val onSearchOnWeb: ((String) -> Unit)? = null,
)

/**
 * Content of the bottom sheet: the place card when one is open, otherwise the Search / Lists tabs.
 * Fills the height it is given so the result lists scroll inside the sheet.
 */
@Composable
fun SheetPanel(
    search: SearchCoordinator,
    places: PlacesController,
    actions: PanelActions,
    modifier: Modifier = Modifier,
    route: RoutePreviewController? = null,
    fuel: FuelCardHost? = null,
    navStart: NavStartHost? = null,
    /** Home, Work and parked car chips and the "set as Home/Work" buttons of the place card; null hides them. */
    quick: QuickPlacesController? = null,
    /** Recent searches under the search field while it is empty; null hides them. */
    history: SearchHistory? = null,
    onEmergency: () -> Unit = {},
    tracks: TrackLayerController? = null,
    /** The card of a tapped camera, zone or incident (null: none). */
    hazard: HazardCardState? = null,
    /** The card of a tapped EV charger (null: none). */
    charger: ChargerCardHost? = null,
    /** The card of a tapped hiking or cycling route (null: none). */
    trail: TrailCardHost? = null,
    /** The card of a tapped bike-share station (null: none). */
    bike: BikeCardHost? = null,
) {
    val card = places.state.card
    Column(modifier.fillMaxWidth().testTag("sheet_panel")) {
        if (hazard != null && hazard.info != null) {
            HazardCard(hazard)
        } else if (bike != null && bike.state.station != null) {
            // Over the route panel too: "Add stop" needs the card while a route is active.
            BikeCard(
                state = bike.state, generatedMillis = bike.generatedMillis(),
                routeActive = route?.state?.active == true || bike.navigating(),
                onGo = bike.onGo, onAddStop = bike.onAddStop,
            )
        } else if (charger != null && charger.state.charger != null) {
            // Over the route panel too: "Add stop" needs the card while a route is active.
            ChargerCard(
                state = charger.state, generatedMillis = charger.generatedMillis(),
                routeActive = route?.state?.active == true || charger.navigating(),
                onGo = charger.onGo, onAddStop = charger.onAddStop,
            )
        } else if (fuel != null && fuel.state.station != null) {
            // Over the route panel too: "Add stop" needs the card while a route is active.
            FuelStationCard(
                state = fuel.state, mapFuelId = fuel.mapFuelId(), fuelName = fuel.fuelName,
                updatedMillis = fuel.updatedMillis(), nowMillis = fuel.now(),
                routeActive = route?.state?.active == true || fuel.navigating(),
                onGo = fuel.onGo, onAddStop = fuel.onAddStop, onSave = fuel.onSave,
            )
        } else if (route != null && route.state.active) {
            RoutePanel(route, actions.onUseLocation, originSearch = { SearchPane(search, actions, Modifier, categories = false) }, navStart = navStart)
        } else if (trail != null && trail.state.trail != null) {
            TrailCard(state = trail.state, generatedMillis = trail.generatedMillis(), onGoToStart = trail.onGoToStart)
        } else if (card != null) {
            PlaceCard(
                info = card,
                saved = places.state.cardSavedId != null,
                onSave = places::toggleSaved,
                onRoute = { actions.onRoute(card) },
                onShare = { actions.onShare(card) },
                onClose = places::closeCard,
                onSetHome = quick?.let { q -> { q.setFromCard(SpecialSlot.HOME, card) } },
                onSetWork = quick?.let { q -> { q.setFromCard(SpecialSlot.WORK, card) } },
                onDial = actions.onDial,
                onOpenWebsite = actions.onOpenWebsite,
                modifier = Modifier.weight(1f, fill = false),
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelButton(
                    stringResource(R.string.tab_search), { places.showMode(PanelMode.SEARCH) },
                    Modifier.weight(1f), primary = places.state.mode == PanelMode.SEARCH, tag = "tab_search",
                )
                PanelButton(
                    stringResource(R.string.tab_lists), { places.showMode(PanelMode.LISTS) },
                    Modifier.weight(1f), primary = places.state.mode == PanelMode.LISTS, tag = "tab_lists",
                )
            }
            Spacer(Modifier.height(8.dp))
            if (places.state.mode == PanelMode.SEARCH) {
                SearchPane(search, actions, Modifier.weight(1f, fill = false)) {
                    if (quick != null) item(key = "quick_places") {
                        QuickPlacesRow(quick, onGo = actions.onRoute, onEmergency = onEmergency, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    if (history != null) recentSearchItems(history) { search.onQueryChange(it); actions.onFocusField() }
                }
            } else {
                ListsPanel(places, actions.onShowSaved, actions.onImport, actions.onExport, actions.onFocusField, Modifier.weight(1f, fill = false), tracks)
            }
        }
        places.state.message?.let {
            Spacer(Modifier.height(6.dp))
            BasicText(
                messageText(it),
                style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel),
                modifier = Modifier.testTag("panel_message"),
            )
        }
        quick?.state?.message?.let {
            Spacer(Modifier.height(6.dp))
            BasicText(
                quickMessageText(it),
                style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel),
                modifier = Modifier.testTag("quick_message"),
            )
        }
    }
}

@Composable
private fun messageText(m: PlacesMessage): String = when (m) {
    is PlacesMessage.Saved -> stringResource(R.string.msg_saved, m.listName)
    PlacesMessage.Removed -> stringResource(R.string.msg_removed)
    is PlacesMessage.Imported -> stringResource(
        R.string.msg_imported, m.result.placesAdded, m.result.placesDuplicate, m.result.tracksAdded,
    )
    is PlacesMessage.TakeoutImported -> stringResource(
        R.string.msg_takeout_imported, m.summary.lists.size, m.summary.placesAdded, m.summary.placesDuplicate,
        m.summary.noCoordinates,
    )
    PlacesMessage.ImportFailed -> stringResource(R.string.msg_import_failed)
    is PlacesMessage.Exported -> stringResource(R.string.msg_exported, m.places)
    PlacesMessage.ExportFailed -> stringResource(R.string.msg_export_failed)
}

@Composable
private fun SearchPane(
    search: SearchCoordinator,
    actions: PanelActions,
    modifier: Modifier,
    /** The category chips under the field; off while a route origin is being picked. */
    categories: Boolean = true,
    /** Extra rows shown while the query is empty (quick places, recent searches). */
    whenEmpty: LazyListScope.() -> Unit = {},
) {
    val state = search.state
    val focus = LocalFocusManager.current
    Column(modifier) {
        PanelTextField(
            value = state.query,
            onValueChange = search::onQueryChange,
            hint = stringResource(R.string.search_hint),
            onFocus = actions.onFocusField,
            // The keyboard's search key: runs the query now (no debounce, visible progress) and drops the keyboard so
            // the results are on screen. Blank text or a typed position just dismisses it.
            onDone = { search.submit(); focus.clearFocus() },
            tag = "search_input",
        )
        Spacer(Modifier.height(8.dp))
        if (categories) {
            CategoryRow(search, onOpened = actions.onCategoryOpened)
            Spacer(Modifier.height(8.dp))
            if (state.category?.hasHours == true) {
                com.alforjadigital.ultimatemaps.places.PanelButton(
                    stringResource(R.string.open_now_filter), { search.setOpenNow(!state.openNow) }, primary = state.openNow, tag = "open_now",
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        when {
            state.regionsAvailable == false || state.status == SearchStatus.NO_REGIONS -> NoRegions()
            state.status == SearchStatus.PREPARING -> PanelNote(stringResource(R.string.search_preparing), "search_status")
            state.status == SearchStatus.SEARCHING && (state.results.isEmpty() || state.submitted) ->
                PanelNote(stringResource(R.string.search_searching), "search_status")
            state.status == SearchStatus.ERROR -> PanelNote(stringResource(R.string.search_error), "search_status")
            // The optional online fallback (play flavor) is looking the text up after the offline search found nothing.
            state.status == SearchStatus.DONE && state.results.isEmpty() && state.onlineSearching ->
                PanelNote(stringResource(R.string.search_online_searching), "search_online_status")
            state.status == SearchStatus.DONE && state.results.isEmpty() ->
                PanelNote(
                    stringResource(
                        when {
                            state.openNow && state.category?.hasHours == true -> R.string.open_now_none
                            state.category != null -> R.string.category_none
                            else -> R.string.search_no_results
                        },
                    ),
                    "search_status",
                )
        }
        if (state.status == SearchStatus.DONE && state.results.isNotEmpty() && state.onlineSearching) {
            PanelNote(stringResource(R.string.search_online_searching), "search_online_status")
        }
        if (state.status == SearchStatus.DONE && state.onlineFailed && !state.onlineSearching) {
            PanelNote(stringResource(R.string.search_online_failed), "search_online_failed")
        }
        state.numberMissing?.takeIf { state.status == SearchStatus.DONE && state.category == null }?.let {
            PanelNote(stringResource(R.string.search_number_missing, it), "search_number_missing")
        }
        actions.onSearchOnWeb?.takeIf {
            categories && state.status == SearchStatus.DONE && state.category == null && state.query.isNotBlank() &&
                !state.coordinateQuery && (state.results.isEmpty() || state.numberMissing != null)
        }?.let { open ->
            PanelButton(
                stringResource(R.string.search_web_google), { open(state.query) },
                Modifier.fillMaxWidth(), singleLine = true, tag = "search_web_google",
            )
            PanelNote(stringResource(R.string.search_web_google_note), "search_web_google_note")
        }
        LazyColumn(Modifier.fillMaxWidth().testTag("search_results")) {
            if (state.query.isBlank() && state.category == null) whenEmpty()
            items(state.results) { r ->
                val hours = r.extras?.openingHours?.takeIf { state.category != null }
                    ?.let { com.alforjadigital.ultimatemaps.core.search.OpeningHours.summary(it, java.time.LocalDateTime.now()) }
                    ?.takeIf { it.kind != com.alforjadigital.ultimatemaps.core.search.OpeningHours.Summary.Kind.UNKNOWN }
                val subtitle = listOfNotNull(hours?.let { com.alforjadigital.ultimatemaps.places.openingText(it) }, subtitleOf(r.category, r.address))
                    .joinToString(" · ").ifEmpty { null }
                // A result of the online geocoder is marked, so it is never taken for a place of the downloaded map.
                val shown = if (r.online) listOfNotNull(stringResource(R.string.search_online_label), subtitle).joinToString(" · ") else subtitle
                PanelRow(r.name, shown, distanceText(r), { actions.onPickResult(r) }, tag = if (r.online) "search_result_online" else "search_result")
            }
            if (state.results.any { it.online }) {
                item(key = "online_attribution") { PanelNote(stringResource(R.string.search_online_attribution), "search_online_attribution") }
            }
            if (state.category?.hasHours == true && state.openNow && state.withoutHours > 0) {
                item(key = "open_now_hidden") { PanelNote(stringResource(R.string.open_now_hidden, state.withoutHours), "open_now_hidden") }
            }
            if (state.category != null && state.results.isNotEmpty()) {
                item(key = "category_note") { PanelNote(stringResource(R.string.category_distance_note), "category_note") }
            }
        }
    }
}

@Composable
private fun NoRegions() {
    Column(Modifier.fillMaxWidth().testTag("search_no_regions")) {
        BasicText(stringResource(R.string.search_no_regions_title), style = Mapas.typography.callout.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.search_no_regions_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
    }
}
