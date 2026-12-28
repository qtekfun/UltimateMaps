package com.alforjadigital.ultimatemaps.nav

import com.alforjadigital.ultimatemaps.core.map.LocationFix
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.routing.RoutePlan
import java.io.File
import java.util.Locale
import java.util.concurrent.Executor

/**
 * The last trips as text, to find out why a navigation went wrong: each position of the GPS, what the app made of it, and
 * each route it followed. It says where the user was, so it is off until they turn it on, it stays in the private folder of
 * the app (no backup, never in the diagnostic notes), it leaves the phone only as a file the user saves, and turning it off
 * deletes it. Only the last [KEEP] trips are kept, each up to [maxBytes].
 */
class TripLog(
    private val dir: File,
    private val enabled: () -> Boolean,
    private val writer: Executor,
    private val maxBytes: Long = 3_000_000,
    private val now: () -> Long = System::currentTimeMillis,
) : NavEventSink {
    // Only touched on [writer].
    private var file: File? = null
    private var route: RoutePlan? = null

    override fun onNavigationStarted(simulated: Boolean) = writer.execute { file = null }

    override fun onNavigationEnded(arrived: Boolean) = write { file?.appendText("END arrived=$arrived\n"); file = null }

    /** A position of the GPS during a navigation, with the state it found. */
    fun onFix(fix: LocationFix, state: NavState?) {
        if (state == null || !enabled()) return
        write {
            if (!enabled()) return@write
            val f = file ?: open()
            if (f.length() > maxBytes) return@write
            f.appendText(buildString {
                state.route?.takeIf { it !== route }?.let { r ->
                    route = r
                    append("ROUTE ").append(state.routeRevision)
                    r.geometry.forEach { append(' ').append(n(it.lat, 6)).append(',').append(n(it.lon, 6)) }
                    append('\n')
                }
                append("FIX ${fix.timeMillis} ${n(fix.point.lat, 6)},${n(fix.point.lon, 6)} acc=${n(fix.accuracyMeters, 1)} v=${n(fix.speedMps, 2)} b=${n(fix.bearingDegrees, 0)}")
                val shown = state.offRoutePosition ?: state.position
                append(" | ${state.status} ${n(shown.lat, 6)},${n(shown.lon, 6)} along=${n(state.traveledMeters, 1)} off=${n(state.offRouteMeters, 1)} rev=${state.routeRevision}\n")
            })
        }
    }

    /** Whether there is a trip to save. */
    fun isEmpty(): Boolean = trips().isEmpty()

    /** Everything kept, oldest first. */
    fun read(): String = trips().joinToString("\n") { it.readText() }

    fun clear() = write {
        trips().forEach { it.delete() }
        file = null
    }

    private fun trips(): List<File> = dir.listFiles { f -> f.name.endsWith(".trip") }.orEmpty().sortedBy { it.name }

    private fun open(): File {
        dir.mkdirs()
        trips().dropLast(KEEP - 1).forEach { it.delete() }
        route = null
        return File(dir, "%015d.trip".format(Locale.ROOT, now())).also {
            it.writeText("TRIP 1\n")
            file = it
        }
    }

    /** A full or broken disk must not disturb the navigation. */
    private fun write(block: () -> Unit) = writer.execute { runCatching(block) }

    private fun n(v: Number?, decimals: Int): String = if (v == null || v.toDouble().isNaN()) "-" else "%.${decimals}f".format(Locale.ROOT, v.toDouble())

    private companion object {
        const val KEEP = 3
    }
}
