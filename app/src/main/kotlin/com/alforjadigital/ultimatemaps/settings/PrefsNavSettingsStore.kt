package com.alforjadigital.ultimatemaps.settings

import android.content.Context
import android.content.SharedPreferences
import com.alforjadigital.ultimatemaps.core.voice.NavSettings
import com.alforjadigital.ultimatemaps.core.voice.NavSettingsStore
import com.alforjadigital.ultimatemaps.settings.backup.SettingsReloadable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * [NavSettingsStore] over SharedPreferences (`mapas_nav`). Every value is normalized on the way in and out, and an
 * unknown or damaged value falls back to its default, so a hand-edited file cannot break navigation. Voice on,
 * metric/imperial by region, nothing avoided by default.
 */
class PrefsNavSettingsStore(private val prefs: SharedPreferences) : NavSettingsStore, SettingsReloadable {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    private val state = MutableStateFlow(read())
    override val settings: StateFlow<NavSettings> = state

    /** Re-reads the file (after a settings restore wrote to it behind this store's back). */
    @Synchronized
    override fun reload() {
        state.value = read()
    }

    @Synchronized
    override fun update(transform: (NavSettings) -> NavSettings) {
        val next = transform(state.value).normalized()
        if (next == state.value) return
        prefs.edit()
            .putBoolean(KEY_VOICE, next.voiceEnabled)
            .putBoolean(KEY_IMPORTANT, next.importantOnly)
            .putInt(KEY_VOLUME, next.volumePercent)
            .putString(KEY_UNITS, next.units.name)
            .putString(KEY_LANGUAGE, next.voiceLanguage.name)
            .putBoolean(KEY_AVOID_MOTORWAYS, next.avoidMotorways)
            .putBoolean(KEY_AVOID_TOLLS, next.avoidTolls)
            .putBoolean(KEY_AVOID_FERRIES, next.avoidFerries)
            .putBoolean(KEY_AVOID_UNPAVED, next.avoidUnpaved)
            .putString(KEY_BIKE_CYCLEWAYS, next.bikeCycleways.name)
            .putBoolean(KEY_VIEW_3D, next.view3d)
            .putBoolean(KEY_BUILDINGS_3D, next.buildings3d)
            .putBoolean(KEY_LIVE_UPDATE_CHIP, next.liveUpdateChip)
            .putBoolean(KEY_MOTION_TUNNELS, next.motionSensorsInTunnels)
            .putBoolean(KEY_HIDE_STATUS_BAR, next.hideStatusBar)
            .putBoolean(KEY_RECORD_TRIPS, next.recordTrips)
            .putString(KEY_VOICE_ENGINE, next.voiceEngine)
            .putBoolean(KEY_COMPASS_ARROW, next.compassArrow)
            .putInt(KEY_FRAME_RATE, next.frameRate)
            .putInt(KEY_CRUISE_FRAME_RATE, next.cruiseFrameRate)
            .apply()
        state.value = next
    }

    private fun read(): NavSettings {
        val d = NavSettings()
        return NavSettings(
            voiceEnabled = bool(KEY_VOICE, d.voiceEnabled),
            importantOnly = bool(KEY_IMPORTANT, d.importantOnly),
            volumePercent = runCatching { prefs.getInt(KEY_VOLUME, d.volumePercent) }.getOrDefault(d.volumePercent),
            units = enumValue(KEY_UNITS, d.units),
            voiceLanguage = enumValue(KEY_LANGUAGE, d.voiceLanguage),
            avoidMotorways = bool(KEY_AVOID_MOTORWAYS, d.avoidMotorways),
            avoidTolls = bool(KEY_AVOID_TOLLS, d.avoidTolls),
            avoidFerries = bool(KEY_AVOID_FERRIES, d.avoidFerries),
            avoidUnpaved = bool(KEY_AVOID_UNPAVED, d.avoidUnpaved),
            bikeCycleways = enumValue(KEY_BIKE_CYCLEWAYS, d.bikeCycleways),
            view3d = bool(KEY_VIEW_3D, d.view3d),
            buildings3d = bool(KEY_BUILDINGS_3D, d.buildings3d),
            liveUpdateChip = bool(KEY_LIVE_UPDATE_CHIP, d.liveUpdateChip),
            motionSensorsInTunnels = bool(KEY_MOTION_TUNNELS, d.motionSensorsInTunnels),
            hideStatusBar = bool(KEY_HIDE_STATUS_BAR, d.hideStatusBar),
            recordTrips = bool(KEY_RECORD_TRIPS, d.recordTrips),
            voiceEngine = runCatching { prefs.getString(KEY_VOICE_ENGINE, "") }.getOrNull().orEmpty(),
            compassArrow = bool(KEY_COMPASS_ARROW, d.compassArrow),
            frameRate = runCatching { prefs.getInt(KEY_FRAME_RATE, d.frameRate) }.getOrDefault(d.frameRate),
            cruiseFrameRate = runCatching { prefs.getInt(KEY_CRUISE_FRAME_RATE, d.cruiseFrameRate) }.getOrDefault(d.cruiseFrameRate),
        ).normalized()
    }

    private fun bool(key: String, default: Boolean) = runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)

    private inline fun <reified E : Enum<E>> enumValue(key: String, default: E): E =
        runCatching { prefs.getString(key, null) }.getOrNull()?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    companion object {
        const val PREFS = "mapas_nav"
        const val KEY_VOICE = "voice_enabled"
        const val KEY_IMPORTANT = "voice_important_only"
        const val KEY_VOLUME = "voice_volume"
        const val KEY_UNITS = "units"
        const val KEY_LANGUAGE = "voice_language"

        /** Device-specific (an installed package), so it is not part of the settings backup. */
        const val KEY_VOICE_ENGINE = "voice_engine"
        const val KEY_COMPASS_ARROW = "compass_arrow"
        const val KEY_FRAME_RATE = "frame_rate"
        const val KEY_CRUISE_FRAME_RATE = "cruise_frame_rate"
        const val KEY_AVOID_MOTORWAYS = "avoid_motorways"
        const val KEY_AVOID_TOLLS = "avoid_tolls"
        const val KEY_AVOID_FERRIES = "avoid_ferries"
        const val KEY_AVOID_UNPAVED = "avoid_unpaved"
        const val KEY_BIKE_CYCLEWAYS = "bike_cycleways"
        const val KEY_VIEW_3D = "view_3d"
        const val KEY_BUILDINGS_3D = "buildings_3d"
        const val KEY_LIVE_UPDATE_CHIP = "live_update_chip"
        const val KEY_MOTION_TUNNELS = "motion_sensors_tunnels"
        const val KEY_HIDE_STATUS_BAR = "hide_status_bar"
        const val KEY_RECORD_TRIPS = "record_trips"
    }
}
