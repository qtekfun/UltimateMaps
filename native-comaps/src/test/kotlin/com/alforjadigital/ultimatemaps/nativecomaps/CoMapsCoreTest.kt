package com.alforjadigital.ultimatemaps.nativecomaps

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.routing.BikeCycleways
import com.alforjadigital.ultimatemaps.core.routing.RouteOptions
import com.alforjadigital.ultimatemaps.core.routing.RouteRequest
import com.alforjadigital.ultimatemaps.core.routing.SlowRoad
import com.alforjadigital.ultimatemaps.nativecomaps.isolation.CoreProtocol
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeBridge : NativeBridge {
    var initError = ""
    var lastRoute: Triple<Int, List<Double>, Int>? = null
    var routeReply = doubleArrayOf(0.0, 1500.0, 120.0, 40.0, -3.0, 40.1, -3.1)
    var searchReply = arrayOf("Cafe Central", "Calle Mayor 1", "cafe", "40.4168", "-3.7038", "", "", "", "")
    var plainSearches = 0
    var lastSlow: List<Double>? = null
    var categorySearches = 0
    var lastCategoryQuery: String? = null

    override fun init(apk: String, writableDir: String, tmpDir: String, locale: String) = initError
    override fun refreshMaps() = 3
    var trims = 0
    override fun trimCaches() { trims++ }
    override fun search(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String> {
        plainSearches++
        return searchReply
    }

    override fun searchCategory(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String> {
        categorySearches++
        lastCategoryQuery = query
        return searchReply
    }

    override fun route(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): DoubleArray {
        lastRoute = Triple(profile, points.toList(), avoidFlags)
        lastSlow = slowRoads.toList()
        lastBearing = bearing
        return routeReply
    }

    var guidedReply = RawGuidedRoute(routeReply, DoubleArray(0), emptyArray())
    var guidedCalls = 0
    var lastBearing = 0.0

    override fun routeGuidance(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): RawGuidedRoute {
        guidedCalls++
        return guidedReply
    }
}

class CoMapsCoreTest {
    private val a = LatLon(40.0, -3.0)
    private val b = LatLon(40.1, -3.1)

    private fun core(f: FakeBridge = FakeBridge()) = CoMapsCore(f).also { it.init("a.apk", "/maps", "/tmp") }

    @Test fun `the slow roads reach the native core as five numbers each`() {
        val f = FakeBridge()
        val roads = listOf(SlowRoad(a, b, 1), SlowRoad(b, a, SlowRoad.CLOSED))
        core(f).routingEngine().routeDetailed(RouteRequest(a, b, slowRoads = roads))
        assertEquals(listOf(40.0, -3.0, 40.1, -3.1, 1.0, 40.1, -3.1, 40.0, -3.0, 6.0), f.lastSlow)
        val args = CoreProtocol.RouteArgs(0, doubleArrayOf(40.0, -3.0, 40.1, -3.1), 0, 1, true, SlowRoad.flat(roads))
        assertEquals(roads, SlowRoad.ofFlat(CoreProtocol.decodeRoute(CoreProtocol.encodeRoute(args)).slowRoads))
    }

    @Test fun `the heading reaches the native core, and an unknown one is NaN`() {
        val f = FakeBridge()
        core(f).routingEngine().routeDetailed(RouteRequest(a, b, bearingDegrees = 90f))
        assertEquals(90.0, f.lastBearing)
        core(f).routingEngine().routeDetailed(RouteRequest(a, b))
        assertTrue(f.lastBearing.isNaN())
        val args = CoreProtocol.RouteArgs(0, doubleArrayOf(40.0, -3.0, 40.1, -3.1), 0, 1, true, bearing = 270.0)
        assertEquals(270.0, CoreProtocol.decodeRoute(CoreProtocol.encodeRoute(args)).bearing)
    }

    @Test fun `trimming before init does nothing and after init reaches the native core`() {
        val f = FakeBridge()
        val c = CoMapsCore(f)
        c.trimCaches()
        assertEquals(0, f.trims)
        c.init("a.apk", "/maps", "/tmp")
        c.trimCaches()
        assertEquals(1, f.trims)
    }

    @Test fun `init failure is reported`() {
        val f = FakeBridge().apply { initError = "missing classificator" }
        assertFailsWith<IllegalStateException> { CoMapsCore(f).init("a.apk", "/maps", "/tmp") }
    }

    @Test fun `use before init fails`() {
        assertFailsWith<IllegalStateException> { CoMapsCore(FakeBridge()).refreshMaps() }
    }

    @Test fun `search decodes results`() {
        val r = core().searchEngine().search("cafe", a)
        assertEquals(1, r.size)
        assertEquals("Cafe Central", r[0].name)
        assertEquals("cafe", r[0].category)
        assertEquals(LatLon(40.4168, -3.7038), r[0].point)
    }

    @Test fun `category search uses the category mode of the bridge`() {
        val f = FakeBridge()
        val r = core(f).searchEngine().searchCategory(" pharmacy ", a)
        assertEquals(1, r.size)
        assertEquals(1, f.categorySearches)
        assertEquals(0, f.plainSearches)
        assertEquals("pharmacy", f.lastCategoryQuery)
    }

    @Test fun `blank category never reaches the engine`() {
        val f = FakeBridge()
        assertTrue(core(f).searchEngine().searchCategory(" ").isEmpty())
        assertEquals(0, f.categorySearches)
    }

    @Test fun `blank query never reaches the engine`() {
        assertTrue(core().searchEngine().search("  ").isEmpty())
    }

    @Test fun `route sends via points in order and maps profile and avoid flags`() {
        val f = FakeBridge()
        val via = LatLon(40.05, -3.05)
        val plan = core(f).routingEngine().route(
            RouteRequest(a, b, listOf(via), RoutingProfile.BIKE, RouteOptions(avoidMotorways = true, avoidUnpaved = true)),
        )
        assertEquals(Triple(2, listOf(40.0, -3.0, 40.05, -3.05, 40.1, -3.1), 1 or 8), f.lastRoute)
        assertEquals(1500.0, plan!!.distanceMeters)
        assertEquals(2, plan.geometry.size)
    }

    @Test fun `all four avoid options map to distinct bits`() {
        assertEquals(15, RouteOptions(true, true, true, true).toFlags())
        assertEquals(0, RouteOptions().toFlags())
    }

    @Test fun `route not found returns null plan with code`() {
        val f = FakeBridge().apply { routeReply = doubleArrayOf(8.0, 0.0, 0.0) }
        val c = core(f)
        assertNull(c.routingEngine().route(RouteRequest(a, b)))
        assertEquals(RouteCode.ROUTE_NOT_FOUND, c.routingEngine().routeDetailed(RouteRequest(a, b)).code)
    }

    @Test fun `malformed replies are rejected`() {
        assertFailsWith<IllegalArgumentException> { decodeSearch(arrayOf("x")) }
        assertFailsWith<IllegalArgumentException> { decodeRoute(doubleArrayOf(0.0, 1.0)) }
    }

    @Test fun `the altitude trailer is read, unknown heights become NaN and a plain route has none`() {
        val m = RouteWire.ALTITUDE_MARKER
        val plain = decodeRoute(doubleArrayOf(0.0, 1000.0, 60.0, 40.0, -3.0, 40.001, -3.0))
        assertTrue(plain.plan!!.altitudes.isEmpty())
        assertEquals(2, plain.plan!!.geometry.size)

        val withAlt = decodeRoute(doubleArrayOf(0.0, 1000.0, 60.0, 40.0, -3.0, 40.001, -3.0, 650.0, -32768.0, 2.0, m)).plan!!
        assertEquals(2, withAlt.geometry.size)
        assertEquals(650.0, withAlt.altitudes[0])
        assertTrue(withAlt.altitudes[1].isNaN())
    }

    @Test fun `the time trailer is read with and without heights`() {
        val a = RouteWire.ALTITUDE_MARKER
        val t = RouteWire.TIME_MARKER
        val both = decodeRoute(doubleArrayOf(0.0, 1000.0, 60.0, 40.0, -3.0, 40.001, -3.0, 650.0, 651.0, 2.0, a, 0.0, 60.0, 2.0, t)).plan!!
        assertEquals(listOf(650.0, 651.0), both.altitudes)
        assertEquals(listOf(0.0, 60.0), both.pointSeconds)
        assertEquals(2, both.geometry.size)
        val only = decodeRoute(doubleArrayOf(0.0, 1000.0, 60.0, 40.0, -3.0, 40.001, -3.0, 0.0, 60.0, 2.0, t)).plan!!
        assertTrue(only.altitudes.isEmpty())
        assertEquals(listOf(0.0, 60.0), only.pointSeconds)
        // One time for two points: none rather than misplaced ones.
        assertTrue(decodeRoute(doubleArrayOf(0.0, 1.0, 1.0, 40.0, -3.0, 40.001, -3.0, 5.0, 1.0, t)).plan!!.pointSeconds.isEmpty())
    }

    @Test fun `a trailer that does not match the geometry drops the heights and a lying one is rejected`() {
        val m = RouteWire.ALTITUDE_MARKER
        // One height for two points: no profile rather than a misaligned one.
        val short = decodeRoute(doubleArrayOf(0.0, 1.0, 1.0, 40.0, -3.0, 40.001, -3.0, 650.0, 1.0, m)).plan!!
        assertTrue(short.altitudes.isEmpty())
        assertEquals(2, short.geometry.size)
        assertFailsWith<IllegalArgumentException> { decodeRoute(doubleArrayOf(0.0, 1.0, 1.0, 40.0, -3.0, 99.0, 650.0, 9.0, m)) }
    }

    @Test fun `the cycle level lives in bits 4 and 5 and round trips`() {
        val expected = mapOf(BikeCycleways.OFF to 0, BikeCycleways.PREFER to 16, BikeCycleways.STRONGLY_PREFER to 32, BikeCycleways.ONLY to 48)
        for ((level, bits) in expected) {
            assertEquals(bits, RouteOptions(bikeCycleways = level).toFlags(), level.name)
            assertEquals(bits or 15, RouteOptions(true, true, true, true, level).toFlags(), level.name)
            assertEquals(RouteOptions(avoidFerries = true, bikeCycleways = level), RouteOptions.fromFlags(bits or 4), level.name)
        }
        assertEquals(RouteOptions(), RouteOptions.fromFlags(0))
    }

    @Test fun `the cycle level reaches the native bridge for a bike route`() {
        val f = FakeBridge()
        core(f).routingEngine().route(RouteRequest(a, b, profile = RoutingProfile.BIKE, options = RouteOptions(bikeCycleways = BikeCycleways.ONLY)))
        assertEquals(2, f.lastRoute!!.first)
        assertEquals(48, f.lastRoute!!.third)
    }

    @Test fun `the no cycle route code is a failure with its own code, distinct from route not found`() {
        val f = FakeBridge().apply { routeReply = doubleArrayOf(RouteCode.NO_CYCLE_ROUTE.toDouble(), 0.0, 0.0) }
        val outcome = core(f).routingEngine().routeDetailed(RouteRequest(a, b, profile = RoutingProfile.BIKE))
        assertNull(outcome.plan)
        assertEquals(RouteCode.NO_CYCLE_ROUTE, outcome.code)
        assertTrue(outcome.code != RouteCode.ROUTE_NOT_FOUND)
    }
}
