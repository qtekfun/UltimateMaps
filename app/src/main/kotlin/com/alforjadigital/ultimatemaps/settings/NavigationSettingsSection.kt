package com.alforjadigital.ultimatemaps.settings

import com.alforjadigital.ultimatemaps.voice.voiceLanguagePrefLabel
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.core.routing.BikeCycleways
import com.alforjadigital.ultimatemaps.core.voice.InstructionText
import com.alforjadigital.ultimatemaps.core.voice.NavSettings
import com.alforjadigital.ultimatemaps.core.voice.NavSettingsStore
import com.alforjadigital.ultimatemaps.core.voice.UnitsPref
import com.alforjadigital.ultimatemaps.core.voice.Utterance
import com.alforjadigital.ultimatemaps.core.voice.VoiceGuide
import com.alforjadigital.ultimatemaps.core.voice.VoiceLanguagePref
import com.alforjadigital.ultimatemaps.core.voice.VoicePriority
import com.alforjadigital.ultimatemaps.core.voice.VoiceStatus
import com.alforjadigital.ultimatemaps.route.BikeCyclewaysText
import com.alforjadigital.ultimatemaps.ui.theme.Mapas
import com.alforjadigital.ultimatemaps.voice.VoiceProblemNotice
import java.util.Locale

/** What the Navigation section reads and changes: the persistent settings and the voice (for "Test voice"). */
class NavigationSettingsEnv(
    val store: NavSettingsStore,
    val guide: VoiceGuide,
    val locale: () -> Locale = Locale::getDefault,
    /** Live Update chips exist from Android 16 (API 36); below it the switch is hidden. */
    val liveUpdateAvailable: Boolean = android.os.Build.VERSION.SDK_INT >= 36,
    /** How the step-by-step public-transport trip announces itself; null hides the card (tests, no transit). */
    val transitTrip: com.alforjadigital.ultimatemaps.transit.follow.TransitTripSettingsStore? = null,
    /** Opens the system Do Not Disturb settings (no permission needed); a no-op in tests. */
    val openDoNotDisturb: () -> Unit = {},
    /** The installed text-to-speech engines as (package, label); empty hides the card. */
    val voiceEngines: () -> List<Pair<String, String>> = { emptyList() },
    /** Opens the phone's own text-to-speech settings (where the default engine and its voices are chosen and installed). */
    val openTtsSettings: () -> Unit = {},
    /** Saves the recorded trips to a file the user chooses. */
    val saveTrips: () -> Unit = {},
    /** Deletes the recorded trips. */
    val clearTrips: () -> Unit = {},
)

/**
 * Section "Navigation" of the Settings screen: voice on/off, only important prompts, volume, units, voice language,
 * "Test voice" (with the guide to install an engine if there is none), and the route options to avoid by default.
 */
@Composable
fun NavigationSection(env: NavigationSettingsEnv) {
    val s by env.store.settings.collectAsState()
    val status by env.guide.status.collectAsState()
    // Starting the engine here (it is not spoken yet) tells the user about a missing engine before the first trip.
    LaunchedEffect(Unit) { env.guide.prepare(s.voiceLanguage.resolve(env.locale())) }

    SectionTitle(stringResource(R.string.hub_group_voice))
    Card("nav_voice_card") {
        SwitchRow(
            title = stringResource(R.string.nav_voice_title),
            body = stringResource(R.string.nav_voice_body),
            checked = s.voiceEnabled,
            tag = "nav_voice_switch",
            onChange = { on -> env.store.update { it.copy(voiceEnabled = on) } },
        )
        if (s.voiceEnabled) {
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = stringResource(R.string.nav_important_title),
                body = stringResource(R.string.nav_important_body),
                checked = s.importantOnly,
                tag = "nav_important_switch",
                onChange = { on -> env.store.update { it.copy(importantOnly = on) } },
            )
        }
    }
    if (s.voiceEnabled) {
        Spacer(Modifier.height(10.dp))
        Card("nav_volume_card") {
            BasicText(stringResource(R.string.nav_volume_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
            NavSettings.VOLUME_CHOICES.forEach { v ->
                ChoiceRow("$v %", s.volumePercent == v, radio = true, tag = "nav_volume_$v") { env.store.update { it.copy(volumePercent = v) } }
            }
        }
        Spacer(Modifier.height(10.dp))
        Card("nav_language_card") {
            BasicText(stringResource(R.string.nav_language_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
            VoiceLanguagePref.entries.forEach { l ->
                ChoiceRow(voiceLanguagePrefLabel(l), s.voiceLanguage == l, radio = true, tag = "nav_language_${l.name.lowercase()}") {
                    env.store.update { it.copy(voiceLanguage = l) }
                    env.guide.prepare(l.resolve(env.locale())) // checks that this language has a voice
                }
            }
        }
    }
    val engines = env.voiceEngines()
    Spacer(Modifier.height(10.dp))
    Card("nav_engine_card") {
        BasicText(stringResource(R.string.nav_engine_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.nav_engine_note), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        if (engines.size > 1) {
            val choose = { pkg: String ->
                env.store.update { it.copy(voiceEngine = pkg) }
                env.guide.retry(s.voiceLanguage.resolve(env.locale())) // starts the chosen engine and checks the language
            }
            ChoiceRow(stringResource(R.string.nav_engine_default), s.voiceEngine.isEmpty(), radio = true, tag = "nav_engine_default") { choose("") }
            engines.forEach { (pkg, label) ->
                ChoiceRow(label, s.voiceEngine == pkg, radio = true, tag = "nav_engine_$pkg") { choose(pkg) }
            }
        } else {
            // One engine (or none) to choose from: the way out is the phone's own settings, to pick or install another one.
            BasicText(stringResource(R.string.nav_engine_only_one), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel), modifier = Modifier.testTag("nav_engine_only_one"))
        }
        TextButton(stringResource(R.string.nav_engine_system_settings), "nav_engine_system_settings", onClick = env.openTtsSettings)
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_test_card") {
        TextButton(stringResource(R.string.nav_test_voice), "nav_test_voice") { testVoice(env, s) }
        when (status) {
            is VoiceStatus.Ready -> BasicText(
                stringResource(R.string.nav_voice_ready),
                style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel),
                modifier = Modifier.testTag("nav_voice_ready"),
            )
            VoiceStatus.Starting -> BasicText(stringResource(R.string.nav_voice_starting), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
            else -> Unit
        }
        VoiceProblemNotice(status, onRetry = { env.guide.retry(s.voiceLanguage.resolve(env.locale())) })
    }
    SectionTitle(stringResource(R.string.hub_group_display))
    Card("nav_units_card") {
        BasicText(stringResource(R.string.nav_units_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        UnitsPref.entries.forEach { u ->
            val label = when (u) {
                UnitsPref.AUTO -> R.string.nav_units_auto
                UnitsPref.METRIC -> R.string.nav_units_metric
                UnitsPref.IMPERIAL -> R.string.nav_units_imperial
            }
            ChoiceRow(stringResource(label), s.units == u, radio = true, tag = "nav_units_${u.name.lowercase()}") { env.store.update { it.copy(units = u) } }
        }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_view_card") {
        SwitchRow(
            title = stringResource(R.string.nav_view3d_title),
            body = stringResource(R.string.nav_view3d_body),
            checked = s.view3d,
            tag = "nav_view3d_switch",
            onChange = { on -> env.store.update { it.copy(view3d = on) } },
        )
        if (s.view3d) {
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = stringResource(R.string.nav_buildings3d_title),
                body = stringResource(R.string.nav_buildings3d_body),
                checked = s.buildings3d,
                tag = "nav_buildings3d_switch",
                onChange = { on -> env.store.update { it.copy(buildings3d = on) } },
            )
        }
    }
    if (env.liveUpdateAvailable) {
        Spacer(Modifier.height(10.dp))
        Card("nav_live_update_card") {
            SwitchRow(
                title = stringResource(R.string.live_update_title),
                body = stringResource(R.string.live_update_body),
                checked = s.liveUpdateChip,
                tag = "nav_live_update_switch",
                onChange = { on -> env.store.update { it.copy(liveUpdateChip = on) } },
            )
            if (s.liveUpdateChip) com.alforjadigital.ultimatemaps.nav.LiveUpdateBlockedRow()
        }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_frame_rate_card") {
        BasicText(stringResource(R.string.nav_frame_rate_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.nav_frame_rate_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        NavSettings.FRAME_RATE_CHOICES.forEach { fps ->
            ChoiceRow(stringResource(R.string.nav_frame_rate_option, fps), s.frameRate == fps, radio = true, tag = "nav_frame_rate_$fps") {
                env.store.update { it.copy(frameRate = fps) }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_cruise_card") {
        BasicText(stringResource(R.string.nav_cruise_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.nav_cruise_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        NavSettings.CRUISE_FRAME_RATE_CHOICES.forEach { fps ->
            val label = if (fps == NavSettings.CRUISE_SAME) stringResource(R.string.nav_cruise_same) else stringResource(R.string.nav_frame_rate_option, fps)
            ChoiceRow(label, s.cruiseFrameRate == fps, radio = true, tag = "nav_cruise_$fps") { env.store.update { it.copy(cruiseFrameRate = fps) } }
        }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_compass_card") {
        SwitchRow(
            title = stringResource(R.string.nav_compass_title),
            body = stringResource(R.string.nav_compass_body),
            checked = s.compassArrow,
            tag = "nav_compass_switch",
            onChange = { on -> env.store.update { it.copy(compassArrow = on) } },
        )
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_motion_tunnels_card") {
        SwitchRow(
            title = stringResource(R.string.nav_motion_tunnels_title),
            body = stringResource(R.string.nav_motion_tunnels_body),
            checked = s.motionSensorsInTunnels,
            tag = "nav_motion_tunnels_switch",
            onChange = { on -> env.store.update { it.copy(motionSensorsInTunnels = on) } },
        )
    }
    Spacer(Modifier.height(10.dp))
    SectionTitle(stringResource(R.string.driving_focus_group))
    Card("nav_driving_focus_card") {
        SwitchRow(
            title = stringResource(R.string.driving_focus_hide_bar_title),
            body = stringResource(R.string.driving_focus_hide_bar_body),
            checked = s.hideStatusBar,
            tag = "nav_hide_status_bar_switch",
            onChange = { on -> env.store.update { it.copy(hideStatusBar = on) } },
        )
        Spacer(Modifier.height(8.dp))
        TextButton(stringResource(R.string.driving_focus_open_dnd), "nav_open_dnd", onClick = env.openDoNotDisturb)
        BasicText(stringResource(R.string.driving_focus_dnd_note), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel), modifier = Modifier.testTag("nav_dnd_note"))
    }
    env.transitTrip?.let { trip ->
        Spacer(Modifier.height(10.dp))
        val mode by trip.promptMode.collectAsState()
        Card("nav_transit_prompts_card") {
            BasicText(stringResource(R.string.trip_prompts_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
            BasicText(stringResource(R.string.trip_prompts_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
            com.alforjadigital.ultimatemaps.core.cameras.AlertSoundMode.entries.forEach { m ->
                val label = when (m) {
                    com.alforjadigital.ultimatemaps.core.cameras.AlertSoundMode.SOUND -> R.string.alert_mode_sound
                    com.alforjadigital.ultimatemaps.core.cameras.AlertSoundMode.VOICE -> R.string.alert_mode_voice
                    com.alforjadigital.ultimatemaps.core.cameras.AlertSoundMode.SILENT -> R.string.alert_mode_silent
                }
                ChoiceRow(stringResource(label), mode == m, radio = true, tag = "nav_transit_prompts_${m.name.lowercase()}") { trip.setPromptMode(m) }
            }
            Spacer(Modifier.height(4.dp))
            BasicText(stringResource(R.string.trip_prompts_note), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        }
        Spacer(Modifier.height(10.dp))
        val realTime by trip.realTimeEnabled.collectAsState()
        Card("nav_transit_rt_card") {
            SwitchRow(
                title = stringResource(R.string.transit_rt_title),
                body = stringResource(R.string.transit_rt_body),
                checked = realTime,
                tag = "nav_transit_rt_switch",
                onChange = { on -> trip.setRealTimeEnabled(on) },
            )
            Spacer(Modifier.height(4.dp))
            BasicText(stringResource(R.string.transit_rt_source), style = Mapas.typography.caption.copy(color = Mapas.colors.secondaryLabel), modifier = Modifier.testTag("nav_transit_rt_source"))
        }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_record_trips_card") {
        SwitchRow(
            title = stringResource(R.string.record_trips_title),
            body = stringResource(R.string.record_trips_body),
            checked = s.recordTrips,
            tag = "nav_record_trips_switch",
            onChange = { on ->
                env.store.update { it.copy(recordTrips = on) }
                if (!on) env.clearTrips()
            },
        )
        if (s.recordTrips) {
            Spacer(Modifier.height(8.dp))
            TextButton(stringResource(R.string.record_trips_save), "nav_record_trips_save", onClick = env.saveTrips)
        }
    }
    env.transitTrip?.let { TransitPlanningCards(it) }
    Spacer(Modifier.height(10.dp))
    SectionTitle(stringResource(R.string.hub_group_route))
    Card("nav_avoid_card") {
        BasicText(stringResource(R.string.nav_avoid_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.nav_avoid_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        Spacer(Modifier.height(6.dp))
        SwitchRow(stringResource(R.string.nav_avoid_motorways), "", s.avoidMotorways, "nav_avoid_motorways") { on -> env.store.update { it.copy(avoidMotorways = on) } }
        SwitchRow(stringResource(R.string.nav_avoid_tolls), "", s.avoidTolls, "nav_avoid_tolls") { on -> env.store.update { it.copy(avoidTolls = on) } }
        SwitchRow(stringResource(R.string.nav_avoid_ferries), "", s.avoidFerries, "nav_avoid_ferries") { on -> env.store.update { it.copy(avoidFerries = on) } }
        SwitchRow(stringResource(R.string.nav_avoid_unpaved), "", s.avoidUnpaved, "nav_avoid_unpaved") { on -> env.store.update { it.copy(avoidUnpaved = on) } }
    }
    Spacer(Modifier.height(10.dp))
    Card("nav_bike_cycleways_card") {
        BasicText(stringResource(R.string.bike_cycleways_title), style = Mapas.typography.body.copy(color = Mapas.colors.label))
        BasicText(stringResource(R.string.bike_cycleways_settings_body), style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel))
        BikeCycleways.entries.forEach { level ->
            ChoiceRow(
                stringResource(BikeCyclewaysText.full(level)), s.bikeCycleways == level, radio = true,
                tag = "nav_bike_cycleways_${level.name.lowercase()}",
            ) { env.store.update { it.copy(bikeCycleways = level) } }
        }
    }
}

/** Says a real sample prompt in the chosen language and units, at the chosen volume, even if the voice is off. */
private fun testVoice(env: NavigationSettingsEnv, s: NavSettings) {
    val language = s.voiceLanguage.resolve(env.locale())
    env.guide.setVolume(s.volumePercent)
    env.guide.speak(Utterance(InstructionText.test(s.units.resolve(env.locale()), language), VoicePriority.URGENT, language, key = "test"))
}
