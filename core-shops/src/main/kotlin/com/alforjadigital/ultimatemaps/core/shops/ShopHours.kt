package com.alforjadigital.ultimatemaps.core.shops

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.HoursSource
import com.alforjadigital.ultimatemaps.core.search.PlaceExtras
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import java.text.Normalizer
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Puts the hours that a chain publishes on the places of the map. A place takes them when its name is the one of the chain
 * and the chain has a shop within [MAX_METERS]. They win over the hours of OpenStreetMap, which nobody may have reviewed for
 * years, unless the chain was asked more than [FRESH_DAYS] ago: then they only fill a gap.
 */
class ShopHours(private val data: () -> ShopDataset, private val today: () -> Long = { System.currentTimeMillis() / 86_400_000L }) {

    fun enrich(results: List<SearchResult>): List<SearchResult> = if (data().size == 0) results else results.map(::enrich)

    fun enrich(result: SearchResult): SearchResult {
        val d = data()
        val brand = brandOf(result.name, d.brands)
        if (brand < 0) return result
        val i = nearest(d, brand, result.point)
        if (i < 0) return result
        val day = d.dayOf[i].toLong() and 0xFFFF
        val old = result.extras ?: PlaceExtras()
        if (!old.openingHours.isNullOrBlank() && today() - day > FRESH_DAYS) return result
        return result.copy(
            extras = old.copy(openingHours = d.hours[d.hoursOf[i].toInt() and 0xFFFF], hoursSource = HoursSource(d.brands[brand], day)),
        )
    }

    private fun nearest(d: ShopDataset, brand: Int, at: LatLon): Int {
        val k = cos(Math.toRadians(at.lat)).coerceAtLeast(0.01)
        var best = -1
        var bestMeters = MAX_METERS
        for (i in 0 until d.size) {
            if (d.brandOf[i].toInt() and 0xFF != brand) continue
            val dLat = (d.latE6[i] / 1e6 - at.lat) * METERS_PER_DEGREE
            if (dLat > MAX_METERS || dLat < -MAX_METERS) continue
            val meters = hypot(dLat, (d.lonE6[i] / 1e6 - at.lon) * METERS_PER_DEGREE * k)
            if (meters <= bestMeters) {
                best = i
                bestMeters = meters
            }
        }
        return best
    }

    companion object {
        /** The position of the chain and the one of the map differ by the size of the shop and its car park. */
        const val MAX_METERS = 150.0
        const val FRESH_DAYS = 90L
        private const val METERS_PER_DEGREE = 111_194.9266
        private val MARKS = Regex("\\p{M}+")
        private val SPLIT = Regex("[^a-z0-9]+")
        private val BEFORE = setOf("supermercado", "supermercados", "supermercat", "supermercats", "super", "tienda", "maxi")

        /** "dia" is also a common word ("Bar del Día"): with it, every other word must be one that the chain uses. */
        private val WITH_DIA = BEFORE + setOf("la", "plaza", "de", "market", "go", "fresh", "express", "city")

        /** Index in [brands] of the chain that [name] names, or -1. "Parking Lidl" is not a Lidl. */
        internal fun brandOf(name: String, brands: List<String>): Int {
            val words = MARKS.replace(Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD), "").split(SPLIT).filter { it.isNotEmpty() }
            val rest = words.dropWhile { it in BEFORE }
            if (rest.isEmpty()) return -1
            return brands.indexOfFirst { b ->
                val brand = b.lowercase()
                if (brand == "dia") "dia" in words && (words - "dia").all { it in WITH_DIA }
                else rest[0] == brand || (rest.size > 1 && rest[0] + rest[1] == brand)
            }
        }
    }
}
