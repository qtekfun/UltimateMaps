package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.core.geo.CoordinateQuery
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.geo.distanceTo
import com.alforjadigital.ultimatemaps.core.search.OnlineGeocoder
import com.alforjadigital.ultimatemaps.core.search.OnlineOutcome
import com.alforjadigital.ultimatemaps.core.search.OnlineSearch
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.search.InstalledRegions
import com.alforjadigital.ultimatemaps.search.SearchBackend
import com.alforjadigital.ultimatemaps.search.sortedByDistance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One row of a search in the car. */
data class CarHit(val name: String, val point: LatLon, val address: String?, val meters: Double?)

sealed interface CarFound {
    data class Hits(val list: List<CarHit>) : CarFound
    data object NoMaps : CarFound
    data object Failed : CarFound
}

/**
 * The phone's search for the car screen: the same offline engine under the same [lock] (one core per process), and the same optional
 * online fallback, asked only for a text the driver submitted and only when the offline maps know nothing about it.
 */
class CarSearch(
    private val io: CoroutineDispatcher,
    private val regions: InstalledRegions,
    private val backend: SearchBackend,
    private val lock: Mutex,
    private val online: OnlineGeocoder,
) {
    suspend fun text(query: String, near: LatLon?, limit: Int, submitted: Boolean): CarFound {
        val text = query.trim()
        CoordinateQuery.parse(text, near)?.let { typed ->
            val name = typed.plusCode ?: CoordinateQuery.formatDecimal(typed.point)
            return CarFound.Hits(listOf(hit(SearchResult(name, typed.point), near)))
        }
        val offline = run { it.search(text, near, limit) }
        val nothing = offline.problem == CarFound.NoMaps || offline.list?.isEmpty() == true
        if (nothing && submitted && online.enabled && text.length >= OnlineSearch.MIN_QUERY_CHARS) {
            val answer = online.search(text, near, limit)
            if (answer is OnlineOutcome.Found && answer.results.isNotEmpty()) return hits(answer.results, near, limit)
        }
        return answer(offline, near, limit)
    }

    /** [name] is the category in the language of the app, as the engine knows it. Nearest first. */
    suspend fun category(name: String, near: LatLon?, limit: Int): CarFound {
        // The engine returns the best ones, not the nearest: ask for more than fit, and then sort.
        val found = run { it.searchCategory(name, near, CATEGORY_POOL) }
        return answer(Raw(found.list?.let { sortedByDistance(it, near) }, found.problem), near, limit)
    }

    /** What the engine said: a list, or why there is none. */
    private class Raw(val list: List<SearchResult>?, val problem: CarFound? = null)

    private fun answer(raw: Raw, near: LatLon?, limit: Int): CarFound = raw.problem ?: hits(raw.list.orEmpty(), near, limit)

    private suspend fun run(search: (SearchEngine) -> List<SearchResult>): Raw = withContext(io) {
        lock.withLock {
            try {
                val maps = regions.coreMaps() ?: return@withLock Raw(null, CarFound.NoMaps)
                Raw(search(backend.open(maps)))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Raw(null, CarFound.Failed) // the message could carry the text searched: it is not kept
            }
        }
    }

    private fun hits(list: List<SearchResult>, near: LatLon?, limit: Int) = CarFound.Hits(list.take(limit).map { hit(it, near) })

    private fun hit(r: SearchResult, near: LatLon?) =
        CarHit(r.name.ifBlank { r.category ?: CoordinateQuery.formatDecimal(r.point) }, r.point, r.address ?: r.category, near?.distanceTo(r.point))

    private companion object {
        const val CATEGORY_POOL = 40
    }
}
