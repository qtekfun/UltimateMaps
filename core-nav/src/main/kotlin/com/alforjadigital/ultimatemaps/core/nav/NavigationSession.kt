package com.alforjadigital.ultimatemaps.core.nav

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.geo.distanceTo
import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.map.LocationSource
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Computes a new route from the user's position; null means no route was found. */
typealias Rerouter = suspend (from: LatLon, bearingDegrees: Float?) -> RoutePlan?

/** The ways a walker can take within a radius of a point, as lines that share a point where they meet; null or empty: unknown. */
fun interface StreetSource {
    suspend fun around(at: LatLon, radiusMeters: Double): List<List<LatLon>>?
}

/**
 * Turn-by-turn following of [plan], decoupled from the UI: it reads fixes from [location] and publishes [state]
 * and [announcements]. All tracking runs in one coroutine launched in [scope] (a single consumer, so no locks);
 * fixes arriving on any thread are queued, dropping the oldest if the consumer stalls.
 *
 * [clock] must share the time base of the fixes (`LocationFix.timeMillis`, epoch millis on a device); fixes
 * without a timestamp are stamped with it. [reroute] may be null to disable rerouting.
 */
class NavigationSession(
    plan: RoutePlan,
    private val location: LocationSource,
    private val scope: CoroutineScope,
    private val config: NavConfig = NavConfig(),
    private val reroute: Rerouter? = null,
    /** Where along [plan] to start (resuming after the process was killed). */
    startAlongMeters: Double = 0.0,
    /** Where the tunnels are (and, if it is also a [TunnelObserver], where to remember new ones); null = unknown. */
    private val tunnelSpans: TunnelSpanSource? = null,
    private val stopGo: StopGoSignal = StopGoSignal.NONE,
    /** On foot, to know which street the user is on; null: only the route is known. */
    private val streets: StreetSource? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val _announcements = MutableSharedFlow<Announcement>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _events = MutableSharedFlow<NavEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var tracker = RouteTracker(plan, config, 0, startAlongMeters, ::emitEvent, tunnelSpans, stopGo, null, ::emitAnnouncement)
    private val _state = MutableStateFlow(tracker.snapshot())
    private val _route = MutableStateFlow(tracker.plan)

    val state: StateFlow<NavState> = _state.asStateFlow()

    /** Spoken prompts, each emitted once. Collect before [start] to avoid missing the first ones. */
    val announcements: SharedFlow<Announcement> = _announcements.asSharedFlow()

    /** Intermediate stops reached or skipped, each emitted once. */
    val events: SharedFlow<NavEvent> = _events.asSharedFlow()

    /** Number of unexpected exceptions swallowed by the loop (a bug indicator; navigation goes on). */
    @Volatile
    var internalErrors: Int = 0
        private set

    /** The route being followed; replaced after a successful reroute (see [NavState.routeRevision]). */
    val route: StateFlow<RoutePlan> = _route.asStateFlow()

    private val inbox = Channel<Any>(64, BufferOverflow.DROP_OLDEST)
    private val rerouteResult = Channel<RerouteDone>(Channel.CONFLATED)
    private val replacement = Channel<RoutePlan>(Channel.CONFLATED)
    private var loop: Job? = null
    private var rerouteJob: Job? = null
    private var rerouteGeneration = 0
    private var nextRerouteAt = Long.MIN_VALUE
    private var lastFix: LocationFix? = null
    private val streetsRead = Channel<StreetGraph>(Channel.CONFLATED)
    private var streetsJob: Job? = null
    private var streetsAt: LatLon? = null
    private var streetsAskedAt = 0L
    private var revision = 0

    private var stillAt: LatLon? = null
    private var stillFrom = 0L
    private var lastFixAt = 0L
    private var slow = false

    private class RerouteDone(val generation: Int, val plan: RoutePlan?)
    private object Wake

    /** Starts listening to [location]. Idempotent. */
    fun start() {
        if (loop != null) return
        location.setPace(config.movingPaceMillis)
        location.start { fix -> inbox.trySend(fix) }
        location.lastKnown()?.let { inbox.trySend(it) }
        loop = scope.launch { run() }
    }

    /**
     * Switches to another route in the middle of the trip (the user picked an alternative, added a stop). The
     * follower restarts on it with the last fix; announcements of the old route are not repeated on the new one
     * because the new tracker has its own, and [NavState.routeRevision] increases. Unusable plans are ignored.
     */
    fun replaceRoute(plan: RoutePlan) {
        if (!plan.isFollowable()) return
        replacement.trySend(plan)
        inbox.trySend(Wake)
    }

    /**
     * Asks the location source to start again (the permission came back, the GPS was switched on). Safe to call at
     * any time; does nothing when the session is not started.
     */
    fun restartLocation() {
        if (loop == null) return
        location.start { fix -> inbox.trySend(fix) }
    }

    /** Stops following: no more fixes, and any running reroute is cancelled. The last [state] stays. */
    fun stop() {
        location.stop()
        rerouteJob?.cancel()
        rerouteJob = null
        streetsJob?.cancel()
        loop?.cancel()
        loop = null
        stopGo.release()
    }

    override fun close() = stop()

    private suspend fun run() {
        while (true) {
            val message = inbox.tryReceive().getOrNull() ?: withTimeoutOrNull(config.tickMillis) { inbox.receive() }
            // Nothing a single message does may end the loop: losing guidance on the road is the worst outcome.
            try {
                when (message) {
                    is LocationFix -> handleFix(message)
                    null -> if (!expectsSilence() && tracker.onTick(clock())) publish()
                    else -> Unit // Wake
                }
                streetsRead.tryReceive().getOrNull()?.let { tracker.walker?.setStreets(it) }
                replacement.tryReceive().getOrNull()?.let(::handleReplacement)
                rerouteResult.tryReceive().getOrNull()?.let(::handleRerouteDone)
                manageReroute()
                arriveIfParked()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                internalErrors++
            }
        }
    }

    private fun handleFix(raw: LocationFix) {
        val fix = if (raw.timeMillis == 0L) raw.copy(timeMillis = clock()) else raw
        lastFix = fix
        tracker.onFix(fix)
        watchStillness(fix)
        publish()
        readStreets(fix.point)
    }

    /** Reads the streets around the walker, and again before they walk out of what is known. */
    private fun readStreets(at: LatLon) {
        val source = streets ?: return
        if (tracker.walker == null) return
        if (streetsJob?.isActive == true || streetsAt?.let { it.distanceTo(at) < STREETS_RADIUS / 2 } == true) return
        val now = clock()
        if (streetsAskedAt != 0L && now - streetsAskedAt < STREETS_RETRY_MILLIS) return
        streetsAskedAt = now
        streetsJob = scope.launch {
            val lines = try {
                source.around(at, STREETS_RADIUS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (lines.isNullOrEmpty()) return@launch // without streets the walker is followed with the route alone
            streetsAt = at
            streetsRead.send(StreetGraph(lines))
            inbox.trySend(Wake)
        }
    }

    /** Fixes are asked for less often while standing still, and at once every second when moving again. */
    private fun watchStillness(fix: LocationFix) {
        val now = clock()
        lastFixAt = now
        val accuracy = fix.accuracyMeters ?: config.defaultAccuracyMeters
        if (accuracy > config.maxUsableAccuracyMeters) return
        val at = stillAt
        if (at == null || at.distanceTo(fix.point) > config.stillRadiusMeters || (fix.speedMps ?: 0f) > config.stillMaxSpeedMps) {
            stillAt = fix.point
            stillFrom = now
            setSlow(false)
        } else if (now - stillFrom >= config.stillSlowAfterMillis) {
            setSlow(true)
        }
    }

    private fun setSlow(value: Boolean) {
        if (slow == value) return
        slow = value
        location.setPace(if (value) config.stillPaceMillis else config.movingPaceMillis)
    }

    /** With the slow pace a few seconds without a fix are normal, not a lost signal. */
    private fun expectsSilence() = slow && clock() - lastFixAt < 3 * config.stillPaceMillis

    /** Parked near the destination and never quite "there": without this the GPS would stay on until the user remembers the trip. */
    private fun arriveIfParked() {
        val at = stillAt ?: return
        if (tracker.status == NavStatus.ARRIVED || clock() - stillFrom < config.stillArrivalMillis) return
        if (at.distanceTo(_route.value.geometry.last()) > config.stillArrivalMeters) return
        tracker.arrive()
        publish()
    }

    private fun publish() {
        _state.value = tracker.snapshot()
    }

    private fun emitAnnouncement(a: Announcement) {
        _announcements.tryEmit(a)
    }

    private fun emitEvent(e: NavEvent) {
        _events.tryEmit(e)
    }

    private fun adoptRoute(plan: RoutePlan) {
        rerouteJob?.cancel()
        rerouteJob = null
        rerouteGeneration++
        revision++
        tracker = RouteTracker(plan, config, revision, 0.0, ::emitEvent, tunnelSpans, stopGo, tracker.walker, ::emitAnnouncement)
        _route.value = tracker.plan
        NavDiagnostics.routeAdopted(revision, clock())
        lastFix?.let(tracker::onFix)
        publish()
    }

    private fun handleReplacement(plan: RoutePlan) = adoptRoute(plan)

    private fun manageReroute() {
        val job = rerouteJob
        when (tracker.status) {
            NavStatus.OFF_ROUTE -> {
                if (reroute == null || job?.isActive == true || clock() < nextRerouteAt) return
                val from = tracker.lastFixPoint() ?: return
                tracker.setRerouting(true)
                publish()
                startReroute(reroute, from, tracker.lastFixBearing)
            }
            NavStatus.REROUTING -> Unit
            else -> if (job?.isActive == true) {
                // The user rejoined the route (or arrived) while a reroute was running: it is no longer needed.
                job.cancel()
                rerouteJob = null
                rerouteGeneration++
            }
        }
    }

    private fun startReroute(reroute: Rerouter, from: LatLon, bearing: Float?) {
        val generation = ++rerouteGeneration
        NavDiagnostics.rerouteStarted(clock())
        rerouteJob = scope.launch {
            var found: RoutePlan? = null
            for (attempt in 0 until config.reroute.maxAttempts) {
                if (attempt > 0) delay(config.reroute.retryDelayMillis)
                found = try {
                    reroute(from, bearing)?.takeIf { isSane(it, from) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (found != null) break
            }
            NavDiagnostics.rerouteFinished(clock(), found != null)
            rerouteResult.send(RerouteDone(generation, found))
            inbox.trySend(Wake)
        }
    }

    private fun handleRerouteDone(done: RerouteDone) {
        if (done.generation != rerouteGeneration || tracker.status != NavStatus.REROUTING) return
        rerouteJob = null
        val plan = done.plan
        if (plan == null) {
            tracker.setRerouting(false)
            nextRerouteAt = clock() + config.reroute.cooldownMillis
            publish()
            return
        }
        adoptRoute(plan)
    }

    /**
     * A reroute that does not start where the user is, or does not end at the same destination, is an engine
     * glitch: following it would make the tracker declare "off route" again at once and loop.
     */
    private fun isSane(candidate: RoutePlan, from: LatLon): Boolean {
        if (candidate.geometry.size < 2 || !candidate.isFollowable()) return false
        val first = candidate.geometry.firstOrNull { it.lat.isFinite() && it.lon.isFinite() } ?: return false
        val last = candidate.geometry.lastOrNull { it.lat.isFinite() && it.lon.isFinite() } ?: return false
        val destination = _route.value.geometry.last()
        return first.distanceTo(from) <= config.reroute.maxStartDistanceMeters &&
            last.distanceTo(destination) <= config.reroute.maxEndDistanceMeters
    }

    private companion object {
        const val STREETS_RADIUS = 300.0
        const val STREETS_RETRY_MILLIS = 15_000L
    }
}
