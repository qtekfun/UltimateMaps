package com.alforjadigital.ultimatemaps.nav

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.alforjadigital.ultimatemaps.core.nav.NavTrip
import com.alforjadigital.ultimatemaps.core.routing.RouteRequest
import com.alforjadigital.ultimatemaps.nativecomaps.DetailedRoutingEngine
import com.alforjadigital.ultimatemaps.route.RouteBackend
import com.alforjadigital.ultimatemaps.search.CoMapsSearchBackend
import com.alforjadigital.ultimatemaps.search.CoreMaps
import com.alforjadigital.ultimatemaps.search.InstalledRegions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class LaunchStatus { IDLE, COMPUTING, FAILED }

/** Observable state of "Start" / "Simulate": written from the main thread only. */
class NavLaunchState {
    var status by mutableStateOf(LaunchStatus.IDLE)
    var failure by mutableStateOf<RouteFailure?>(null)
    var simulate by mutableStateOf(false)
}

/**
 * Production [RouteBackend] for navigation: the same shared core as the search and the preview, but asking for
 * GUIDANCE (maneuvers, lanes, speed limits). With the isolated core (the default) the request and the guided
 * route cross the `:core` process boundary through [com.alforjadigital.ultimatemaps.nativecomaps.isolation.IsolatedCore]:
 * the plan, guidance and stops are carried by `RoutePlanCodec` and big answers are chunked under the Binder
 * limit (both covered by `IsolatedCoreTest`).
 */
class CoMapsGuidedRouteBackend(private val context: Context) : RouteBackend {
    @Synchronized
    override fun open(maps: CoreMaps, timeoutSec: Int): DetailedRoutingEngine =
        CoMapsSearchBackend.prepareCore(context, maps).routingEngine(timeoutSec, withGuidance = true)
}

/**
 * One guided route for [req], under the retry and deadline policy of [runner] and the app's one native lock [mutex]. No UI and no
 * activity: the phone's "Start" button and the car screens share it.
 */
suspend fun planGuidedRoute(
    req: RouteRequest,
    io: CoroutineDispatcher,
    regions: InstalledRegions,
    backend: RouteBackend,
    runner: RouteRunner,
    mutex: Mutex,
): RouteRun {
    val timeoutSec = ((runner.timeoutMillis + 999) / 1000).toInt()
    val engine: DetailedRoutingEngine? = try {
        withContext(io) { regions.coreMaps()?.let { backend.open(it, timeoutSec) } }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
    return mutex.withLock { runner.run(req) { engine } }
}

/**
 * The "Start" and "Simulate" buttons of the route card: asks the engine for the same route WITH guidance (the
 * preview has none), under the retry and deadline policy of [RouteRunner], and hands the result to
 * [NavScreenController.begin] together with the intermediate stops (so they become `RoutePlan.withStops`). On
 * failure the reason stays in [state] for the card to show; the preview is left as it was.
 *
 * [mutex] is the app's one native lock, shared with search and preview.
 */
class NavLauncher(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val regions: InstalledRegions,
    private val backend: RouteBackend,
    private val runner: RouteRunner,
    private val screen: NavScreenController,
    private val mutex: Mutex,
    private val request: () -> RouteRequest?,
    private val onStarted: () -> Unit = {},
    /** Where an unexpected failure is noted (class and stack only; see `CrashNotes`). */
    private val onFailure: (Throwable) -> Unit = {},
) {
    val state = NavLaunchState()

    private var job: Job? = null

    /** Calculates the guided route and starts navigating it, for real or [simulate]d. Ignored while one is being calculated. */
    fun start(simulate: Boolean) {
        if (state.status == LaunchStatus.COMPUTING) return
        val req = request() ?: return
        state.status = LaunchStatus.COMPUTING
        state.failure = null
        state.simulate = simulate
        job = scope.launch {
            try {
                launchGuided(req, simulate)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Last resort: whatever threw while the guided route was calculated or opened, the card shows a failure.
                onFailure(e)
                state.failure = RouteFailure(RouteFailureKind.INTERNAL, RouteAdvice.RETRY)
                state.status = LaunchStatus.FAILED
            }
        }
    }

    private suspend fun launchGuided(req: RouteRequest, simulate: Boolean) {
        val run = planGuidedRoute(req, io, regions, backend, runner, mutex)
        val plan = run.plan
        if (plan == null) {
            state.failure = run.failure ?: RouteFailure(RouteFailureKind.INTERNAL, RouteAdvice.RETRY)
            state.status = LaunchStatus.FAILED
            return
        }
        // Only the real stops: a point that shaped an alternative would drag every later reroute back to it.
        if (screen.begin(plan, req.stops, NavTrip(req.profile, req.options, req.slowRoads), simulate)) {
            state.status = LaunchStatus.IDLE
            onStarted()
        } else {
            state.failure = RouteFailure(RouteFailureKind.INTERNAL, RouteAdvice.RETRY)
            state.status = LaunchStatus.FAILED
        }
    }

    /** Forgets a previous failure (the card changed) and abandons a calculation in progress. */
    fun reset() {
        job?.cancel()
        state.status = LaunchStatus.IDLE
        state.failure = null
    }
}

/** What the route card needs to show "Start" and "Simulate": the state of the launch and the two actions. */
class NavStartHost(val state: NavLaunchState, val onStart: () -> Unit, val onSimulate: () -> Unit)
