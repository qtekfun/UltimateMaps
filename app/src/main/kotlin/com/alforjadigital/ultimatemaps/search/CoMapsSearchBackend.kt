package com.alforjadigital.ultimatemaps.search

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.alforjadigital.ultimatemaps.core.search.PlaceLanguageStore
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.nativecomaps.CoMapsCore
import com.alforjadigital.ultimatemaps.nativecomaps.CoreHandle
import com.alforjadigital.ultimatemaps.nativecomaps.isolation.BinderCoreTransport
import com.alforjadigital.ultimatemaps.nativecomaps.isolation.IsolatedCore
import com.alforjadigital.ultimatemaps.regions.CoreLinks

/**
 * The production [SearchBackend]. The native core runs in its own process (`:core`) behind [IsolatedCore], so a
 * native abort cannot take the app (or a navigation in progress) down; it is started lazily on the first search.
 * Setting the preference [PREF_ISOLATED] to false (a safety valve while the isolation is still untested on a
 * device) falls back to the old in-process core.
 */
class CoMapsSearchBackend(
    private val context: Context,
    private val placeLanguage: PlaceLanguageStore = PrefsPlaceLanguageStore(context),
) : SearchBackend {
    private var engine: SearchEngine? = null

    @Synchronized
    override fun open(maps: CoreMaps): SearchEngine {
        val core = prepareCore(context, maps)
        return engine ?: run {
            val plain = PlaceLocaleSearchEngine(core) { currentCoreLocale(placeLanguage) }
            val shops = (context.applicationContext as? com.alforjadigital.ultimatemaps.MapasApp)?.shopHours
            (if (shops == null) plain else com.alforjadigital.ultimatemaps.shops.ShopHoursSearchEngine(plain, shops)).also { engine = it }
        }
    }

    companion object {
        const val PREFS = "core"
        const val PREF_ISOLATED = "isolated"

        @Volatile private var core: CoreHandle? = null

        /** One handle per process: the isolated client by default, the in-process core when the valve is off. */
        @Synchronized
        private fun handle(app: Context): CoreHandle = core ?: run {
            val isolated = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_ISOLATED, true)
            val notes = com.alforjadigital.ultimatemaps.diagnostics.Diagnostics.notes(app)
            (if (isolated) IsolatedCore(BinderCoreTransport(app), onEvent = { notes.note("core", it) }) else CoMapsCore()).also { core = it }
        }

        private val refreshGate = MapsRefreshGate()

        /**
         * Starts the process-wide core if needed and re-scans [maps] when they changed since the last scan; shared by search and
         * routing (every reroute and guided launch comes through here, and a scan also empties the core's caches).
         */
        fun prepareCore(context: Context, maps: CoreMaps): CoreHandle {
            val app = context.applicationContext
            val core = handle(app)
            // With the isolated core these do not start the process by themselves: it starts on the first real call.
            core.init(
                app.applicationInfo.sourceDir, maps.mapsDir.absolutePath, app.cacheDir.absolutePath,
                currentCoreLocale(PrefsPlaceLanguageStore(app)),
            )
            CoreLinks.coreLoaded = true // from now on a deleted region needs an app restart (see CoreLinks)
            // Also picks up regions installed after the first start. An isolated core that restarts repeats the last scan itself.
            refreshGate.refreshIfChanged(MapsRefreshGate.fingerprint(maps.mapsDir)) { core.refreshMaps() }
            return core
        }
    }
}

/** Latency goes to logcat under UMSEARCH: counts and milliseconds only (no query text, no positions). */
object LogcatSearchLog : SearchLog {
    private const val TAG = "UMSEARCH"

    override fun engineReady(millis: Long, regionCount: Int) {
        Log.i(TAG, "engine_ready_ms=$millis regions=$regionCount")
    }

    override fun searched(queryLength: Int, results: Int, millis: Long, firstSinceReady: Boolean) {
        Log.i(TAG, "search qlen=$queryLength results=$results ms=$millis first=$firstSinceReady")
    }

    override fun failed(kind: String) {
        Log.w(TAG, "search_failed kind=$kind")
    }
}

/** Monotonic milliseconds for the latency measurements. */
fun elapsedMillis(): Long = SystemClock.elapsedRealtime()
