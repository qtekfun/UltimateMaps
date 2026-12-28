package com.alforjadigital.ultimatemaps.nav

import kotlin.test.assertTrue
import kotlin.test.assertEquals
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.geo.distanceTo
import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.map.SimulatedLocationSource
import com.alforjadigital.ultimatemaps.core.nav.NavConfig
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.nav.NavStatus
import com.alforjadigital.ultimatemaps.core.nav.NavigationSession
import com.alforjadigital.ultimatemaps.core.nav.RouteGeometry
import com.alforjadigital.ultimatemaps.core.routing.Maneuver
import com.alforjadigital.ultimatemaps.core.routing.RouteGuidance
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Someone who does not take the turns of the route, in a town of square blocks: where the arrow is drawn, ten times a second. */
@OptIn(ExperimentalCoroutinesApi::class)
class RerouteWalkTest {
    private val block = 80.0
    private fun ll(x: Double, y: Double) = LatLon(40.0 + y / 111_194.93, -3.0 + x / (111_194.93 * cos(Math.toRadians(40.0))))
    private fun xy(p: LatLon) = doubleArrayOf((p.lon + 3.0) * 111_194.93 * cos(Math.toRadians(40.0)), (p.lat - 40.0) * 111_194.93)

    /** The shortest way along the streets from the point of the nearest street, as the engine does. */
    private fun plan(from: LatLon, to: IntArray): RoutePlan {
        val (x, y) = xy(from)
        val cx = (x / block).roundToInt() * block
        val cy = (y / block).roundToInt() * block
        val pts = ArrayList<LatLon>()
        val tx = to[0] * block
        val ty = to[1] * block
        if (abs(x - cx) < abs(y - cy)) { // on a north-south street
            pts += ll(cx, y)
            val ny = if (ty > y) Math.ceil(y / block) * block else Math.floor(y / block) * block
            pts += ll(cx, ny)
            var px = cx
            while (abs(px - tx) > 1) { px += if (tx > px) block else -block; pts += ll(px, ny) }
            var py = ny
            while (abs(py - ty) > 1) { py += if (ty > py) block else -block; pts += ll(tx, py) }
        } else {
            pts += ll(x, cy)
            val nx = if (tx > x) Math.ceil(x / block) * block else Math.floor(x / block) * block
            pts += ll(nx, cy)
            var py = cy
            while (abs(py - ty) > 1) { py += if (ty > py) block else -block; pts += ll(nx, py) }
            var px = nx
            while (abs(px - tx) > 1) { px += if (tx > px) block else -block; pts += ll(px, ty) }
        }
        if (pts.size < 2) pts += pts[0]
        return RoutePlan(pts, RouteGeometry(pts).totalMeters, 600.0, RouteGuidance(listOf(Maneuver(pts.size - 1, TurnType.ARRIVE))))
    }

    private val grid = (-14..14).flatMap { k -> listOf((-14..14).map { ll(k * block, it * block) }, (-14..14).map { ll(it * block, k * block) }) }

    class Out(var reroutes: Int = 0, val errors: ArrayList<Double> = ArrayList(), val speeds: ArrayList<Double> = ArrayList(), val log: StringBuilder = StringBuilder())

    fun walk(seed: Long, profile: RoutingProfile, v: Double, noise: Double, obeys: Boolean = false, streets: Boolean = true): Out {
        val out = Out()
        val rnd = Random(seed)
        val dest = intArrayOf(8, 9)
        runTest {
            val source = SimulatedLocationSource()
            val s = NavigationSession(plan(ll(0.0, 0.0), dest), source, backgroundScope, NavConfig().forProfile(profile), { f, _ -> delay(40); plan(f, dest) }, streets = { _, _ -> if (streets) grid else null }, clock = { testScheduler.currentTime + 1_000L })
            s.start()
            val puck = PuckInterpolator()
            var shown: RoutePlan? = null
            var last: NavState? = null
            var x = 0.0
            var y = 0.0
            var dir = if (rnd.nextBoolean()) 0 else 1
            var bx = 0.0
            var by = 0.0
            var toCorner = block
            var turned = 0
            for (sec in 1..300) {
                val rg = RouteGeometry(s.route.value.geometry)
                if (obeys) {
                    val m = com.alforjadigital.ultimatemaps.core.nav.RouteMatch()
                    rg.search(ll(x, y).lat, ll(x, y).lon, 0.0, rg.totalMeters, Double.NaN, 0.0, m)
                    val a = minOf(m.along + v, rg.totalMeters)
                    val q = xy(rg.pointAt(a))
                    x = q[0]
                    y = q[1]
                    dir = if (abs(rg.bearingAt(a) - 90f) < 45) 0 else 1
                } else {
                    var step = v
                    while (step > 0) {
                        val m = minOf(step, toCorner)
                        if (dir == 0) x += m else if (dir == 1) y += m else if (dir == 2) x -= m else y -= m
                        toCorner -= m
                        step -= m
                        if (toCorner <= 0.0) { toCorner = block; if (rnd.nextInt(3) == 0) { dir = if (dir == 0) 1 else 0; turned++ } }
                    }
                }
                bx = 0.95 * bx + noise * sqrt(1 - 0.95 * 0.95) * rnd.nextGaussian()
                by = 0.95 * by + noise * sqrt(1 - 0.95 * 0.95) * rnd.nextGaussian()
                source.emit(LocationFix(ll(x + bx, y + by), (noise * 0.8).toFloat().coerceAtLeast(4f), (if (dir == 0) 90f else 0f) + (rnd.nextGaussian() * 10).toFloat(), v.toFloat(), testScheduler.currentTime + 1_000L))
                for (k in 1..10) {
                    delay(100)
                    testScheduler.runCurrent()
                    val st = s.state.value
                    if (st !== last) {
                        if (st.route !== shown) { puck.setRoute(st.route?.geometry?.let(::RouteGeometry)); shown = st.route }
                        val nav = st.asDriven()
                        puck.onFix(testScheduler.currentTime, nav.position.lat, nav.position.lon, nav.traveledMeters, nav.speedMps, nav.bearingDegrees.toDouble(), nav.routeRevision, onRoute = nav.offRouteMeters <= 60.0 && nav.offRoutePosition == null)
                        if (last?.routeRevision != st.routeRevision && last != null) { out.reroutes++; out.log.append("$sec reroute start ${st.route!!.geometry.first().distanceTo(ll(x, y)).roundToInt()} m away\n") }
                        last = st
                    }
                    val beforeLat = puck.lat
                    val beforeLon = puck.lon
                    puck.advance(testScheduler.currentTime)
                    if (st.status == NavStatus.ARRIVED) return@runTest
                    val e = LatLon(puck.lat, puck.lon).distanceTo(ll(x, y))
                    val moved = if (beforeLat.isNaN()) 0.0 else LatLon(beforeLat, beforeLon).distanceTo(LatLon(puck.lat, puck.lon)) * 10
                    out.errors += e
                    out.speeds += moved
                    if (k == 10 && (e > 40 || moved > 2.5 * v + 1)) out.log.append("$sec ${st.status} rev ${st.routeRevision} drawn ${e.roundToInt()} m off, moving ${"%.1f".format(moved)} m/s, along ${st.traveledMeters.roundToInt()}, off ${st.offRouteMeters.roundToInt()} true ${x.roundToInt()},${y.roundToInt()} gps ${hypot(bx, by).roundToInt()}\n")
                }
            }
        }
        return out
    }

    private fun median(l: List<Double>) = l.sorted()[l.size / 2]
    private val seeds = 1L..6L

    @Test fun `whoever follows the route is never sent another way`() {
        for (noise in listOf(8.0, 12.0)) {
            val runs = seeds.map { walk(it, RoutingProfile.FOOT, 1.4, noise, obeys = true) }
            assertEquals(0, runs.sumOf { it.reroutes }, "with an error of $noise m")
            assertTrue(median(runs.flatMap { it.errors }) < 6.0)
        }
    }

    @Test fun `whoever goes another way sees the arrow with them and gets a new route, without a chain of them`() {
        for (streets in listOf(true, false)) {
            val runs = seeds.map { walk(it, RoutingProfile.FOOT, 1.4, 8.0, obeys = false, streets = streets) }
            assertTrue(runs.all { it.reroutes in 1..9 }, "streets=$streets: ${runs.map { it.reroutes }}")
            assertTrue(median(runs.flatMap { it.errors }) < if (streets) 6.0 else 12.0)
            val speeds = runs.flatMap { it.speeds }
            assertTrue(speeds.count { it > 4.5 } < speeds.size / 50, "the arrow ran after the walker")
        }
    }
}
