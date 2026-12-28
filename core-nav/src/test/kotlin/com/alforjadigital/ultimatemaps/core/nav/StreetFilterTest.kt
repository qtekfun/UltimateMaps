package com.alforjadigital.ultimatemaps.core.nav

import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Walks through a town of square blocks with a GPS that is off to the same side for half a minute. */
class StreetFilterTest {
    private val B = 80.0
    private val grid = StreetGraph((-6..10).flatMap { k -> listOf((-6..10).map { pt(k * B, it * B) }, (-6..10).map { pt(it * B, k * B) }) })
    private val corners = listOf(0 to 0, 0 to 3, 2 to 3, 2 to 6, 5 to 6, 5 to 9)
    private val line: List<com.alforjadigital.ultimatemaps.core.geo.LatLon> = corners.zipWithNext().flatMap { (a, b) ->
        val n = maxOf(kotlin.math.abs(b.first - a.first), kotlin.math.abs(b.second - a.second))
        (0 until n).map { pt((a.first + (b.first - a.first) * it / n) * B, (a.second + (b.second - a.second) * it / n) * B) }
    } + pt(5 * B, 9 * B)
    private val route = RouteGeometry(line)

    private class R(val errors: List<Double>, val leftAt: Int?, val raw: List<Double>)

    /** Follows the route, or from the corner at 160 m turns right for good. */
    private fun run(seed: Long, sigma: Double, claimed: Double, obeys: Boolean, streets: Boolean): R {
        val rnd = Random(seed + 1000)
        val f = StreetFilter(route, grid.takeIf { streets }, 0.0, seed)
        val keep = exp(-1.0 / 25)
        var e = rnd.nextGaussian() * sigma
        var n = rnd.nextGaussian() * sigma
        val errors = ArrayList<Double>()
        val raw = ArrayList<Double>()
        var left: Int? = null
        val m = RouteMatch()
        for (s in 0 until if (obeys) 850 else 260) {
            val d = s * 1.25
            val truth = if (obeys || d < 160) route.pointAt(d) else pt(d - 160, 160.0)
            e = e * keep + rnd.nextGaussian() * sigma * sqrt(1 - keep * keep)
            n = n * keep + rnd.nextGaussian() * sigma * sqrt(1 - keep * keep)
            val fix = com.alforjadigital.ultimatemaps.core.geo.LatLon(truth.lat + n / 111194.9, truth.lon + e / 111194.9 / kotlin.math.cos(Math.toRadians(truth.lat)))
            route.search(fix.lat, fix.lon, 0.0, route.totalMeters, Double.NaN, 0.0, m)
            val w = f.onFix(1000L * s, fix, 1.25 + 0.15 * rnd.nextGaussian(), claimed, m.along)
            errors += planar(w.position, truth)
            raw += planar(fix, truth)
            if (left == null && w.onRoute < NavConfig().leftBelow) left = s
        }
        return R(errors, left, raw)
    }

    private fun q(l: List<Double>, p: Double) = l.sorted()[((l.size - 1) * p).toInt()]
    private val walks = 1L..12L

    @Test fun `on the route the arrow is closer than the GPS and nobody is told they left it`() {
        for ((sigma, claimed) in listOf(4.0 to 5.0, 8.0 to 8.0, 12.0 to 10.0)) {
            val runs = walks.map { run(it, sigma, claimed, obeys = true, streets = true) }
            assertEquals(0, runs.count { it.leftAt != null }, "left the route with an error of $sigma m")
            assertTrue(q(runs.flatMap { it.errors }, 0.95) < q(runs.flatMap { it.raw }, 0.95) / 2)
        }
    }

    @Test fun `another street is noticed within seconds and the arrow goes with the walker`() {
        for ((sigma, claimed) in listOf(4.0 to 5.0, 8.0 to 8.0, 12.0 to 10.0)) {
            val runs = walks.map { run(it, sigma, claimed, obeys = false, streets = true) }
            val seen = runs.map { (it.leftAt ?: fail("never noticed")) - 128 }.sorted()
            assertTrue(seen.first() >= 0, "noticed before it happened")
            assertTrue(seen[6] <= 35 && seen.last() <= 50, "after $seen s")
            assertTrue(q(runs.flatMap { it.errors.drop(128) }, 0.5) < 6.0)
        }
    }

    @Test fun `without streets it still tells the two cases apart`() {
        assertEquals(0, walks.count { run(it, 8.0, 8.0, obeys = true, streets = false).leftAt != null })
        assertTrue(walks.all { run(it, 8.0, 8.0, obeys = false, streets = false).leftAt != null })
    }

    @Test fun `streets that arrive in the middle of the walk, broken ones and a stop do no harm`() {
        val f = StreetFilter(route, null, 0.0)
        for (s in 0 until 300) {
            if (s == 60) f.setStreets(StreetGraph(listOf(listOf(pt(0.0, 0.0)), emptyList(), listOf(pt(5.0, 5.0), pt(5.0, 5.0)))))
            if (s == 100) f.setStreets(grid)
            val w = f.onFix(if (s < 200) 1000L * s else 1000L * s + 120_000, route.pointAt(minOf(s, 150) * 1.2), if (s < 150) 1.2 else 0.0, 5.0, minOf(s, 150) * 1.2)
            assertTrue(w.position.lat.isFinite() && w.position.lon.isFinite() && w.onRoute in 0.0..1.0001)
            if (s > 20) assertTrue(planar(w.position, route.pointAt(minOf(s, 150) * 1.2)) < 15.0, "second $s")
        }
    }
}
