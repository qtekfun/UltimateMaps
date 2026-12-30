package com.alforjadigital.ultimatemaps.search

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.search.PlaceLanguagePref
import com.alforjadigital.ultimatemaps.core.search.PlaceLanguageStore
import com.alforjadigital.ultimatemaps.core.search.SearchEngine
import com.alforjadigital.ultimatemaps.core.search.SearchResult
import com.alforjadigital.ultimatemaps.nativecomaps.CoreHandle
import com.alforjadigital.ultimatemaps.nativecomaps.DetailedRoutingEngine
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.assertEquals

class MemoryPlaceLanguageStore(override var preference: PlaceLanguagePref = PlaceLanguagePref.AUTO) : PlaceLanguageStore

/** Records the locale string of every engine it hands out and answers with a result named after it. */
private class RecordingCore : CoreHandle {
    val locales = mutableListOf<String>()

    override fun init(apkPath: String, mapsDir: String, tmpDir: String, locale: String) = Unit
    override fun refreshMaps(): Int = 0
    override fun routingEngine(timeoutSec: Int, withGuidance: Boolean): DetailedRoutingEngine = error("not used")

    override fun searchEngine(locale: String, timeoutMs: Int): SearchEngine {
        locales += locale
        return object : SearchEngine {
            override fun search(query: String, near: LatLon?, limit: Int) = listOf(SearchResult("$query@$locale", LatLon(0.0, 0.0)))
            override fun searchCategory(categoryName: String, near: LatLon?, limit: Int) =
                listOf(SearchResult("category:$categoryName@$locale", LatLon(0.0, 0.0)))
            override fun close() = Unit
        }
    }
}

class PlaceLocaleSearchEngineTest {
    private val spanish = Locale.forLanguageTag("es-ES")

    @Test fun everySearchReadsTheCurrentChoice() {
        val store = MemoryPlaceLanguageStore()
        val core = RecordingCore()
        val engine = PlaceLocaleSearchEngine(core) { currentCoreLocale(store, spanish) }

        assertEquals("farmacia@es", engine.search("farmacia").single().name)
        store.preference = PlaceLanguagePref.LOCAL
        assertEquals("Lleida@es;local", engine.search("Lleida").single().name)
        store.preference = PlaceLanguagePref.EN
        assertEquals("category:pharmacy@en", engine.searchCategory("pharmacy").single().name)
        assertEquals(listOf("es", "es;local", "en"), core.locales)
    }
}

/** Answers like the real engine for "paseo prado": the street the user meant comes after other streets. */
private class AsksCore : CoreHandle {
    val asked = mutableListOf<Pair<String, Int>>()

    override fun init(apkPath: String, mapsDir: String, tmpDir: String, locale: String) = Unit
    override fun refreshMaps(): Int = 0
    override fun routingEngine(timeoutSec: Int, withGuidance: Boolean): DetailedRoutingEngine = error("not used")

    override fun searchEngine(locale: String, timeoutMs: Int): SearchEngine = object : SearchEngine {
        override fun search(query: String, near: LatLon?, limit: Int): List<SearchResult> {
            asked += query to limit
            return listOf("Paseo de los Pinos", "Paseo del Prado", "Paseo Prado Alto").map { SearchResult(it, LatLon(0.0, 0.0)) }.take(limit)
        }
        override fun close() = Unit
    }
}

class LinkingWordsSearchTest {
    private fun engine(core: CoreHandle) = PlaceLocaleSearchEngine(core) { "es" }

    @Test fun aTextWithLinkingWordsIsAskedWithoutThemAndPutInTheOrderOfThePhrase() {
        val core = AsksCore()
        val found = engine(core).search("paseo del prado", null, 2)
        assertEquals(listOf("paseo prado" to 2), core.asked)
        assertEquals(listOf("Paseo del Prado", "Paseo de los Pinos"), found.map { it.name })
    }

    @Test fun aTextWithoutLinkingWordsGoesAsTyped() {
        val core = AsksCore()
        val found = engine(core).search("paseo prado", null, 20)
        assertEquals(listOf("paseo prado" to 20), core.asked)
        assertEquals(3, found.size)
    }

    @Test fun theLimitIsPassedOn() {
        val core = AsksCore()
        engine(core).search("paseo del prado", null, 60)
        assertEquals(60, core.asked.single().second)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsPlaceLanguageStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun defaultsToAutoAndRemembersTheChoice() {
        assertEquals(PlaceLanguagePref.AUTO, PrefsPlaceLanguageStore(context).preference)
        PrefsPlaceLanguageStore(context).preference = PlaceLanguagePref.LOCAL
        assertEquals(PlaceLanguagePref.LOCAL, PrefsPlaceLanguageStore(context).preference)
    }

    @Test fun aDamagedValueReadsAsAuto() {
        context.getSharedPreferences(PrefsPlaceLanguageStore.PREFS, Context.MODE_PRIVATE).edit()
            .putString(PrefsPlaceLanguageStore.KEY_PREFERENCE, "klingon").commit()
        assertEquals(PlaceLanguagePref.AUTO, PrefsPlaceLanguageStore(context).preference)
    }
}
