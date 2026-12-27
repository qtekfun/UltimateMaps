package com.qtekfun.ultimatemaps.shops

import com.qtekfun.ultimatemaps.core.geo.LatLon
import com.qtekfun.ultimatemaps.core.search.SearchEngine
import com.qtekfun.ultimatemaps.core.search.SearchResult
import com.qtekfun.ultimatemaps.core.shops.ShopHours

/** The search of the core with the hours that the chains publish on its results (phone and car). */
internal class ShopHoursSearchEngine(private val engine: SearchEngine, private val hours: ShopHours) : SearchEngine by engine {
    override fun search(query: String, near: LatLon?, limit: Int): List<SearchResult> = hours.enrich(engine.search(query, near, limit))

    override fun searchCategory(categoryName: String, near: LatLon?, limit: Int): List<SearchResult> =
        hours.enrich(engine.searchCategory(categoryName, near, limit))
}
