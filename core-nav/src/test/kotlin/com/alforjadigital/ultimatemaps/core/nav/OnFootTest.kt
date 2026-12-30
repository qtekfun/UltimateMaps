package com.alforjadigital.ultimatemaps.core.nav

import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Walking between buildings: the GPS keeps an error of tens of metres to the same side for a while, and says it is more exact
 * than it is. [walk] adds such an error (it wanders with a memory of [TAU] seconds) to a walk at 1.2 m/s.
 */
class OnFootTest {
    private val street = RouteBuilder().lineTo(0.0, 600.0).let { b ->
        val corner = b.lastIndex
        b.lineTo(300.0, 600.0)
        b.plan(listOf(maneuver(0, TurnType.DEPART), maneuver(corner, TurnType.RIGHT), maneuver(b.lastIndex, TurnType.ARRIVE)))
    }

    private fun walk(seed: Long, sigma: Double, reported: Float, seconds: Int, path: (Double) -> Pair<Double, Double>): Sequence<LocationFix> {
        val random = Random(seed)
        val keep = exp(-1.0 / TAU)
        val step = sigma * sqrt(1 - keep * keep)
        var e = random.nextGaussian() * sigma / 2
        var n = random.nextGaussian() * sigma / 2
        return (0 until seconds).asSequence().map { s ->
            e = e * keep + random.nextGaussian() * step
            n = n * keep + random.nextGaussian() * step
            val (x, y) = path(s * SPEED)
            LocationFix(pt(x + e, y + n), reported, null, SPEED.toFloat(), 1_000_000L + s * 1000L)
        }
    }

    /** Blocks of 100 m, with the streets of the route among them. */
    private val town = StreetGraph((-6..9).flatMap { k -> listOf((-6..9).map { pt(k * 100.0, it * 100.0) }, (-6..9).map { pt(it * 100.0, k * 100.0) }) })

    private fun leaves(config: NavConfig, fixes: Sequence<LocationFix>, streets: Boolean = true): Int? {
        val tracker = RouteTracker(street, config)
        if (streets) tracker.walker?.setStreets(town)
        fixes.forEachIndexed { i, f ->
            tracker.onFix(f)
            if (tracker.status == NavStatus.OFF_ROUTE) return i
        }
        return null
    }

    private val foot = NavConfig().forProfile(RoutingProfile.FOOT)
    private val along = { d: Double -> if (d < 600) 0.0 to d else (d - 600) to 600.0 }

    /** Turns left where the route goes straight on, 200 m from the start. */
    private val wrong = { d: Double -> if (d < 200) 0.0 to d else -(d - 200) to 200.0 }

    private fun falseLeaves(config: NavConfig, sigma: Double, reported: Float, streets: Boolean = true) =
        SEEDS.count { leaves(config, walk(it, sigma, reported, 700, along), streets) != null }

    @Test fun `walking on the route between buildings is not leaving it`() {
        assertTrue(falseLeaves(foot, 15.0, 12f).also { println("TUNE 15 streets $it") } <= 1)
        assertTrue(falseLeaves(foot, 22.0, 15f).also { println("TUNE 22 streets $it") } <= SEEDS.count() / 10)
        // A map without streets to compare with: it knows less, and is still no worse than a few in a hundred.
        assertTrue(falseLeaves(foot, 15.0, 12f, streets = false).also { println("TUNE 15 none $it") } <= SEEDS.count() / 20)
        // What it was: the rules of the car said that nearly every walk had left the route.
        assertTrue(falseLeaves(NavConfig(), 15.0, 12f) > SEEDS.count() / 2)
    }

    @Test fun `a real wrong turn is still seen`() {
        val turnAt = (200 / SPEED).toInt()
        val seen = SEEDS.map { (leaves(foot, walk(it, 8.0, 8f, 700, wrong)) ?: fail("never seen, seed $it")) - turnAt }.sorted()
        assertTrue(seen.first() > 0)
        println("TUNE wrong turn median ${seen[seen.size / 2]} worst ${seen.last()}")
        assertTrue(seen[seen.size / 2] <= 30, "median ${seen[seen.size / 2]} s")
        assertTrue(seen.last() <= 60, "worst ${seen.last()} s")
    }

    @Test fun `the car and the bike keep their rules`() {
        assertEquals(NavConfig(), NavConfig().forProfile(RoutingProfile.CAR))
        assertEquals(NavConfig(), NavConfig().forProfile(RoutingProfile.BIKE))
    }

    private companion object {
        const val SPEED = 1.2
        const val TAU = 25.0
        val SEEDS = 1L..100L
    }
}
