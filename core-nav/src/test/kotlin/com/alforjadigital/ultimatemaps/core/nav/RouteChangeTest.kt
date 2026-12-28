package com.alforjadigital.ultimatemaps.core.nav

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.map.SimulatedLocationSource
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** After a reroute whoever draws must find the new route as soon as the state speaks of it, never the old one. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteChangeTest {
    private object Env : NavEnvironment {
        override fun hasLocationPermission() = true
        override fun isLocationEnabled() = true
        override fun isPowerSaveMode() = false
    }

    /** Runs the reader in the very moment the state is published: the worst case of a screen on another thread. */
    private object AtOnce : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    private fun planFrom(from: LatLon): RoutePlan {
        val points = listOf(from, pt(300.0, 1000.0), pt(0.0, 2000.0))
        return RoutePlan(points, RouteGeometry(points).totalMeters, 600.0, com.alforjadigital.ultimatemaps.core.routing.RouteGuidance(listOf(maneuver(2, TurnType.ARRIVE))))
    }

    @Test fun `the route is already the new one when the state announces it`() = runTest {
        val source = SimulatedLocationSource()
        val file = File.createTempFile("navr", ".bin").also { it.delete(); it.deleteOnExit() }
        val c = NavigationController(
            backgroundScope, source, NavStateStore(file), Env, { from, _, _, _, _ -> planFrom(from) }, NavConfig(),
            { testScheduler.currentTime + 1_000L }, UnconfinedTestDispatcher(testScheduler),
        )
        c.start(straightPlan())
        val misplaced = ArrayList<Double>()
        var revisions = 0
        backgroundScope.launch(AtOnce) {
            c.state.collect { st ->
                val line = c.route.value ?: return@collect
                if (st == null) return@collect
                revisions = maxOf(revisions, st.routeRevision)
                // Where a screen puts the arrow: the metres of the state on the route it can read.
                misplaced += planar(RouteGeometry(line.geometry).pointAt(st.traveledMeters), st.position)
            }
        }
        // 500 m along the route, then away from it to the east.
        for (s in 1..70) {
            delay(1_000)
            val at = if (s <= 50) pt(0.0, s * 10.0) else pt((s - 50) * 10.0, 500.0)
            source.emit(LocationFix(at, 5f, if (s <= 50) 0f else 90f, 10f, testScheduler.currentTime + 1_000L))
            testScheduler.runCurrent()
        }
        assertTrue(revisions >= 1, "no reroute happened")
        assertEquals(0.0, misplaced.max(), 1.0, "the arrow was drawn away from the position")
        c.stop()
    }
}
