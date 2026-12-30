package com.alforjadigital.ultimatemaps.nav

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.nav.AddStopResult
import com.alforjadigital.ultimatemaps.core.nav.NavEvent
import com.alforjadigital.ultimatemaps.core.nav.NavProblem
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.nav.NavStatus
import com.alforjadigital.ultimatemaps.core.nav.NavTrip
import com.alforjadigital.ultimatemaps.core.nav.NavigationController
import com.alforjadigital.ultimatemaps.core.nav.withStops
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import com.alforjadigital.ultimatemaps.core.voice.InMemoryNavSettingsStore
import com.alforjadigital.ultimatemaps.core.voice.NavSettingsStore
import com.alforjadigital.ultimatemaps.core.nav.RouteProvider
import com.alforjadigital.ultimatemaps.core.routing.Detours
import com.alforjadigital.ultimatemaps.core.routing.RouteSpeeds
import com.alforjadigital.ultimatemaps.core.routing.RoutingProfile
import com.alforjadigital.ultimatemaps.route.AroundTraffic
import com.alforjadigital.ultimatemaps.route.RoutePreviewController
import com.alforjadigital.ultimatemaps.core.traffic.NoTrafficProvider
import com.alforjadigital.ultimatemaps.core.traffic.RouteTraffic
import com.alforjadigital.ultimatemaps.core.traffic.TrafficOutcome
import com.alforjadigital.ultimatemaps.core.traffic.TrafficProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

/** What the navigation screen shows, in the six situations the driver can be in. */
enum class NavPhase { ON_ROUTE, OFF_ROUTE, REROUTING, NO_SIGNAL, STOP_REACHED, ARRIVED }

/** The trip in numbers, shown when the destination is reached. */
data class NavSummary(val distanceMeters: Double, val durationMillis: Long, val stopsReached: Int, val simulated: Boolean)

/**
 * Everything the navigation screen draws, as one immutable value. [phase] is null when there is no navigation to
 * show; [nav] is the last snapshot (kept after the arrival, when the controller has already been stopped).
 */
data class NavUi(
    val phase: NavPhase? = null,
    val nav: NavState? = null,
    val problem: NavProblem? = null,
    val simulated: Boolean = false,
    val simulationSpeedKmh: Int = NavSimulation.DEFAULT_SPEED_KMH,
    /** The camera follows the user; false after the user moved the map by hand (the screen offers "recenter"). */
    val following: Boolean = true,
    /** Estimated arrival, epoch millis; 0 when unknown. */
    val etaMillis: Long = 0L,
    val summary: NavSummary? = null,
    val stopsReached: Int = 0,
    /** A navigation saved before the process died is waiting to be resumed (shown only while [phase] is null). */
    val resumable: Boolean = false,
    /** Glove mode (RF-06): big targets, high contrast, no fine gestures. */
    val glove: Boolean = false,
    /** The camera is the tilted 3D follow camera (false: flat 2D). Persisted in the navigation settings. */
    val view3d: Boolean = true,
    /** Extruded 3D buildings are wanted while [view3d] (navigation setting). */
    val buildings3d: Boolean = true,
    /** Spoken guidance is on (false: muted). Persisted in the navigation settings, like [view3d]. */
    val voiceOn: Boolean = true,
    /** Some camera or incident category is on, so the alerts' own mute button is offered. */
    val cameraAlertsOn: Boolean = false,
    /** The camera/incident alerts are not quick-muted (false: their sound and voice are muted; the chip still shows). */
    val cameraVoiceOn: Boolean = true,
    /** The whole remaining route is framed for a moment ([NavScreenController.showOverview]); the camera does not follow meanwhile. */
    val overview: Boolean = false,
    /** What live traffic does to the time still to drive (>= 1; 1 = nothing known). Applied to [etaMillis]. */
    val trafficFactor: Double = 1.0,
    /** The delay live traffic adds to the rest of the route, seconds; 0 when unknown or none. */
    val trafficDelaySeconds: Double = 0.0,
    /** A faster route the driver can switch to; null when there is none (see [NavScreenController.acceptSuggestion]). */
    val suggestion: RouteSuggestion? = null,
) {
    val active: Boolean get() = phase != null
}

/** A route found while driving that the live traffic says is faster by [savedSeconds]; the driver decides. */
data class RouteSuggestion(val plan: RoutePlan, val savedSeconds: Double)

/** Starts and stops the foreground service that keeps the navigation alive; a fake in tests. */
interface NavServiceControl {
    fun start()
    fun resume()
    fun stop()
}

/** Where the glove-mode preference lives. Settings (someone else's screen) can bind to the same value later. */
interface NavUiPrefs {
    var glove: Boolean
}

class InMemoryNavUiPrefs(override var glove: Boolean = false) : NavUiPrefs

/**
 * The model behind the navigation screen. It lives as long as the application (like [NavigationController], which
 * keeps following while the activity is gone), so recreating or leaving the activity loses nothing: the new screen
 * just collects [ui] again. It
 *
 * - starts a trip from a route that already carries guidance ([begin]; the intermediate stops go into the plan
 *   with `withStops`), real or simulated, and stops it ([stop]);
 * - turns the follower's state, problems and stop events into [NavUi] (including the transient "stop reached"
 *   banner and the arrival summary, which must survive the service ending the controller);
 * - offers to resume a trip saved before the process died ([refreshResumable], [resume]);
 * - passes prompts and events to the registered [NavEventSink]s (the voice plugs in there).
 *
 * Plain Kotlin on coroutines, tested on the JVM.
 */
class NavScreenController(
    private val scope: CoroutineScope,
    private val controller: NavigationController,
    private val simulation: NavSimulation,
    private val location: SwitchableLocationSource,
    private val service: NavServiceControl,
    private val prefs: NavUiPrefs = InMemoryNavUiPrefs(),
    private val settings: NavSettingsStore = InMemoryNavSettingsStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val stopFlashMillis: Long = STOP_FLASH_MILLIS,
    private val overviewMillis: Long = OVERVIEW_MILLIS,
    /** The camera/incident alert settings, for the alerts' own mute button; null: no alerts in this build or test. */
    private val cameraSettings: com.alforjadigital.ultimatemaps.core.cameras.CameraSettingsStore? = null,
    /** Live traffic (optional, `play`): re-estimates the time still to drive every [trafficEveryMillis] on a real car trip. */
    private val traffic: TrafficProvider = NoTrafficProvider,
    private val trafficEveryMillis: Long = TRAFFIC_EVERY_MILLIS,
    private val trafficFirstMillis: Long = TRAFFIC_FIRST_MILLIS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Plans the faster-route suggestions (the same provider as the reroutes); null: no suggestions. */
    private val reroutes: RouteProvider? = null,
) {
    private fun cameraUi(ui: NavUi): NavUi {
        val cs = cameraSettings?.settings?.value ?: return ui
        return if (ui.cameraAlertsOn == cs.anything && ui.cameraVoiceOn == !cs.alertsMuted) ui else ui.copy(cameraAlertsOn = cs.anything, cameraVoiceOn = !cs.alertsMuted)
    }

    private fun idleUi() = cameraUi(NavUi(glove = prefs.glove, view3d = settings.settings.value.view3d, buildings3d = settings.settings.value.buildings3d, voiceOn = settings.settings.value.voiceEnabled))

    private val _ui = MutableStateFlow(idleUi())
    val ui: StateFlow<NavUi> = _ui.asStateFlow()

    private val sinks = CopyOnWriteArrayList<NavEventSink>()
    private val lock = Any()
    private var tripStartMillis = 0L
    private var flashJob: Job? = null
    private var flashUntil = 0L
    private var overviewJob: Job? = null
    private var trafficJob: Job? = null
    private var trafficRevision = 0
    private var currentTrip: NavTrip? = null
    private var suggestAfterMillis = 0L

    /** The native follower itself (for the service and the camera); the screen goes through [ui]. */
    val navigation: NavigationController get() = controller

    fun addSink(sink: NavEventSink) {
        sinks.addIfAbsent(sink)
    }

    fun removeSink(sink: NavEventSink) {
        sinks.remove(sink)
    }

    init {
        // The 2D/3D switch lives in the settings (the Settings screen changes it too): follow it.
        scope.launch {
            settings.settings.collect { st -> _ui.update { if (it.view3d == st.view3d && it.buildings3d == st.buildings3d && it.voiceOn == st.voiceEnabled) it else it.copy(view3d = st.view3d, buildings3d = st.buildings3d, voiceOn = st.voiceEnabled) } }
        }
        cameraSettings?.let { store -> scope.launch { store.settings.collect { _ui.update(::cameraUi) } } }
        scope.launch { controller.state.collect(::onState) }
        scope.launch { controller.problem.collect { p -> _ui.update { it.copy(problem = p) } } }
        scope.launch { controller.events.collect(::onEvent) }
        scope.launch { controller.announcements.collect { a -> sinks.forEach { runCatching { it.onAnnouncement(a) } } } }
    }

    /**
     * Starts following [plan] (computed WITH guidance) through the stops [via]. [simulate] feeds it with a simulated
     * walk at [speedKmh] instead of the real location, and nothing about it is saved. Returns false, changing
     * nothing, when the plan cannot be followed.
     */
    fun begin(plan: RoutePlan, via: List<LatLon>, trip: NavTrip, simulate: Boolean = false, speedKmh: Int = simulation.speedKmh): Boolean {
        val withStops = plan.withStops(via)
        synchronized(lock) {
            simulation.stop()
            if (!simulate) location.endSimulation() else location.beginSimulation()
            tripStartMillis = clock()
            flashJob?.cancel()
            flashUntil = 0L
            overviewJob?.cancel()
            _ui.value = idleUi().copy(
                phase = NavPhase.ON_ROUTE, simulated = simulate, simulationSpeedKmh = speedKmh.coerceIn(NavSimulation.MIN_SPEED_KMH, NavSimulation.MAX_SPEED_KMH),
            )
            if (!controller.start(withStops, 0.0, trip, persist = !simulate)) {
                location.endSimulation()
                _ui.value = idleUi()
                return false
            }
            if (simulate) simulation.start(withStops, 0.0, speedKmh) else service.start()
        }
        currentTrip = trip.takeIf { !simulate }
        suggestAfterMillis = 0L
        startTraffic(trip.profile == RoutingProfile.CAR && !simulate)
        sinks.forEach { runCatching { it.onNavigationStarted(simulate) } }
        return true
    }

    /**
     * Adds [point] as a stop of the trip in progress (see [NavigationController.addStop]). The trip, the service, the
     * voice and the camera go on; only the route changes. A simulated trip restarts its walk on the new route (which
     * begins where the vehicle is). Any result but ADDED leaves the trip as it was.
     */
    suspend fun addStop(point: LatLon): AddStopResult {
        val ui = _ui.value
        if (!ui.active || ui.phase == NavPhase.ARRIVED) return AddStopResult.NOT_NAVIGATING
        val outcome = controller.addStop(point)
        val plan = outcome.plan
        if (outcome.result == AddStopResult.ADDED && plan != null && _ui.value.simulated) {
            synchronized(lock) { simulation.start(plan, 0.0, simulation.speedKmh) }
        }
        return outcome.result
    }

    /** The user ends the trip (or leaves the arrival summary): everything is cleaned, including the saved state. */
    fun stop() {
        val wasArrived = _ui.value.phase == NavPhase.ARRIVED
        val wasActive = _ui.value.active
        synchronized(lock) {
            simulation.stop()
            controller.stop()
            location.endSimulation()
            flashJob?.cancel()
            overviewJob?.cancel()
            _ui.update { idleUi() }
        }
        trafficJob?.cancel()
        service.stop()
        if (wasActive) sinks.forEach { runCatching { it.onNavigationEnded(wasArrived) } }
    }

    // --- Following / recenter / glove ---

    fun onUserMovedMap() {
        overviewJob?.cancel()
        _ui.update { if (it.active && (it.following || it.overview)) it.copy(following = false, overview = false) else it }
    }

    fun recenter() {
        overviewJob?.cancel()
        _ui.update { if (it.active) it.copy(following = true, overview = false) else it }
    }

    /** Switches between the 3D and the flat 2D camera; the choice is saved in the navigation settings. */
    fun setView3d(on: Boolean) = settings.update { it.copy(view3d = on) }

    /** Mutes or unmutes the spoken guidance (the same switch as Settings, Navigation, Voice guidance). */
    fun setVoice(on: Boolean) = settings.update { it.copy(voiceEnabled = on) }

    /**
     * Quick mute of the camera and incident alerts, sound and voice of both categories (the chip keeps showing; the
     * navigation Mute still silences everything). Only the separate muted flag changes: the per-category modes are kept.
     */
    fun setCameraVoice(on: Boolean) {
        cameraSettings?.update { it.copy(alertsMuted = !on) }
    }

    /**
     * Frames the whole remaining route for [overviewMillis] (the map side is [NavHost]'s), then goes back to following.
     * A touch of the map or "recenter" ends it earlier.
     */
    fun showOverview() {
        val ui = _ui.value
        if (!ui.active || ui.phase == NavPhase.ARRIVED) return
        overviewJob?.cancel()
        _ui.update { it.copy(overview = true, following = false) }
        overviewJob = scope.launch {
            delay(overviewMillis)
            recenter()
        }
    }

    fun setGlove(on: Boolean) {
        prefs.glove = on
        _ui.update { it.copy(glove = on) }
    }

    // --- Simulation speed ---

    fun simulationFaster() = changeSpeed(faster = true)

    fun simulationSlower() = changeSpeed(faster = false)

    private fun changeSpeed(faster: Boolean) {
        val ui = _ui.value
        if (!ui.simulated || ui.phase == NavPhase.ARRIVED) return
        val along = ui.nav?.traveledMeters ?: 0.0
        if (faster) simulation.faster(along) else simulation.slower(along)
        _ui.update { it.copy(simulationSpeedKmh = simulation.speedKmh) }
    }

    // --- Coming back after the process died ---

    /** Call when the activity comes to the front: shows the "resume" offer if a valid saved trip exists. */
    fun refreshResumable() {
        val offer = !controller.isActive && _ui.value.phase == null && controller.hasResumable()
        _ui.update { if (it.phase == null) it.copy(resumable = offer) else it }
    }

    /** Continues the saved trip. Returns whether there was one to continue. */
    fun resume(): Boolean {
        val ok = synchronized(lock) {
            location.endSimulation()
            tripStartMillis = clock()
            controller.resume()
        }
        _ui.update { it.copy(resumable = false) }
        if (ok) {
            currentTrip = null // a resumed trip's options are not known here: no suggestions until the next trip
            startTraffic(controller.route.value != null && !_ui.value.simulated)
            service.resume()
            sinks.forEach { runCatching { it.onNavigationStarted(false) } }
        }
        return ok
    }

    /** Forgets the saved trip. */
    fun discardResumable() {
        controller.stop()
        _ui.update { it.copy(resumable = false) }
    }

    // --- Live traffic ---

    /** Starts the periodic estimate of the time still to drive; nothing when the feed is off or the trip is not a real car trip. */
    private fun startTraffic(wanted: Boolean) {
        trafficJob?.cancel()
        if (!wanted || !traffic.enabled) return
        trafficJob = scope.launch {
            delay(trafficFirstMillis)
            while (true) {
                refreshTraffic()
                delay(trafficEveryMillis)
            }
        }
    }

    private suspend fun refreshTraffic() {
        val st = _ui.value.nav ?: return
        val plan = controller.route.value ?: return
        if (st.remainingSeconds <= 0.0) return
        val rest = RouteTraffic.remaining(plan.geometry, st.traveledMeters)
        if (rest.size < 2) return
        val outcome = try {
            withContext(io) {
                val speeds = RouteSpeeds.of(plan.geometry, plan.pointSeconds)
                traffic.estimate(rest, st.remainingSeconds, speeds?.let { s -> { along -> s.at(st.traveledMeters + along) } })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return
        }
        val estimate = (outcome as? TrafficOutcome.Ready)?.estimate
        val factor = estimate?.let { (it.adjustedSeconds / st.remainingSeconds).coerceIn(1.0, MAX_TRAFFIC_FACTOR) } ?: 1.0
        if (estimate == null || estimate.delaySeconds < SUGGEST_MIN_DELAY_SECONDS) _ui.update { it.copy(suggestion = null) }
        _ui.update { cur -> cur.nav?.let { n -> cur.copy(trafficFactor = factor, trafficDelaySeconds = estimate?.delaySeconds ?: 0.0, etaMillis = clock() + (n.remainingSeconds * factor * 1000).toLong()) } ?: cur }
        if (estimate != null && estimate.delaySeconds >= SUGGEST_MIN_DELAY_SECONDS) suggestFaster(st, rest, estimate)
    }

    /**
     * Looks for a way around the jam: the routes through a point on each side of the middle of what is left, timed with the
     * traffic. Only with no intermediate stops, a delay of at least [SUGGEST_MIN_DELAY_SECONDS], and not again for
     * [SUGGEST_PAUSE_MILLIS] after the driver answered. Silent: no voice, no sound, nothing that takes the eyes off the road
     * beyond a card the driver can ignore.
     */
    private suspend fun suggestFaster(st: NavState, rest: List<LatLon>, current: com.alforjadigital.ultimatemaps.core.traffic.TrafficEstimate) {
        val provider = reroutes ?: return
        val trip = currentTrip ?: return
        if (st.stopsRemaining != 0 || _ui.value.suggestion != null || clock() < suggestAfterMillis) return
        val destination = rest.lastOrNull() ?: return
        val around = AroundTraffic.find(
            rest, current, SUGGEST_MIN_SAVING_SECONDS,
            route = { slow ->
                try {
                    provider.route(st.position, st.bearingDegrees, emptyList(), destination, trip.copy(slowRoads = slow))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            },
            estimate = { plan -> (withContext(io) { traffic.estimate(plan.geometry, plan.durationSeconds, RouteSpeeds.of(plan.geometry, plan.pointSeconds)?.let { it::at }) } as? TrafficOutcome.Ready)?.estimate },
        )
        val remainingPlan = RoutePlan(rest, st.remainingMeters, st.remainingSeconds)
        var best: RoutePlan? = around?.plan
        var bestSeconds = around?.traffic?.adjustedSeconds ?: current.adjustedSeconds
        for (side in listOf(Detours.Side.LEFT, Detours.Side.RIGHT)) {
            val via = Detours.viaPoint(rest, side) ?: continue
            val alt = try {
                provider.route(st.position, st.bearingDegrees, listOf(via), destination, trip)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            } ?: continue
            if (!RoutePreviewController.worthOffering(remainingPlan, alt, emptyList())) continue
            val seconds = (withContext(io) { traffic.estimate(alt.geometry, alt.durationSeconds, RouteSpeeds.of(alt.geometry, alt.pointSeconds)?.let { it::at }) } as? TrafficOutcome.Ready)?.estimate?.adjustedSeconds ?: continue
            if (seconds < bestSeconds) {
                best = alt
                bestSeconds = seconds
            }
        }
        val saved = current.adjustedSeconds - bestSeconds
        val plan = best ?: return
        if (saved >= SUGGEST_MIN_SAVING_SECONDS && saved >= current.adjustedSeconds * SUGGEST_MIN_SAVING_SHARE) {
            _ui.update { if (it.active && it.phase != NavPhase.ARRIVED) it.copy(suggestion = RouteSuggestion(plan, saved)) else it }
        }
    }

    /** The driver takes the faster route: the follower switches to it without restarting the trip. */
    fun acceptSuggestion() {
        val s = _ui.value.suggestion ?: return
        suggestAfterMillis = clock() + SUGGEST_PAUSE_MILLIS
        _ui.update { it.copy(suggestion = null) }
        controller.replaceRoute(s.plan)
    }

    /** The driver keeps the route; no new suggestion for a while. */
    fun dismissSuggestion() {
        suggestAfterMillis = clock() + SUGGEST_PAUSE_MILLIS
        _ui.update { it.copy(suggestion = null) }
    }

    // --- From the follower ---

    private fun onState(st: NavState?) {
        if (st == null) {
            // The controller ended. After an arrival the service stops it on its own: the summary stays until dismissed.
            val ui = _ui.value
            // No snapshot seen yet: this null is the controller replacing the previous trip while [begin] starts ours.
            if (!ui.active || ui.phase == NavPhase.ARRIVED || ui.nav == null) return
            val last = ui.nav
            if (last != null && last.remainingMeters <= ARRIVAL_SLACK_METERS) {
                // The ARRIVED snapshot was conflated away: the last one was a few metres from the end.
                finishArrival(last)
            } else {
                // Stopped from the notification (or the process restarted without a trip): close the screen.
                simulation.stop()
                trafficJob?.cancel()
                location.endSimulation()
                sinks.forEach { runCatching { it.onNavigationEnded(false) } }
                overviewJob?.cancel()
                _ui.update { idleUi() }
            }
            return
        }
        if (_ui.value.phase == NavPhase.ARRIVED) return
        if (st.status == NavStatus.ARRIVED) {
            finishArrival(st)
            return
        }
        // A new route (a reroute, an added stop) makes the last traffic estimate stale until the next one.
        val newRoute = st.routeRevision != trafficRevision
        trafficRevision = st.routeRevision
        _ui.update {
            val factor = if (newRoute) 1.0 else it.trafficFactor
            it.copy(
                phase = phaseOf(st, flashActive()),
                nav = st,
                etaMillis = clock() + (st.remainingSeconds * factor * 1000).toLong(),
                trafficFactor = factor,
                trafficDelaySeconds = if (newRoute) 0.0 else it.trafficDelaySeconds,
                suggestion = if (newRoute) null else it.suggestion,
                simulated = if (it.phase == null) location.isSimulated else it.simulated,
                resumable = false,
            )
        }
    }

    private fun finishArrival(st: NavState) {
        trafficJob?.cancel()
        simulation.stop()
        val now = clock()
        sinks.forEach { runCatching { it.onNavigationEnded(true) } }
        _ui.update {
            it.copy(
                phase = NavPhase.ARRIVED,
                nav = st,
                etaMillis = now,
                summary = NavSummary(st.traveledMeters.coerceAtLeast(0.0), (now - tripStartMillis).coerceAtLeast(0L), it.stopsReached, it.simulated),
            )
        }
    }

    private fun onEvent(e: NavEvent) {
        sinks.forEach { runCatching { it.onEvent(e) } }
        if (e !is NavEvent.StopReached) return
        flashUntil = clock() + stopFlashMillis
        _ui.update { it.copy(stopsReached = it.stopsReached + 1, phase = if (it.phase == NavPhase.ON_ROUTE) NavPhase.STOP_REACHED else it.phase) }
        flashJob?.cancel()
        flashJob = scope.launch {
            delay(stopFlashMillis)
            _ui.update { if (it.phase == NavPhase.STOP_REACHED) it.copy(phase = NavPhase.ON_ROUTE) else it }
        }
    }

    private fun flashActive() = clock() < flashUntil

    private fun phaseOf(st: NavState, flash: Boolean): NavPhase = when (st.status) {
        NavStatus.ON_ROUTE -> if (flash) NavPhase.STOP_REACHED else NavPhase.ON_ROUTE
        NavStatus.OFF_ROUTE -> NavPhase.OFF_ROUTE
        NavStatus.REROUTING -> NavPhase.REROUTING
        NavStatus.NO_SIGNAL -> NavPhase.NO_SIGNAL
        NavStatus.ARRIVED -> NavPhase.ARRIVED
    }

    companion object {
        /** Live traffic is re-read this often while driving (the feed itself updates about every minute). */
        const val TRAFFIC_EVERY_MILLIS = 5 * 60_000L
        const val TRAFFIC_FIRST_MILLIS = 5_000L
        const val MAX_TRAFFIC_FACTOR = 5.0

        /** A faster route is offered only for a jam this big, saving this much (and this share of the time left). */
        const val SUGGEST_MIN_DELAY_SECONDS = 300.0
        const val SUGGEST_MIN_SAVING_SECONDS = 300.0
        const val SUGGEST_MIN_SAVING_SHARE = 0.10
        const val SUGGEST_PAUSE_MILLIS = 15 * 60_000L
        const val STOP_FLASH_MILLIS = 6_000L

        /** How long the route overview stays before the camera goes back to following. */
        const val OVERVIEW_MILLIS = 8_000L

        /** If the controller vanishes with the last snapshot this close to the end, the user had arrived. */
        const val ARRIVAL_SLACK_METERS = 60.0
    }
}
