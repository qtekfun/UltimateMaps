package com.alforjadigital.ultimatemaps.route

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.SlowRoad
import com.alforjadigital.ultimatemaps.core.traffic.TrafficEstimate

/**
 * Looks for a way around the jams of a route, with the routing done on the phone. The engine is told which steps of the route
 * are slow and calculates again; the traffic of what it finds is read too, and if there are jams there, it tries once more
 * knowing both. So only the traffic along a few routes is ever asked for, not that of the whole area.
 */
object AroundTraffic {
    /** Each round is a full route calculation. */
    const val MAX_ROUNDS = 3

    /** Delays below this are not worth a calculation. */
    const val MIN_DELAY_SECONDS = 60.0

    /** [slowRoads] is what the engine needs to give [plan] again. */
    data class Found(val plan: RoutePlan, val traffic: TrafficEstimate, val slowRoads: List<SlowRoad>)

    /** The steps of [geometry] that [traffic] says are slow; none when the two do not match. */
    fun slowRoads(geometry: List<LatLon>, traffic: TrafficEstimate): List<SlowRoad> {
        if (traffic.stepRatios.size != geometry.size - 1) return emptyList()
        return traffic.stepRatios.mapIndexedNotNull { i, ratio ->
            val level = if (ratio <= 0.0) SlowRoad.CLOSED else SlowRoad.levelOf(ratio)
            level?.let { SlowRoad(geometry[i], geometry[i + 1], it) }
        }
    }

    /**
     * The fastest route found that saves at least [minSavingSeconds] over the one along [geometry], both with their traffic;
     * null if there is none. [route] calculates with the given slow roads and [estimate] reads the traffic of a route.
     */
    suspend fun find(
        geometry: List<LatLon>,
        traffic: TrafficEstimate,
        minSavingSeconds: Double,
        route: suspend (List<SlowRoad>) -> RoutePlan?,
        estimate: suspend (RoutePlan) -> TrafficEstimate?,
    ): Found? {
        if (traffic.delaySeconds < MIN_DELAY_SECONDS && !traffic.hasClosure) return null
        var slow = slowRoads(geometry, traffic)
        val seen = mutableListOf(geometry)
        var best: Found? = null
        repeat(MAX_ROUNDS) {
            if (slow.isEmpty()) return best
            val plan = route(slow) ?: return best
            if (plan.geometry.size < 2 || plan.geometry in seen) return best // the engine has nothing better to offer
            seen += plan.geometry
            val t = estimate(plan) ?: return best
            val limit = best?.traffic?.adjustedSeconds ?: (traffic.adjustedSeconds - minSavingSeconds)
            if (t.adjustedSeconds < limit || (best == null && t.adjustedSeconds <= limit)) best = Found(plan, t, slow)
            if (t.delaySeconds < MIN_DELAY_SECONDS && !t.hasClosure) return best
            slow = (slow + slowRoads(plan.geometry, t)).distinctBy { it.from to it.to }
        }
        return best
    }
}
