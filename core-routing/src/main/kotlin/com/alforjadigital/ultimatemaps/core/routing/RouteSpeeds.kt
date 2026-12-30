package com.alforjadigital.ultimatemaps.core.routing

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The speed the engine assumes along a route, from the time it gives to every point ([RoutePlan.pointSeconds]). Used to
 * place a traffic jam where the time really goes: a kilometre of city street takes far longer than one of motorway.
 */
class RouteSpeeds private constructor(private val meters: DoubleArray, private val seconds: DoubleArray) {
    /**
     * Metres per second around [alongMeters] from the start, averaged over [WINDOW_METERS] so that one point with a turn or
     * a traffic light does not stand for the whole street. Clamped to the route's ends.
     */
    fun at(alongMeters: Double): Double {
        val total = meters.last()
        val from = (alongMeters - WINDOW_METERS / 2).coerceIn(0.0, maxOf(0.0, total - WINDOW_METERS))
        val to = minOf(total, from + WINDOW_METERS)
        val time = secondsAt(to) - secondsAt(from)
        return if (time <= 0.0) MAX_MPS else ((to - from) / time).coerceIn(MIN_MPS, MAX_MPS)
    }

    private fun secondsAt(m: Double): Double {
        var i = meters.binarySearch(m)
        if (i >= 0) return seconds[i]
        i = -i - 1
        if (i <= 0) return seconds.first()
        if (i >= meters.size) return seconds.last()
        val t = (m - meters[i - 1]) / (meters[i] - meters[i - 1])
        return seconds[i - 1] + (seconds[i] - seconds[i - 1]) * t
    }

    companion object {
        const val WINDOW_METERS = 200.0
        private const val MIN_MPS = 1.0
        private const val MAX_MPS = 50.0
        private const val METERS_PER_DEGREE = 111_195.0

        /** Null when the times are missing, do not match the geometry or make no sense: then nothing is assumed. */
        fun of(geometry: List<LatLon>, pointSeconds: List<Double>): RouteSpeeds? {
            if (geometry.size < 2 || pointSeconds.size != geometry.size) return null
            val meters = DoubleArray(geometry.size)
            for (i in 1 until geometry.size) meters[i] = meters[i - 1] + between(geometry[i - 1], geometry[i])
            val seconds = DoubleArray(pointSeconds.size) { pointSeconds[it] }
            for (i in seconds.indices) if (!seconds[i].isFinite() || (i > 0 && seconds[i] < seconds[i - 1])) return null
            if (meters.last() <= 0.0 || seconds.last() <= seconds.first()) return null
            return RouteSpeeds(meters, seconds)
        }

        private fun between(a: LatLon, b: LatLon): Double {
            val dy = (b.lat - a.lat) * METERS_PER_DEGREE
            val dx = (b.lon - a.lon) * METERS_PER_DEGREE * cos(Math.toRadians((a.lat + b.lat) / 2))
            return sqrt(dx * dx + dy * dy)
        }
    }
}
