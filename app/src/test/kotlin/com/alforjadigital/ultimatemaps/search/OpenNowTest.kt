package com.alforjadigital.ultimatemaps.search

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.HoursSource
import com.alforjadigital.ultimatemaps.core.search.PlaceExtras
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.places.PlaceExtrasSection
import com.alforjadigital.ultimatemaps.ui.theme.MapasTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenNowTest {
    @get:Rule
    val rule = createComposeRule()

    private val monday22 = LocalDateTime.of(2026, 12, 28, 22, 0)
    private fun shop(name: String, lat: Double, hours: String?) = SearchResult(name, LatLon(lat, -3.7), extras = PlaceExtras(openingHours = hours))
    private val limits = ArrayList<Int>()

    private val engine = object : SearchEngine {
        override fun search(query: String, near: LatLon?, limit: Int) = emptyList<SearchResult>()
        override fun searchCategory(categoryName: String, near: LatLon?, limit: Int): List<SearchResult> {
            limits += limit
            return listOf(
                shop("late and far", 40.03, "24/7"), shop("closed", 40.001, "Mo-Sa 09:00-21:30"),
                shop("late", 40.02, "Mo-Su 09:00-23:00"), shop("unknown", 40.002, null),
            )
        }
        override fun close() = Unit
    }

    private val search = SearchCoordinator(
        CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
        object : InstalledRegions { override fun coreMaps() = CoreMaps(File("."), 1) }, { engine },
        near = { LatLon(40.0, -3.7) }, clock = { 0L }, log = LogcatSearchLog, now = { monday22 },
    )

    @Test fun `only what is open now, nearest first, and how many say nothing`() {
        search.browseCategory(PlaceCategory.SUPERMARKET, "supermarket")
        assertEquals(listOf("closed", "unknown", "late", "late and far"), search.state.results.map { it.name })
        search.setOpenNow(true)
        assertEquals(listOf("late", "late and far"), search.state.results.map { it.name })
        assertEquals(1, search.state.withoutHours)
        assertEquals(listOf(20, SearchCoordinator.OPEN_POOL), limits)
        search.setOpenNow(false)
        assertEquals(4, search.state.results.size)
    }

    @Test fun `a category without hours ignores the filter`() {
        search.setOpenNow(true)
        search.browseCategory(PlaceCategory.DRINKING_WATER, "water")
        assertEquals(4, search.state.results.size)
    }

    @Test fun `the card says who publishes the hours and when they were read`() {
        val extras = PlaceExtras(openingHours = "Mo-Sa 09:00-21:30", hoursSource = HoursSource("Dia", 20_799))
        rule.setContent { MapasTheme(darkTheme = false) { PlaceExtrasSection(LatLon(40.0, -3.7), extras, {}, {}, { monday22 }) } }
        rule.onNodeWithTag("place_hours_source").assertIsDisplayed()
        rule.onNodeWithText("Hours published by Dia, read on Dec 12, 2026. Public holidays may differ.").assertIsDisplayed()
    }
}
