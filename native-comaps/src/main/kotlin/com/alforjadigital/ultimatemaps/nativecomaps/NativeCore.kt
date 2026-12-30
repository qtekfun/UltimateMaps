package com.alforjadigital.ultimatemaps.nativecomaps

/**
 * Raw JNI bridge to `libumcomaps.so` (CoMaps core without rendering). Process singleton:
 * CoMaps has global state. The types are flat on purpose (see [NativeBridge]).
 */
internal class NativeCore : NativeBridge {
    external fun nativeInit(apk: String, writableDir: String, tmpDir: String, locale: String): String
    external fun nativeRefreshMaps(): Int
    external fun nativeTrimCaches()

    /** Isolated core process only: native crashes end the process quietly and append a note to [path] (`um_crash.hpp`). */
    external fun nativeInstallCrashNote(path: String)
    external fun nativeSearch(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String, categorial: Boolean,
    ): Array<String>

    external fun nativeRoute(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): DoubleArray

    /** `Object[3]`: `{ DoubleArray ruta, DoubleArray guiado, Array<String> nombres }` (ver [RawGuidedRoute]). */
    external fun nativeRouteGuidance(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): Array<Any?>

    external fun nativeStreets(lat: Double, lon: Double, radiusMeters: Double): DoubleArray

    override fun streets(lat: Double, lon: Double, radiusMeters: Double): DoubleArray = nativeStreets(lat, lon, radiusMeters)

    override fun init(apk: String, writableDir: String, tmpDir: String, locale: String): String =
        nativeInit(apk, writableDir, tmpDir, locale)

    override fun refreshMaps(): Int = nativeRefreshMaps()
    override fun trimCaches() = nativeTrimCaches()

    override fun installCrashNote(path: String) {
        try {
            nativeInstallCrashNote(path)
        } catch (_: UnsatisfiedLinkError) {
            // An older library without the function: the system's own crash handling stays in place.
        }
    }

    override fun search(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String> = nativeSearch(query, hasPos, lat, lon, limit, timeoutMs, locale, false)

    override fun searchCategory(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String> = nativeSearch(query, hasPos, lat, lon, limit, timeoutMs, locale, true)

    override fun route(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): DoubleArray =
        nativeRoute(profile, points, avoidFlags, timeoutSec, slowRoads, bearing)

    override fun routeGuidance(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): RawGuidedRoute {
        val r = nativeRouteGuidance(profile, points, avoidFlags, timeoutSec, slowRoads, bearing)
        require(r.size == 3) { "malformed guided route response: ${r.size} elements" }
        val rawNames = r[2] as? Array<*> ?: throw IllegalArgumentException("names is not Array<String>")
        return RawGuidedRoute(
            route = r[0] as? DoubleArray ?: throw IllegalArgumentException("route is not a DoubleArray"),
            guidance = r[1] as? DoubleArray ?: throw IllegalArgumentException("guidance is not a DoubleArray"),
            names = Array(rawNames.size) { rawNames[it] as? String ?: "" },
        )
    }

    companion object {
        init {
            System.loadLibrary("umcomaps")
        }
    }
}

/** Contract of the native bridge; allows testing the facade on the JVM with a fake. */
internal interface NativeBridge {
    /** Returns "" if all is well, or the error message. */
    fun init(apk: String, writableDir: String, tmpDir: String, locale: String): String
    fun refreshMaps(): Int

    /** Frees the memory kept between routes; nothing to do for a fake. */
    fun trimCaches() = Unit

    /** See [NativeCore.installCrashNote]; nothing to do for a fake. */
    fun installCrashNote(path: String) = Unit

    /** The ways for walkers around a point: per way its number of points, then lat, lon of each. A fake has none. */
    fun streets(lat: Double, lon: Double, radiusMeters: Double): DoubleArray = DoubleArray(0)

    /** 5 strings per result: name, address, category, lat, lon. */
    fun search(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String>

    /** Same as [search] but a pure category request (the query is a category name). Default: a plain search. */
    fun searchCategory(
        query: String, hasPos: Boolean, lat: Double, lon: Double, limit: Int, timeoutMs: Int, locale: String,
    ): Array<String> = search(query, hasPos, lat, lon, limit, timeoutMs, locale)

    /** [bearing]: degrees from north, NaN when unknown. Returns `[code, distanciaM, duracionS, lat0, lon0, ...]`. */
    fun route(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): DoubleArray

    /** Same as [route] but with the guidance (maneuvers and limits). The extra computation only happens in this call. */
    fun routeGuidance(profile: Int, points: DoubleArray, avoidFlags: Int, timeoutSec: Int, slowRoads: DoubleArray, bearing: Double): RawGuidedRoute
}

/** Route in the format of [NativeBridge.route] + guidance in that of [GuidanceWire] + street name table. */
internal class RawGuidedRoute(val route: DoubleArray, val guidance: DoubleArray, val names: Array<String>)
