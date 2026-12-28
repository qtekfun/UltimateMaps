package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.core.nav.NavProblem
import com.alforjadigital.ultimatemaps.core.routing.Lane
import com.alforjadigital.ultimatemaps.core.routing.Maneuver
import com.alforjadigital.ultimatemaps.core.voice.DistanceUnits
import com.alforjadigital.ultimatemaps.nav.NavPhase
import com.alforjadigital.ultimatemaps.nav.NavUi
import kotlin.math.roundToInt

/** The units a car screen can show a distance in. */
enum class CarUnit { METERS, KILOMETERS, KILOMETERS_P1, FEET, MILES, MILES_P1 }

/** A distance already rounded to what is shown, so that two snapshots that look the same are equal. */
data class CarDistance(val value: Double, val unit: CarUnit) {
    companion object {
        /** The same steps as the phone (`RouteFormat.distance`): 10 m or 10 ft, then one decimal, then none. */
        fun of(meters: Double, units: DistanceUnits): CarDistance {
            val m = if (meters.isFinite()) meters.coerceAtLeast(0.0) else 0.0
            if (units == DistanceUnits.IMPERIAL) {
                val feet = m * FEET_PER_METER
                val miles = m / METERS_PER_MILE
                return when {
                    feet < 1000 -> CarDistance((feet / 10).roundToInt() * 10.0, CarUnit.FEET)
                    miles < 100 -> CarDistance((miles * 10).roundToInt() / 10.0, CarUnit.MILES_P1)
                    else -> CarDistance(miles.roundToInt().toDouble(), CarUnit.MILES)
                }
            }
            return when {
                m < 1000 -> CarDistance((m / 10).roundToInt() * 10.0, CarUnit.METERS)
                m < 100_000 -> CarDistance((m / 100).roundToInt() / 10.0, CarUnit.KILOMETERS_P1)
                else -> CarDistance((m / 1000).roundToInt().toDouble(), CarUnit.KILOMETERS)
            }
        }

        private const val FEET_PER_METER = 3.28084
        private const val METERS_PER_MILE = 1609.344
    }
}

/** What the guidance card says instead of a maneuver. */
enum class CarNotice { RECALCULATING, NO_SIGNAL, LOCATION_OFF, NO_PERMISSION, ARRIVED }

/**
 * Everything the car screen shows of a trip, rounded to what can be seen. The host limits how often an app may redraw, so the
 * screen is only refreshed when this value changes. Pure: no Android and no car library types.
 */
data class CarGuidance(
    val notice: CarNotice?,
    val maneuver: Maneuver?,
    val toManeuver: CarDistance?,
    val following: Maneuver?,
    val lanes: List<Lane>,
    val remaining: CarDistance?,
    val remainingMinutes: Long,
    /** Epoch minute of the arrival; 0 when unknown. */
    val arrivalMinute: Long,
    val voiceOn: Boolean,
) {
    companion object {
        /** Null when there is no trip. */
        fun of(ui: NavUi, units: DistanceUnits): CarGuidance? {
            if (!ui.active) return null
            val nav = ui.nav
            val notice = when {
                ui.phase == NavPhase.ARRIVED -> CarNotice.ARRIVED
                ui.problem == NavProblem.LOCATION_PERMISSION -> CarNotice.NO_PERMISSION
                ui.problem == NavProblem.LOCATION_DISABLED -> CarNotice.LOCATION_OFF
                ui.phase == NavPhase.OFF_ROUTE || ui.phase == NavPhase.REROUTING -> CarNotice.RECALCULATING
                // In a tunnel the position is estimated and the next maneuver still matters: keep showing it.
                ui.phase == NavPhase.NO_SIGNAL && nav?.nextManeuver == null -> CarNotice.NO_SIGNAL
                else -> null
            }
            val next = nav?.nextManeuver
            val seconds = (nav?.remainingSeconds ?: 0.0).takeIf { it.isFinite() } ?: 0.0
            return CarGuidance(
                notice = notice,
                maneuver = next?.maneuver,
                toManeuver = next?.let { CarDistance.of(it.distanceMeters, units) },
                following = nav?.followingManeuver?.maneuver,
                lanes = nav?.lanes.orEmpty(),
                remaining = nav?.let { CarDistance.of(it.remainingMeters, units) },
                remainingMinutes = (seconds * ui.trafficFactor / 60).roundToInt().coerceAtLeast(0).toLong(),
                arrivalMinute = ui.etaMillis / 60_000L,
                voiceOn = ui.voiceOn,
            )
        }
    }
}
