package com.alforjadigital.ultimatemaps.nav

import com.alforjadigital.ultimatemaps.core.geo.distanceTo
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import com.alforjadigital.ultimatemaps.core.map.CameraState
import com.alforjadigital.ultimatemaps.core.nav.NavState
import kotlin.math.abs

/**
 * The camera policy of the navigation: where the camera should be for a snapshot ([NavCameraPlanner] decides the
 * zoom, tilt, bearing and padding) and, to spare the battery and the GPU, WHEN it is worth moving it. The map is
 * never asked to move more often than [minIntervalMillis], nor for a change smaller than a few metres, degrees or
 * quarter zoom levels (a standing car costs nothing). A switch between flat and tilted (or a change of padding)
 * goes through at once.
 *
 * Stateful (throttle and bearing smoothing; the caller passes the time); not thread-safe, used from the main thread.
 */
class NavCamera(
    private val minIntervalMillis: Long = 800L,
    private val minMoveMeters: Double = 6.0,
    private val minBearingDegrees: Double = 4.0,
    private val minZoomDelta: Double = 0.25,
    private val planner: NavCameraPlanner = NavCameraPlanner(),
) {
    private var last: CameraState? = null
    private var lastAt = Long.MIN_VALUE

    /** The smoothed heading, for the arrow of the position marker; null before the first plan. */
    val heading: Double? get() = planner.heading

    /** Where the camera should be for [state] (no throttling). Feeds the bearing smoothing: call it once per snapshot. */
    fun target(
        nav: NavState, mode3d: Boolean = true, screenHeightPx: Int = 0,
        /** Parts of the map a panel covers (a side column, the bottom half in tabletop): the camera centres in what is left. */
        covered: CameraPadding = CameraPadding.NONE,
    ): CameraState {
        val state = nav.asDriven()
        val next = state.nextManeuver
        val plan = planner.plan(
            CameraPlanInput(
                speedMps = state.speedMps,
                distanceToManeuverMeters = next?.distanceMeters,
                maneuver = next?.maneuver?.type,
                mode3d = mode3d,
                screenHeightPx = (screenHeightPx - covered.top - covered.bottom).coerceAtLeast(if (screenHeightPx > 0) 1 else 0),
                bearingDegrees = state.bearingDegrees.toDouble(),
            ),
        )
        val padding = if (covered == CameraPadding.NONE) {
            plan.padding
        } else {
            CameraPadding(
                covered.left + plan.padding.left, covered.top + plan.padding.top,
                covered.right + plan.padding.right, covered.bottom + plan.padding.bottom,
            )
        }
        return CameraState(state.position, plan.zoom, plan.bearing, plan.tilt, padding)
    }

    /**
     * The camera to animate to now, or null when the last one sent is still good enough (or too recent).
     * [force] skips the throttle (the user pressed "recenter").
     */
    fun next(
        state: NavState, nowMillis: Long, force: Boolean = false, mode3d: Boolean = true, screenHeightPx: Int = 0,
        covered: CameraPadding = CameraPadding.NONE,
    ): CameraState? {
        val t = target(state, mode3d, screenHeightPx, covered)
        val prev = last
        if (!force && prev != null) {
            val modeChanged = (prev.tilt == 0.0) != (t.tilt == 0.0) || prev.padding != t.padding
            if (!modeChanged) {
                if (nowMillis - lastAt < minIntervalMillis) return null
                val moved = prev.center.distanceTo(t.center)
                if (moved < minMoveMeters && bearingDelta(prev.bearing, t.bearing) < minBearingDegrees &&
                    abs(prev.zoom - t.zoom) < minZoomDelta && abs(prev.tilt - t.tilt) < MIN_TILT_DELTA
                ) {
                    return null
                }
            }
        }
        last = t
        lastAt = nowMillis
        return t
    }

    /** Forget what was sent (the user moved the map by hand, or navigation restarted); the bearing smoothing stays. */
    fun reset() {
        last = null
        lastAt = Long.MIN_VALUE
    }

    /** [reset] and also forget the heading: the navigation ended. */
    fun forget() {
        reset()
        planner.reset()
    }

    /** How long the animation to the next camera should take: a bit less than the update interval, so it flows. */
    val animationMillis: Int get() = (minIntervalMillis * 1.1).toInt()

    companion object {
        /** Easing into the tilt (navigation starts, the user recenters, 2D/3D is switched). */
        const val TRANSITION_MILLIS = 1_200

        /** Easing back to the flat north-up view when navigation stops. */
        const val LEAVE_MILLIS = 900

        const val MIN_TILT_DELTA = 3.0

        fun bearingDelta(a: Double, b: Double): Double = NavCameraPlanner.angularDistance(a, b)
    }
}
