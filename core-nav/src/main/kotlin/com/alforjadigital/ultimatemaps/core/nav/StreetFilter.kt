package com.alforjadigital.ultimatemaps.core.nav

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The streets around the user as straight pieces between nodes; pieces that share a node are connected. */
class StreetGraph(lines: List<List<LatLon>>) {
    internal val lat = ArrayList<Double>()
    internal val lon = ArrayList<Double>()
    internal val from = ArrayList<Int>()
    internal val to = ArrayList<Int>()
    internal val at = ArrayList<MutableList<Int>>()

    init {
        val ids = HashMap<Long, Int>()
        fun node(p: LatLon): Int = ids.getOrPut(key(p)) {
            lat += p.lat
            lon += p.lon
            at += ArrayList<Int>(4)
            lat.size - 1
        }
        val seen = HashSet<Long>()
        for (line in lines) for (i in 1 until line.size) {
            val a = node(line[i - 1])
            val b = node(line[i])
            if (a == b || !seen.add(min(a, b).toLong() shl 32 or max(a, b).toLong())) continue
            at[a] += from.size
            at[b] += from.size
            from += a
            to += b
        }
    }

    val size: Int get() = from.size

    private val index = ids()
    private fun ids(): Map<Long, Int> = lat.indices.associateBy { key(LatLon(lat[it], lon[it])) }

    /** The node at a point of the route: the core rounds both apart by some centimetres, so the cells around count too. */
    internal fun nodeAt(p: LatLon): Int {
        for (dy in intArrayOf(0, -1, 1)) for (dx in intArrayOf(0, -1, 1)) {
            index[cell(Math.round(p.lat * 1e5) + dy, Math.round(p.lon * 1e5) + dx)]?.let { return it }
        }
        return -1
    }

    private fun key(p: LatLon): Long = cell(Math.round(p.lat * 1e5), Math.round(p.lon * 1e5))
    private fun cell(y: Long, x: Long): Long = y shl 32 xor (x and 0xffffffffL)
}

/** Where a walker is: [onRoute] is the probability of being on the route; the place is on it when [shownOnRoute]. */
class Whereabouts(val onRoute: Double, val shownOnRoute: Boolean, val position: LatLon, val alongMeters: Double, val bearingDegrees: Double, val spreadMeters: Double)

/**
 * Finds out which street a walker is on, and with it whether they still follow the route.
 *
 * Between buildings the GPS is off by tens of metres, to the same side for half a minute. Measuring the distance to the route
 * and waiting mixes up two unknowns: where one is and how wrong the GPS is. This estimates both together (a particle filter):
 * several hundred guesses walk at the speed of the walker along the route, along the other streets or, rarely, across open ground;
 * each keeps its own estimate of the present error of the GPS, and those whose error would have to jump or grow too large
 * die out. Whoever turns into another street leaves behind the guesses that went on along the route, because no steady error
 * explains the fixes any more.
 *
 * The constants describe how people walk and how a GPS errs; none of them is a distance or a wait to tune.
 */
class StreetFilter(private var route: RouteGeometry, streets: StreetGraph?, startAlong: Double, seed: Long = 1L) {
    private val random = Random(seed)
    private var graph: StreetGraph? = streets
    private var lat0 = route.pointAt(startAlong).lat
    private var lon0 = route.pointAt(startAlong).lon
    private val kx = METERS_PER_DEGREE * cos(Math.toRadians(lat0))

    private var kind = IntArray(COUNT) // ROUTE, STREET, FREE
    private var pos = DoubleArray(COUNT) // metres along the route or the piece
    private var piece = IntArray(COUNT)
    private var forward = BooleanArray(COUNT)
    private var x = DoubleArray(COUNT)
    private var y = DoubleArray(COUNT)
    private var course = DoubleArray(COUNT)
    private var pace = DoubleArray(COUNT)
    private var errX = DoubleArray(COUNT)
    private var errY = DoubleArray(COUNT)
    private var errVar = DoubleArray(COUNT)
    private val weight = DoubleArray(COUNT) { 1.0 / COUNT }
    private var lastTime = -1L
    private var shownOnRoute = true
    private val tmp = DoubleArray(2)
    private var vertexNode = nodes()

    private fun nodes() = IntArray(route.size) { i -> graph?.nodeAt(route.pointAt(route.alongOfIndex(i))) ?: -1 }

    private fun ex(lon: Double) = (lon - lon0) * kx
    private fun ny(lat: Double) = (lat - lat0) * METERS_PER_DEGREE

    /** The first fix: the guesses start on the route around the place nearest to it, and some on the streets around. */
    private fun begin(fx: Double, fy: Double, along: Double, sigma: Double, speed: Double) {
        val near = nearPieces(fx, fy, 2.5 * sigma)
        for (i in 0 until COUNT) {
            errVar[i] = sigma * sigma
            errX[i] = 0.0
            errY[i] = 0.0
            pace[i] = max(0.0, speed + PACE_ERROR * random.nextGaussian())
            if (near.isNotEmpty() && random.nextDouble() < 0.3) {
                val s = near[random.nextInt(near.size)]
                toStreet(i, s, random.nextDouble() * lengthOf(s), random.nextBoolean())
            } else {
                kind[i] = ROUTE
                pos[i] = (along + sigma * random.nextGaussian()).coerceIn(0.0, route.totalMeters)
            }
            place(i)
        }
    }

    /** The streets around have been read, or read again further on. */
    fun setStreets(streets: StreetGraph) {
        for (i in 0 until COUNT) if (kind[i] == STREET) kind[i] = FREE
        graph = streets
        vertexNode = nodes()
        if (lastTime >= 0) for (i in 0 until COUNT) if (kind[i] == FREE) rejoin(i, SAME_STREET)
    }

    /**
     * Goes on with another route, knowing what it knew: the place and the error of the GPS. Half of the guesses
     * take it whatever way they were going, because whoever is told to turn round may do so.
     */
    fun follow(next: RouteGeometry): StreetFilter {
        route = next
        vertexNode = nodes()
        shownOnRoute = true
        if (lastTime < 0) return this
        val m = RouteMatch()
        for (i in 0 until COUNT) {
            next.search(lat0 + y[i] / METERS_PER_DEGREE, lon0 + x[i] / kx, 0.0, NEW_ROUTE_METERS, Double.NaN, 0.0, m)
            val sameWay = angle(Math.toDegrees(course[i]), next.bearingAt(m.along).toDouble()) < 60
            if ((sameWay && m.distance < CLUSTER) || random.nextBoolean()) {
                val fromX = x[i]
                val fromY = y[i]
                kind[i] = ROUTE
                pos[i] = m.along
                place(i)
                errX[i] += fromX - x[i] // moved onto the line: the last fix stays explained
                errY[i] += fromY - y[i]
            } else if (kind[i] == ROUTE) {
                kind[i] = FREE
                rejoin(i, SAME_STREET)
            }
        }
        return this
    }

    fun onFix(timeMillis: Long, fix: LatLon, speedMps: Double, accuracyMeters: Double, nearestAlong: Double): Whereabouts {
        val fx = ex(fix.lon)
        val fy = ny(fix.lat)
        val sigma = max(MIN_SIGMA, accuracyMeters * CLAIM_FACTOR)
        val dt = if (lastTime < 0) 0.0 else (timeMillis - lastTime) / 1000.0
        if (lastTime < 0 || dt > 30.0) begin(fx, fy, nearestAlong, sigma, speedMps)
        lastTime = timeMillis
        val steps = max(1, Math.ceil(dt / 2.0).toInt())
        val keep = exp(-dt / MEMORY_SECONDS)
        var total = 0.0
        for (i in 0 until COUNT) {
            if (dt > 0) {
                pace[i] = max(0.0, speedMps + (pace[i] - speedMps) * 0.9 + PACE_NOISE * sqrt(dt) * random.nextGaussian())
                repeat(steps) { walk(i, pace[i] * dt / steps, dt / steps) }
            }
            place(i)
            // The error of the GPS: remembered, pulled to zero, less sure as time goes by; then what this fix says about it.
            val meanX = errX[i] * keep
            val meanY = errY[i] * keep
            val before = errVar[i] * keep * keep + sigma * sigma * (1 - keep * keep)
            val s = before + FIX_NOISE * FIX_NOISE
            val dx = fx - x[i] - meanX
            val dy = fy - y[i] - meanY
            weight[i] *= exp(-(dx * dx + dy * dy) / (2 * s)) / s + 1e-12
            val gain = before / s
            errX[i] = meanX + gain * dx
            errY[i] = meanY + gain * dy
            errVar[i] = before * (1 - gain)
            total += weight[i]
        }
        var squares = 0.0
        for (i in 0 until COUNT) {
            weight[i] /= total
            squares += weight[i] * weight[i]
        }
        val result = summary()
        if (1.0 / squares < COUNT / 2.0) resample()
        return result
    }

    private fun lengthOf(s: Int): Double {
        val g = graph!!
        val a = g.from[s]
        val b = g.to[s]
        return hypot((g.lon[b] - g.lon[a]) * kx, (g.lat[b] - g.lat[a]) * METERS_PER_DEGREE)
    }

    private fun toStreet(i: Int, s: Int, at: Double, ahead: Boolean) {
        kind[i] = STREET
        piece[i] = s
        pos[i] = at
        forward[i] = ahead
    }

    private fun place(i: Int) {
        when (kind[i]) {
            ROUTE -> {
                route.pointInto(pos[i], tmp)
                x[i] = ex(tmp[1])
                y[i] = ny(tmp[0])
                course[i] = Math.toRadians(route.bearingAt(pos[i]).toDouble())
            }
            STREET -> {
                val g = graph!!
                val a = g.from[piece[i]]
                val b = g.to[piece[i]]
                val f = (pos[i] / lengthOf(piece[i])).coerceIn(0.0, 1.0)
                val ax = ex(g.lon[a])
                val ay = ny(g.lat[a])
                val bx = ex(g.lon[b])
                val by = ny(g.lat[b])
                x[i] = ax + (bx - ax) * f
                y[i] = ay + (by - ay) * f
                course[i] = if (forward[i]) atan2(bx - ax, by - ay) else atan2(ax - bx, ay - by)
            }
        }
    }

    private fun walk(i: Int, meters: Double, seconds: Double) {
        if (random.nextDouble() < TURN_ROUND * seconds) turnRound(i)
        if (kind[i] != FREE && random.nextDouble() < (if (graph == null) LEAVE_UNKNOWN else LEAVE_STREETS) * seconds) {
            place(i)
            kind[i] = FREE
            course[i] += (random.nextDouble() - 0.5) * 2 * PI
        }
        when (kind[i]) {
            ROUTE -> alongRoute(i, meters)
            STREET -> alongStreet(i, meters)
            else -> {
                course[i] += 0.15 * sqrt(seconds) * random.nextGaussian()
                x[i] += meters * sin(course[i])
                y[i] += meters * cos(course[i])
                if (random.nextDouble() < BACK_TO_STREET * seconds) rejoin(i, REACH)
            }
        }
    }

    private fun turnRound(i: Int) {
        if (kind[i] == STREET) {
            forward[i] = !forward[i]
        } else {
            place(i)
            kind[i] = FREE
            course[i] += PI
            if (graph != null) rejoin(i, SAME_STREET)
        }
    }

    private fun alongRoute(i: Int, meters: Double) {
        val goal = min(pos[i] + meters, route.totalMeters)
        var k = route.segmentAt(pos[i]) + 1
        while (k < route.size - 1 && route.alongOfIndex(k) <= goal) {
            if (route.alongOfIndex(k) > pos[i] && random.nextDouble() > FOLLOWS) {
                val node = vertexNode[k]
                val next = if (node >= 0) otherStreet(node, route.bearingAt(route.alongOfIndex(k) - 0.5), route.bearingAt(route.alongOfIndex(k) + 0.5)) else -1
                if (next >= 0) {
                    val rest = goal - route.alongOfIndex(k)
                    enter(i, next, node)
                    alongStreet(i, rest)
                    return
                }
            }
            k++
        }
        pos[i] = goal
    }

    private fun enter(i: Int, s: Int, node: Int) {
        val ahead = graph!!.from[s] == node
        toStreet(i, s, if (ahead) 0.0 else lengthOf(s), ahead)
    }

    /** A street that leaves [node] other than the one we come from and the one the route takes; -1 if there is none. */
    private fun otherStreet(node: Int, comingBearing: Float, routeBearing: Float): Int {
        val g = graph!!
        var found = -1
        var count = 0
        for (s in g.at[node]) {
            val out = bearingFrom(s, node)
            if (angle(out, routeBearing.toDouble()) < 5 || angle(out, comingBearing + 180.0) < 5) continue
            if (random.nextInt(++count) == 0) found = s
        }
        return found
    }

    private fun bearingFrom(s: Int, node: Int): Double {
        val g = graph!!
        val o = if (g.from[s] == node) g.to[s] else g.from[s]
        return Math.toDegrees(atan2((g.lon[o] - g.lon[node]) * kx, (g.lat[o] - g.lat[node]) * METERS_PER_DEGREE))
    }

    private fun angle(a: Double, b: Double) = abs(((a - b) % 360 + 540) % 360 - 180)

    private fun alongStreet(i: Int, meters: Double) {
        val g = graph!!
        var left = meters
        repeat(20) {
            val s = piece[i]
            val room = if (forward[i]) lengthOf(s) - pos[i] else pos[i]
            if (left < room) {
                pos[i] += if (forward[i]) left else -left
                return
            }
            left -= room
            val node = if (forward[i]) g.to[s] else g.from[s]
            var found = -1
            var count = 0
            for (n in g.at[node]) if (n != s && random.nextInt(++count) == 0) found = n
            if (found < 0) forward[i] = !forward[i] else enter(i, found, node)
            if (found >= 0) onRouteAgain(i, found, node)
        }
    }

    /** A guess that enters a piece the route takes, in its direction, is on the route again. */
    private fun onRouteAgain(i: Int, s: Int, node: Int) {
        for (k in 0 until route.size - 1) {
            if (vertexNode[k] == node && angle(bearingFrom(s, node), route.bearingAt(route.alongOfIndex(k) + 0.5).toDouble()) < 5) {
                kind[i] = ROUTE
                pos[i] = route.alongOfIndex(k)
                return
            }
        }
    }

    /** From open ground to the street or the route next to it, if any. */
    private fun rejoin(i: Int, reach: Double) {
        val near = nearPieces(x[i], y[i], reach)
        if (near.isNotEmpty()) {
            val s = near[random.nextInt(near.size)]
            val g = graph!!
            val a = g.from[s]
            val b = g.to[s]
            val ax = ex(g.lon[a])
            val ay = ny(g.lat[a])
            val ux = ex(g.lon[b]) - ax
            val uy = ny(g.lat[b]) - ay
            val len = hypot(ux, uy)
            val t = ((x[i] - ax) * ux + (y[i] - ay) * uy) / len
            toStreet(i, s, t.coerceIn(0.0, len), sin(course[i]) * ux + cos(course[i]) * uy >= 0)
            return
        }
        val m = RouteMatch()
        route.search(lat0 + y[i] / METERS_PER_DEGREE, lon0 + x[i] / kx, 0.0, route.totalMeters, Math.toDegrees(course[i]).let { (it % 360 + 360) % 360 }, REACH, m)
        if (m.distance < REACH && angle(Math.toDegrees(course[i]), route.bearingAt(m.along).toDouble()) < 60) {
            kind[i] = ROUTE
            pos[i] = m.along
        }
    }

    private fun nearPieces(px: Double, py: Double, radius: Double): List<Int> {
        val g = graph ?: return emptyList()
        val found = ArrayList<Int>()
        for (s in 0 until g.size) {
            val ax = ex(g.lon[g.from[s]])
            val ay = ny(g.lat[g.from[s]])
            val ux = ex(g.lon[g.to[s]]) - ax
            val uy = ny(g.lat[g.to[s]]) - ay
            val t = (((px - ax) * ux + (py - ay) * uy) / (ux * ux + uy * uy)).coerceIn(0.0, 1.0)
            if (hypot(px - ax - t * ux, py - ay - t * uy) <= radius) found += s
        }
        return found
    }

    /** The place of the likelier case (on the route or not): the guess with most weight within [CLUSTER] metres, averaged. */
    private fun summary(): Whereabouts {
        var on = 0.0
        for (i in 0 until COUNT) if (kind[i] == ROUTE) on += weight[i]
        // The other case has to be clearly better before the arrow changes over.
        val route = if (shownOnRoute) on >= 0.35 else on > 0.65
        shownOnRoute = route
        var best = -1
        var bestWeight = -1.0
        for (n in 0 until 40) {
            var u = random.nextDouble() * (if (route) on else 1 - on)
            var pick = -1
            for (i in 0 until COUNT) if ((kind[i] == ROUTE) == route) {
                pick = i
                u -= weight[i]
                if (u <= 0) break
            }
            if (pick < 0) continue
            var w = 0.0
            for (i in 0 until COUNT) if ((kind[i] == ROUTE) == route && hypot(x[i] - x[pick], y[i] - y[pick]) < CLUSTER) w += weight[i]
            if (w > bestWeight) {
                bestWeight = w
                best = pick
            }
        }
        if (best < 0) return Whereabouts(on, route, LatLon(lat0 + y[0] / METERS_PER_DEGREE, lon0 + x[0] / kx), Double.NaN, 0.0, CLUSTER)
        var sx = 0.0
        var sy = 0.0
        var sAlong = 0.0
        var sin = 0.0
        var cos = 0.0
        var spread = 0.0
        for (i in 0 until COUNT) if ((kind[i] == ROUTE) == route && hypot(x[i] - x[best], y[i] - y[best]) < CLUSTER) {
            sx += weight[i] * x[i]
            sy += weight[i] * y[i]
            sAlong += weight[i] * pos[i]
            sin += weight[i] * sin(course[i])
            cos += weight[i] * cos(course[i])
        }
        for (i in 0 until COUNT) spread += weight[i] * hypot(x[i] - sx / bestWeight, y[i] - sy / bestWeight)
        val p = if (route) this.route.pointAt(sAlong / bestWeight) else LatLon(lat0 + sy / bestWeight / METERS_PER_DEGREE, lon0 + sx / bestWeight / kx)
        return Whereabouts(on, route, p, if (route) sAlong / bestWeight else Double.NaN, (Math.toDegrees(atan2(sin, cos)) + 360) % 360, spread)
    }

    private fun resample() {
        val pick = IntArray(COUNT)
        var c = weight[0]
        var j = 0
        val u0 = random.nextDouble() / COUNT
        for (i in 0 until COUNT) {
            val u = u0 + i.toDouble() / COUNT
            while (u > c && j < COUNT - 1) c += weight[++j]
            pick[i] = j
        }
        kind = IntArray(COUNT) { kind[pick[it]] }
        pos = pick(pos, pick)
        piece = IntArray(COUNT) { piece[pick[it]] }
        forward = BooleanArray(COUNT) { forward[pick[it]] }
        x = pick(x, pick)
        y = pick(y, pick)
        course = pick(course, pick)
        pace = pick(pace, pick)
        errX = pick(errX, pick)
        errY = pick(errY, pick)
        errVar = pick(errVar, pick)
        weight.fill(1.0 / COUNT)
    }

    private fun pick(from: DoubleArray, index: IntArray) = DoubleArray(COUNT) { from[index[it]] }

    private companion object {
        const val ROUTE = 0
        const val STREET = 1
        const val FREE = 2
        const val COUNT = 600
        const val METERS_PER_DEGREE = 111_194.9266

        // The GPS between buildings
        const val MEMORY_SECONDS = 25.0
        const val CLAIM_FACTOR = 1.3
        const val MIN_SIGMA = 5.0
        const val FIX_NOISE = 3.0

        // People on foot
        const val PACE_ERROR = 0.2
        const val PACE_NOISE = 0.05
        const val FOLLOWS = 0.9
        const val TURN_ROUND = 0.002
        const val LEAVE_STREETS = 0.001
        const val LEAVE_UNKNOWN = 0.003
        const val BACK_TO_STREET = 0.05
        const val REACH = 12.0
        const val CLUSTER = 20.0
        const val SAME_STREET = 4.0
        const val NEW_ROUTE_METERS = 100.0
    }
}
