package com.alforjadigital.ultimatemaps.nav

import android.content.Context
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.nav.NavTrip
import com.alforjadigital.ultimatemaps.core.nav.RouteProvider
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.routing.RouteRequest
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import com.alforjadigital.ultimatemaps.search.CoMapsSearchBackend
import com.alforjadigital.ultimatemaps.search.DirectoryInstalledRegions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File

/**
 * Reroutes of a navigation, computed by the native core (in its own process, see `:native-comaps`) with guidance.
 * [runInterruptible] turns the cancellation of the coroutine (the follower rejoined the route, the navigation
 * ended) into a thread interrupt, which the isolated-core client answers by killing the stuck calculation, so
 * abandoned reroutes never pile up. Any failure is "no route": the follower keeps the old one and retries.
 */
class CoreRouteProvider(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutSec: Int = ROUTE_TIMEOUT_SEC,
) : RouteProvider {
    private val app = context.applicationContext
    private val regions = DirectoryInstalledRegions(File(app.filesDir, "maps-core"))

    override suspend fun route(from: LatLon, bearingDegrees: Float?, via: List<LatLon>, destination: LatLon, trip: NavTrip): RoutePlan? =
        try {
            runInterruptible(io) {
                val maps = regions.coreMaps() ?: return@runInterruptible null
                val engine = CoMapsSearchBackend.prepareCore(app, maps).routingEngine(timeoutSec, withGuidance = true)
                fun plan(heading: Float?) = engine.routeDetailed(RouteRequest(from, destination, via, trip.profile, trip.options, trip.slowRoads, heading)).plan
                if (trip.profile != RoutingProfile.FOOT) return@runInterruptible plan(bearingDegrees)
                // A walker turns round at little cost, but someone who left the route meant to: going on is worth a small detour.
                val shortest = plan(null)
                val onwards = bearingDegrees?.let(::plan)
                if (onwards != null && (shortest == null || onwards.distanceMeters <= shortest.distanceMeters + ONWARDS_METERS)) onwards else shortest
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    override suspend fun streets(at: LatLon, radiusMeters: Double): List<List<LatLon>>? =
        try {
            runInterruptible(io) { regions.coreMaps()?.let { CoMapsSearchBackend.prepareCore(app, it).streets(at, radiusMeters) } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    companion object {
        /** How much longer than the shortest a walker's new route may be to go on in the same direction. */
        const val ONWARDS_METERS = 80.0

        /** A reroute that takes longer than this is useless to a moving car; the follower will try again. */
        const val ROUTE_TIMEOUT_SEC = 25
    }
}
