package com.alforjadigital.ultimatemaps.route

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.SlowRoad
import com.alforjadigital.ultimatemaps.core.traffic.TrafficEstimate
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AroundTrafficTest {
    private fun line(lon: Double) = List(4) { LatLon(40.0 + it * 0.01, lon) }
    private val main = line(-3.0)
    private val second = line(-3.1)
    private val third = line(-3.2)

    private fun estimate(free: Double, delay: Double, vararg ratios: Double) =
        TrafficEstimate(free + delay, delay, ratios.min(), 0.0, 1.0, ratios.toList())

    @Test fun `only the slow steps are told to the engine`() {
        val slow = AroundTraffic.slowRoads(main, estimate(600.0, 300.0, 1.0, 0.3, 0.0))
        assertEquals(listOf(SlowRoad(main[1], main[2], 2), SlowRoad(main[2], main[3], SlowRoad.CLOSED)), slow)
        assertEquals(emptyList(), AroundTraffic.slowRoads(main.drop(1), estimate(600.0, 300.0, 1.0, 0.3, 0.0)))
    }

    @Test fun `a jam on the way around is learnt and the next round avoids both`() = runBlocking {
        val asked = mutableListOf<List<SlowRoad>>()
        val found = AroundTraffic.find(
            main, estimate(600.0, 900.0, 1.0, 0.2, 1.0), 60.0,
            route = { slow -> asked += slow; RoutePlan(if (asked.size == 1) second else third, 1_000.0, if (asked.size == 1) 700.0 else 800.0) },
            estimate = { if (it.geometry == second) estimate(700.0, 600.0, 0.3, 1.0, 1.0) else estimate(800.0, 0.0, 1.0, 1.0, 1.0) },
        )
        assertEquals(listOf(1, 2), asked.map { it.size })
        assertEquals(third, assertNotNull(found).plan.geometry)
        assertEquals(asked[1], found.slowRoads)
    }

    @Test fun `the same route again or a saving too small is no offer`() = runBlocking {
        val jam = estimate(600.0, 300.0, 1.0, 0.3, 1.0)
        assertNull(AroundTraffic.find(main, jam, 60.0, { RoutePlan(main, 1.0, 600.0) }, { jam }))
        assertNull(AroundTraffic.find(main, jam, 60.0, { RoutePlan(second, 1.0, 870.0) }, { estimate(870.0, 0.0, 1.0, 1.0, 1.0) }))
        assertNull(AroundTraffic.find(main, jam, 60.0, { null }, { jam }))
    }

    @Test fun `light traffic does not start a calculation`() = runBlocking {
        assertNull(AroundTraffic.find(main, estimate(600.0, 30.0, 0.8, 1.0, 1.0), 60.0, { error("asked") }, { error("asked") }))
    }
}
