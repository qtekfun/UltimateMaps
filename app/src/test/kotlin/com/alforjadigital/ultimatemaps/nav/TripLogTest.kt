package com.alforjadigital.ultimatemaps.nav

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.nav.NavStatus
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import java.nio.file.Files
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TripLogTest {
    private val dir = Files.createTempDirectory("trips").toFile().resolve("t")
    private var on = true
    private var time = 0L
    private fun log(max: Long = 3_000_000) = TripLog(dir, { on }, Executor { it.run() }, max) { ++time }
    private val fix = LocationFix(LatLon(1.0, 2.0), 5f, 90f, 1.2f, 1000)
    private fun state(route: RoutePlan) = NavState(
        NavStatus.ON_ROUTE, LatLon(1.0, 2.0), 0f, 10.0, 90.0, 60.0, null, null, null, false, emptyList(), false, 1.0, 3.0, 0, route = route,
    )
    private fun route() = RoutePlan(listOf(LatLon(1.0, 2.0), LatLon(1.1, 2.1)), 100.0, 60.0)

    @Test fun `nothing is written until it is turned on, nor without a navigation`() {
        on = false
        log().onFix(fix, state(route()))
        on = true
        log().onFix(fix, null)
        assertFalse(dir.exists())
    }

    @Test fun `each route once, each fix, the last three trips, and all of it can be deleted`() {
        val l = log()
        val first = state(route())
        repeat(3) { l.onFix(fix, first) }
        l.onFix(fix, state(route()))
        l.onNavigationEnded(true)
        val text = l.read()
        assertEquals(2, text.lines().count { it.startsWith("ROUTE") })
        assertEquals(4, text.lines().count { it.startsWith("FIX") })
        assertTrue("END arrived=true" in text)
        repeat(5) { l.onNavigationStarted(false); l.onFix(fix, first) }
        assertEquals(3, l.read().lines().count { it == "TRIP 1" })
        l.clear()
        assertTrue(l.isEmpty())
    }

    @Test fun `a trip does not grow without end`() {
        val l = log(max = 2_000)
        val s = state(route())
        repeat(500) { l.onFix(fix, s) }
        assertTrue(l.read().length < 2_500)
    }
}
