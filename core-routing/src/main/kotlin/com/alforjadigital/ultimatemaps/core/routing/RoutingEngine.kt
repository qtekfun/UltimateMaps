package com.alforjadigital.ultimatemaps.core.routing

import com.alforjadigital.ultimatemaps.core.geo.LatLon

enum class RoutingProfile { CAR, FOOT, BIKE }

/**
 * How strongly bike routing prefers cycle infrastructure (cycleways, cycle lanes and tracks, roads open to bikes
 * as tagged by OpenStreetMap; see `docs/phase2/bike-cycleways.md`). Only applies to [RoutingProfile.BIKE].
 * [OFF] is the stock CoMaps behaviour, which already favours tagged cycle infrastructure.
 */
enum class BikeCycleways {
    OFF,
    PREFER,
    STRONGLY_PREFER,

    /** Non-cycle roads are excluded. Often finds no route: the engine then answers with a distinct "no cycle route" code. */
    ONLY,
}

/**
 * Road classes to avoid. They are hard exclusions in the CoMaps core: if the only way
 * needs one of them the route fails (returns null) instead of being penalised.
 * [avoidMotorways] and [avoidTolls] only apply to [RoutingProfile.CAR];
 * [avoidFerries] and [avoidUnpaved] apply to every profile. [bikeCycleways] only applies to [RoutingProfile.BIKE].
 */
data class RouteOptions(
    val avoidMotorways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val bikeCycleways: BikeCycleways = BikeCycleways.OFF,
) {
    /**
     * Compact form shared by the native core, the isolated core wire protocol and the saved navigation state. Bits 0 to
     * 3: motorways, tolls, ferries, unpaved (same order as `um::AvoidFlags`); bits 4 and 5: [bikeCycleways] ordinal.
     */
    fun toFlags(): Int =
        (if (avoidMotorways) 1 else 0) or (if (avoidTolls) 2 else 0) or (if (avoidFerries) 4 else 0) or
            (if (avoidUnpaved) 8 else 0) or (bikeCycleways.ordinal shl CYCLE_SHIFT)

    companion object {
        private const val CYCLE_SHIFT = 4

        /** Inverse of [toFlags]; unknown cycle levels decode to [BikeCycleways.OFF]. */
        fun fromFlags(f: Int): RouteOptions = RouteOptions(
            avoidMotorways = f and 1 != 0,
            avoidTolls = f and 2 != 0,
            avoidFerries = f and 4 != 0,
            avoidUnpaved = f and 8 != 0,
            bikeCycleways = BikeCycleways.entries.getOrElse((f shr CYCLE_SHIFT) and 3) { BikeCycleways.OFF },
        )
    }
}

data class RouteRequest(
    val from: LatLon,
    val to: LatLon,
    val via: List<LatLon> = emptyList(),
    val profile: RoutingProfile = RoutingProfile.CAR,
    val options: RouteOptions = RouteOptions(),
    /** Live traffic to route around, by car only. The times of the resulting [RoutePlan] do not include it. */
    val slowRoads: List<SlowRoad> = emptyList(),
    /** Where the vehicle is heading (degrees from north): the route starts that way instead of turning round. Null: unknown. */
    val bearingDegrees: Float? = null,
    /** How many of the last [via] points are not stops of the user: they only gave an alternative its shape. */
    val shapingPoints: Int = 0,
) {
    /** The points the user asked to pass through. */
    val stops: List<LatLon> get() = via.dropLast(shapingPoints)
}

/**
 * One step between two consecutive points of a route the engine calculated before, with the same coordinates, that is slow
 * now: [level] is 0 (standstill) to 4 (almost free), or [CLOSED]. The engine ignores the ones it does not know.
 */
data class SlowRoad(val from: LatLon, val to: LatLon, val level: Int) {
    companion object {
        const val CLOSED = 6

        /** The share of the free speed that the engine counts for each level. */
        private val SHARES = doubleArrayOf(0.08, 0.16, 0.33, 0.58, 0.83)

        /** The level closest to a [ratio] of the free speed; null when it is as good as free. */
        fun levelOf(ratio: Double): Int? {
            if (!(ratio < 0.91)) return null
            return SHARES.indices.minByOrNull { kotlin.math.abs(kotlin.math.ln(SHARES[it] / ratio.coerceAtLeast(0.01))) }
        }

        /** Five numbers per road, as the engine reads them. */
        fun flat(roads: List<SlowRoad>): DoubleArray {
            val out = DoubleArray(roads.size * 5)
            roads.forEachIndexed { i, r ->
                out[5 * i] = r.from.lat
                out[5 * i + 1] = r.from.lon
                out[5 * i + 2] = r.to.lat
                out[5 * i + 3] = r.to.lon
                out[5 * i + 4] = r.level.toDouble()
            }
            return out
        }

        /** Inverse of [flat]; stretches with impossible numbers are left out. */
        fun ofFlat(numbers: DoubleArray): List<SlowRoad> = (0..numbers.size - 5 step 5).mapNotNull { i ->
            val from = LatLon.ofOrNull(numbers[i], numbers[i + 1]) ?: return@mapNotNull null
            val to = LatLon.ofOrNull(numbers[i + 2], numbers[i + 3]) ?: return@mapNotNull null
            SlowRoad(from, to, numbers[i + 4].toInt()).takeIf { it.level in 0..4 || it.level == CLOSED }
        }
    }
}

data class RoutePlan(
    val geometry: List<LatLon>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    /** Maneuvers, lanes and speed limits for turn-by-turn; [RouteGuidance.EMPTY] when the engine gives none. */
    val guidance: RouteGuidance = RouteGuidance.EMPTY,
    /**
     * Height in metres above sea level of every [geometry] point, [Double.NaN] where the maps have none; empty when the
     * engine gives no heights (then nothing is known). Same size as [geometry] when present. Raw: smoothing and the
     * ascent/descent are [ElevationProfile]'s job.
     */
    val altitudes: List<Double> = emptyList(),
    /**
     * Seconds from the start to every [geometry] point, as the engine counts them (free road, no live traffic), never
     * decreasing; empty when the engine does not say. Same size as [geometry] when present. See [RouteSpeeds].
     */
    val pointSeconds: List<Double> = emptyList(),
)

/** On-device routing contract. Returns null when no route exists. */
interface RoutingEngine : AutoCloseable {
    fun route(request: RouteRequest): RoutePlan?
}
