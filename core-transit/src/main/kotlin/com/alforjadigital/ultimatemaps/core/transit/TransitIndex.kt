package com.alforjadigital.ultimatemaps.core.transit

/** Provenance of one merged feed. Kept in the index to honour the attribution / update-date terms. */
data class FeedSource(
    val label: String,
    val version: String,
    /** Epoch days; Int.MIN_VALUE / Int.MAX_VALUE when the feed does not declare it. */
    val calendarStartDay: Int,
    val calendarEndDay: Int,
    val attribution: String,
    /** True when the calendar range was ignored at build time (expired feed, spike shortcut). */
    val calendarRangeIgnored: Boolean,
    /**
     * True when the build projected an expired calendar forward (see [projectCalendar]): the times are those of an old
     * timetable repeated week after week, so the app must say so.
     */
    val calendarProjected: Boolean = false,
)

/**
 * Days on which the whole index can be trusted: the intersection of the calendar ranges of its feeds (epoch days,
 * both ends inclusive). [unverifiedFeeds] counts feeds whose range was ignored at build time; they add no bound.
 */
data class TransitValidity(val firstDay: Int, val lastDay: Int, val unverifiedFeeds: Int) {
    operator fun contains(day: Int): Boolean = day in firstDay..lastDay
}

/**
 * Immutable, planner-ready transit timetable (RAPTOR layout).
 *
 * A *pattern* is the set of trips of one line that serve the same ordered list of stops. Trips of a pattern are
 * stored back to back, sorted by departure from the first stop, in two flat arrays ([arrivals], [departures]) so a
 * scan touches contiguous memory and allocates nothing. Trip `t` (0-based inside pattern `p`) stop `i` lives at
 * `patternTimeBase[p] + t * patternStopCount(p) + i`.
 *
 * Times are seconds since midnight of the service day and may exceed 86400 (trips running past midnight).
 *
 * Each pattern lists its scheduled trips first (sorted by first departure, binary-searchable) and then its
 * frequency-based trips (`frequencies.txt` windows kept as they are, never expanded into explicit trips):
 * such a trip stores the times of its first run and repeats it [tripRuns] times every [tripHeadway] seconds.
 */
class TransitIndex(
    val sources: List<FeedSource>,
    // stops (coordinates in micro-degrees)
    val stopLat: IntArray,
    val stopLon: IntArray,
    val stopName: Array<String>,
    /** Parent-station group id (stops sharing a value are the same station), or -1. */
    val stopGroup: IntArray,
    // lines
    val lineShortName: Array<String>,
    val lineLongName: Array<String>,
    /** 0xRRGGBB or -1. */
    val lineColor: IntArray,
    val lineTextColor: IntArray,
    /** GTFS route_type (0 tram, 1 metro, 2 rail, 3 bus ...). */
    val lineType: IntArray,
    // services
    val serviceMask: IntArray,
    val serviceStart: IntArray,
    val serviceEnd: IntArray,
    val serviceAdded: Array<IntArray>,
    val serviceRemoved: Array<IntArray>,
    // patterns
    val patternLine: IntArray,
    val patternStopOffset: IntArray,
    val patternStops: IntArray,
    val patternTripOffset: IntArray,
    val patternTimeBase: IntArray,
    /** Index (absolute trip number) of the first frequency-based trip of each pattern; scheduled trips come first. */
    val patternFreqStart: IntArray,
    val tripService: IntArray,
    /** 0 for a scheduled trip; for a frequency trip the headway in seconds between consecutive runs. */
    val tripHeadway: IntArray,
    /** Number of runs of the trip (1 for scheduled trips): run k leaves `k * headway` after the stored times. */
    val tripRuns: IntArray,
    val tripHeadsign: IntArray,
    val headsigns: Array<String>,
    val arrivals: IntArray,
    val departures: IntArray,
    // GTFS transfers (stop pairs)
    val transferFrom: IntArray,
    val transferTo: IntArray,
    val transferType: IntArray,
    val transferMinSec: IntArray,
    /**
     * Feed stop id of each stop, or "" (not kept). Only feeds built with [FeedOptions.keepIds] keep them (Renfe Cercanias),
     * so that a real-time feed can be matched to the index. Null in indexes built before this existed.
     */
    val stopExtId: Array<String>? = null,
    /** Feed trip id of each trip (absolute trip number), or "". Same rules as [stopExtId]. */
    val tripExtId: Array<String>? = null,
    /**
     * Line geometry (null in indexes built before shapes were carried, or without any): the polyline of pattern `p` is the
     * vertices [patternShapeOffset]`[p]` until `[p + 1]` of [shapeLat]/[shapeLon] (micro-degrees); stop `i` of the pattern is at
     * vertex [patternStopVertex]`[patternStopOffset[p] + i]` (relative to the pattern's first vertex); [patternHopOnShape] says
     * whether the hop from that stop to the next follows the feed's shape (else it is the chord). A pattern with no polyline
     * has an empty vertex range.
     */
    val shapeLat: IntArray? = null,
    val shapeLon: IntArray? = null,
    val patternShapeOffset: IntArray? = null,
    val patternStopVertex: IntArray? = null,
    val patternHopOnShape: BooleanArray? = null,
) {
    val stopCount: Int get() = stopLat.size
    val patternCount: Int get() = patternLine.size
    val tripCount: Int get() = tripService.size
    val stopTimeCount: Int get() = arrivals.size
    val lineCount: Int get() = lineShortName.size

    /** Modes of the lines that have at least one pattern: what a mode filter can act on in this index. */
    val availableModes: Set<TransitMode> by lazy {
        patternLine.map { TransitMode.ofRouteType(lineType[it]) }.toSet()
    }

    /** True when pattern [p] has a polyline. */
    fun hasShape(p: Int): Boolean {
        val off = patternShapeOffset ?: return false
        return off[p + 1] - off[p] >= 2
    }

    /** How many patterns carry a polyline. */
    val shapedPatternCount: Int by lazy { (0 until patternCount).count { hasShape(it) } }

    fun patternStopCount(p: Int): Int = patternStopOffset[p + 1] - patternStopOffset[p]
    fun patternTrips(p: Int): Int = patternTripOffset[p + 1] - patternTripOffset[p]

    /** Whether service [s] runs on epoch day [day]. */
    fun serviceActive(s: Int, day: Int): Boolean {
        if (serviceRemoved[s].binarySearch(day) >= 0) return false
        if (serviceAdded[s].binarySearch(day) >= 0) return true
        if (day < serviceStart[s] || day > serviceEnd[s]) return false
        return (serviceMask[s] shr Math.floorMod(day + 3, 7)) and 1 != 0
    }

    /**
     * The calendar window every verified feed covers, or null when no feed declares one. A feed that was built with
     * its calendar range ignored contributes nothing here (see [FeedSource.calendarRangeIgnored]).
     */
    fun validity(): TransitValidity? {
        var from = Int.MIN_VALUE
        var to = Int.MAX_VALUE
        var unverified = 0
        for (s in sources) {
            if (s.calendarRangeIgnored) {
                unverified++
                continue
            }
            if (s.calendarStartDay != Int.MIN_VALUE) from = maxOf(from, s.calendarStartDay)
            if (s.calendarEndDay != Int.MAX_VALUE) to = minOf(to, s.calendarEndDay)
        }
        if (from == Int.MIN_VALUE && to == Int.MAX_VALUE) return null
        return TransitValidity(from, to, unverified)
    }

    fun describe(): String =
        "stops=$stopCount lines=$lineCount patterns=$patternCount trips=$tripCount stopTimes=$stopTimeCount"
}
