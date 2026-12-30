package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.OnlineGeocoder
import com.alforjadigital.ultimatemaps.core.search.OnlineOutcome
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.search.CoreMaps
import com.alforjadigital.ultimatemaps.search.InstalledRegions
import com.alforjadigital.ultimatemaps.search.SearchBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CarSearchTest {
    private val here = LatLon(40.0, -3.0)
    private var maps: CoreMaps? = CoreMaps(File("maps"), 1)
    private var offline: () -> List<SearchResult> = { emptyList() }
    private var onlineOn = true
    private val askedOnline = mutableListOf<String>()

    private val engine = object : SearchEngine {
        override fun search(query: String, near: LatLon?, limit: Int) = offline()
        override fun close() = Unit
    }
    private val online = object : OnlineGeocoder {
        override val enabled get() = onlineOn
        override suspend fun search(query: String, near: LatLon?, limit: Int): OnlineOutcome {
            askedOnline += query
            return OnlineOutcome.Found(listOf(SearchResult("From the network", here)))
        }
    }
    private val search = CarSearch(
        Dispatchers.Unconfined,
        object : InstalledRegions { override fun coreMaps() = maps },
        object : SearchBackend { override fun open(maps: CoreMaps) = engine },
        Mutex(), online,
    )

    private fun names(found: CarFound) = assertIs<CarFound.Hits>(found).list.map { it.name }

    @Test
    fun `the offline maps answer first, with the distance, and nothing is sent`() = runTest {
        offline = { listOf(SearchResult("Prado", LatLon(40.01, -3.0))) }
        val hit = assertIs<CarFound.Hits>(search.text(" prado ", here, 6, submitted = true)).list.single()
        assertEquals("Prado", hit.name)
        assertEquals(1_112.0, hit.meters!!, 5.0)
        assertTrue(askedOnline.isEmpty())
    }

    @Test
    fun `the network is asked only for a finished text the maps do not know, and only when allowed`() = runTest {
        assertEquals(emptyList(), names(search.text("prado", here, 6, submitted = false)))
        assertTrue(askedOnline.isEmpty())
        assertEquals(listOf("From the network"), names(search.text("prado", here, 6, submitted = true)))
        maps = null
        assertEquals(listOf("From the network"), names(search.text("prado", here, 6, submitted = true)))
        onlineOn = false
        assertEquals(CarFound.NoMaps, search.text("prado", here, 6, submitted = true))
        assertEquals(2, askedOnline.size)
    }

    @Test
    fun `coordinates need no search`() = runTest {
        offline = { error("not asked") }
        val hit = assertIs<CarFound.Hits>(search.text("40.5, -3.5", here, 6, submitted = false)).list.single()
        assertEquals(LatLon(40.5, -3.5), hit.point)
    }

    @Test
    fun `a category lists the nearest first, as many as fit`() = runTest {
        offline = { listOf(3, 1, 2).map { SearchResult("F$it", LatLon(40.0 + it / 100.0, -3.0)) } }
        assertEquals(listOf("F1", "F2"), names(search.category("fuel", here, 2)))
    }

    @Test
    fun `an engine that breaks is told apart from finding nothing`() = runTest {
        offline = { error("broken") }
        assertEquals(CarFound.Failed, search.category("fuel", here, 6))
    }
}
