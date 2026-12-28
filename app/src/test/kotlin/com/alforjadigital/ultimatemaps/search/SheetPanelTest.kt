package com.alforjadigital.ultimatemaps.search

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.alforjadigital.ultimatemaps.core.data.SqlitePlacesRepository
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.places.DefaultList
import com.alforjadigital.ultimatemaps.places.LongSetting
import com.alforjadigital.ultimatemaps.places.PanelMode
import com.alforjadigital.ultimatemaps.places.PlaceInfo
import com.alforjadigital.ultimatemaps.places.PlacesController
import com.alforjadigital.ultimatemaps.places.PlacesService
import com.alforjadigital.ultimatemaps.places.toPlaceInfo
import com.alforjadigital.ultimatemaps.ui.theme.MapasTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SheetPanelTest {
    @get:Rule
    val rule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val picked = mutableListOf<SearchResult>()
    private val shared = mutableListOf<PlaceInfo>()
    private val routed = mutableListOf<PlaceInfo>()

    private val sol = SearchResult("Puerta del Sol", LatLon(40.41689, -3.70351), "Madrid", "Square")

    private val search = SearchCoordinator(
        scope, Dispatchers.IO, object : InstalledRegions { override fun coreMaps(): CoreMaps? = null }, { error("not used") }, near = { null }, clock = { 0L },
        log = LogcatSearchLog,
    )

    private val places = PlacesController(
        scope, Dispatchers.IO,
        lazy {
            val repo = SqlitePlacesRepository(AndroidSQLiteDriver(), ":memory:")
            val setting = object : LongSetting {
                var v: Long? = null
                override fun get() = v
                override fun set(value: Long) { v = value }
            }
            PlacesService(repo, DefaultList(repo, setting) { "Favorites" })
        },
        near = { LatLon(40.4168, -3.7038) }, onMarkers = {},
    )

    private val actions = PanelActions(
        onPickResult = { picked += it },
        onShowSaved = {},
        onRoute = { routed += it },
        onShare = { shared += it },
        onImport = {}, onExport = {}, onFocusField = {},
    )

    private fun show() = rule.setContent { MapasTheme(darkTheme = false) { SheetPanel(search, places, actions) } }

    @After fun tearDown() = scope.cancel()

    @Test
    fun withoutInstalledRegionsTheEmptyStateIsShown() {
        search.state.regionsAvailable = false
        show()
        rule.onNodeWithTag("search_no_regions").assertIsDisplayed()
        rule.onNodeWithText("No regions installed").assertIsDisplayed()
    }

    @Test
    fun tappingAResultReportsIt() {
        search.state.regionsAvailable = true
        search.state.results = listOf(sol)
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithText("Puerta del Sol").assertIsDisplayed()
        rule.onNodeWithText("Square · Madrid").assertIsDisplayed()
        rule.onNodeWithTag("search_result").performClick()
        assertEquals(listOf(sol), picked)
    }

    @Test
    fun categoryResultsShowTheDistanceAndTheNoteAndTheChipsAreThere() {
        search.state.regionsAvailable = true
        search.state.category = PlaceCategory.PHARMACY
        search.state.results = listOf(sol.copy(distanceMeters = 350.0))
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithTag("category_row").assertIsDisplayed()
        rule.onNodeWithTag("category_pharmacy").assertIsDisplayed()
        rule.onNodeWithText("350 m").assertIsDisplayed()
        rule.onNodeWithTag("category_note").assertIsDisplayed()
        rule.onNodeWithTag("search_result").performClick()
        assertEquals(listOf(sol.copy(distanceMeters = 350.0)), picked)
    }

    @Test
    fun aTypedHouseNumberTheMapLacksIsSaidAboveTheStreets() {
        search.state.regionsAvailable = true
        search.state.query = "calle del pensamiento 2"
        search.state.results = listOf(SearchResult("Calle del Pensamiento", LatLon(40.328, -3.761), "Leganés", "Residential street"))
        search.state.numberMissing = "2"
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithTag("search_number_missing").assertIsDisplayed()
        rule.onNodeWithText("The map data has no address number 2 there, so the matching streets are shown.").assertIsDisplayed()
        rule.onNodeWithText("Residential street · Leganés").assertIsDisplayed()
    }

    @Test
    fun withoutAMissingNumberThereIsNoNote() {
        search.state.regionsAvailable = true
        search.state.results = listOf(sol)
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithTag("search_number_missing").assertDoesNotExist()
    }

    private fun showWithWebHandoff(opened: MutableList<String>) {
        val withWeb = PanelActions(
            onPickResult = { picked += it }, onShowSaved = {}, onRoute = {}, onShare = {},
            onImport = {}, onExport = {}, onFocusField = {},
            onSearchOnWeb = { opened += it },
        )
        rule.setContent { MapasTheme(darkTheme = false) { SheetPanel(search, places, withWeb) } }
    }

    @Test
    fun noResultsOffersTheGoogleMapsWebSearchWhenTheFlavorProvidesIt() {
        search.state.regionsAvailable = true
        search.state.query = "zzzz"
        search.state.results = emptyList()
        search.state.status = SearchStatus.DONE
        val opened = mutableListOf<String>()
        showWithWebHandoff(opened)
        rule.onNodeWithText("No results").assertIsDisplayed()
        rule.onNodeWithText("Search on Google Maps (web)").assertIsDisplayed()
        rule.onNodeWithTag("search_web_google_note").assertIsDisplayed()
        rule.onNodeWithTag("search_web_google").performClick()
        assertEquals(listOf("zzzz"), opened)
    }

    @Test
    fun theWebSearchRowIsNotThereWithResultsOrWithoutTheHook() {
        search.state.regionsAvailable = true
        search.state.query = "sol"
        search.state.results = listOf(sol)
        search.state.status = SearchStatus.DONE
        showWithWebHandoff(mutableListOf())
        rule.onNodeWithTag("search_web_google").assertDoesNotExist()
    }

    @Test
    fun withoutTheHookNoWebRowIsShownEvenWithNoResults() {
        search.state.regionsAvailable = true
        search.state.query = "zzzz"
        search.state.results = emptyList()
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithTag("search_web_google").assertDoesNotExist()
    }

    @Test
    fun aMissingHouseNumberAlsoOffersTheWebSearch() {
        search.state.regionsAvailable = true
        search.state.query = "calle del pensamiento 2"
        search.state.results = listOf(SearchResult("Calle del Pensamiento", LatLon(40.328, -3.761), "Leganés", "Residential street"))
        search.state.numberMissing = "2"
        search.state.status = SearchStatus.DONE
        showWithWebHandoff(mutableListOf())
        rule.onNodeWithTag("search_web_google").assertIsDisplayed()
    }

    @Test
    fun onlineResultsAreMarkedAndCreditedAndAnOnlineLookupReplacesNoResults() {
        search.state.regionsAvailable = true
        search.state.query = "cafe luna"
        search.state.status = SearchStatus.DONE
        search.state.onlineSearching = true
        show()
        rule.onNodeWithText("Searching online…").assertIsDisplayed()
        rule.onNodeWithText("No results").assertDoesNotExist()
        search.state.onlineSearching = false
        search.state.results = listOf(sol.copy(name = "Cafe Luna", category = "Cafe", address = "Madrid", online = true))
        rule.onNodeWithText("Online · Cafe · Madrid").assertIsDisplayed()
        rule.onNodeWithTag("search_online_attribution").assertIsDisplayed()
        rule.onNodeWithTag("search_result_online").performClick()
        assertEquals("Cafe Luna", picked.single().name)
    }

    @Test
    fun anOnlineFailureIsSaidUnderTheOfflineAnswer() {
        search.state.regionsAvailable = true
        search.state.query = "cafe luna"
        search.state.status = SearchStatus.DONE
        search.state.onlineFailed = true
        show()
        rule.onNodeWithText("No results").assertIsDisplayed()
        rule.onNodeWithTag("search_online_failed").assertIsDisplayed()
    }

    @Test
    fun anEmptyCategoryResultSaysNothingWasFound() {
        search.state.regionsAvailable = true
        search.state.category = PlaceCategory.ATM
        search.state.results = emptyList()
        search.state.status = SearchStatus.DONE
        show()
        rule.onNodeWithText("Nothing found nearby in the downloaded maps.").assertIsDisplayed()
    }

    @Test
    fun placeCardShowsDetailsAndSavesToFavorites() {
        places.showCard(sol.toPlaceInfo())
        show()
        rule.onNodeWithTag("place_name").assertIsDisplayed()
        rule.onNodeWithText("Puerta del Sol").assertIsDisplayed()
        rule.onNodeWithTag("place_subtitle").assertIsDisplayed()
        rule.onNodeWithText("40.41689, -3.70351").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsDisplayed()

        rule.onNodeWithTag("place_save").performClick()
        rule.waitUntil(30_000) { places.state.cardSavedId != null }
        rule.onNodeWithText("Saved").assertIsDisplayed()
        rule.onNodeWithText("Saved in Favorites").assertIsDisplayed()

        rule.onNodeWithTag("place_share").performClick()
        assertEquals(listOf(sol.toPlaceInfo()), shared)
        rule.onNodeWithTag("place_route").performClick()
        assertEquals(listOf(sol.toPlaceInfo()), routed)
    }

    @Test
    fun savedPlaceShowsUpInTheListsTabSortedAndSearchable() {
        places.showCard(sol.toPlaceInfo())
        places.toggleSaved()
        rule.waitUntil(30_000) { places.state.cardSavedId != null }
        places.closeCard()
        show()

        rule.onNodeWithTag("tab_lists").performClick()
        rule.waitUntil(30_000) { places.state.mode == PanelMode.LISTS && places.state.lists.isNotEmpty() }
        rule.onNodeWithText("Favorites").assertIsDisplayed()
        rule.onNodeWithTag("list_row").performClick()
        rule.waitUntil(30_000) { places.state.openList != null && places.state.rows.isNotEmpty() }
        assertNotNull(places.state.rows.single().distanceMeters)
        rule.onAllNodesWithTag("place_row").assertCountEquals(1)
        rule.onNodeWithTag("sort_name").performClick()
        rule.onNodeWithTag("list_import").assertIsDisplayed()
        rule.onNodeWithTag("list_export_gpx").assertIsDisplayed()
        rule.onNodeWithTag("list_export_kml").assertIsDisplayed()

        places.setQuery("zzz")
        rule.waitUntil(30_000) { places.state.rows.isEmpty() }
        rule.onNodeWithTag("list_empty").assertIsDisplayed()
        rule.onNode(hasTestTag("place_row")).assertDoesNotExist()
    }
}
