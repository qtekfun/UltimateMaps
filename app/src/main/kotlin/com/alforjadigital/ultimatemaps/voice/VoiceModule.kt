package com.alforjadigital.ultimatemaps.voice

import android.content.Context
import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.core.voice.NavSettingsStore
import com.alforjadigital.ultimatemaps.core.voice.SpeechDirector
import com.alforjadigital.ultimatemaps.core.voice.VoiceGuide
import com.alforjadigital.ultimatemaps.core.voice.VoiceNavigationController
import com.alforjadigital.ultimatemaps.settings.PrefsNavSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The one place that builds the voice (it needs no change to `MapasApp`): the navigation settings, the voice guide
 * over the Android TTS engine, and the controller that connects the navigation to it.
 *
 * Wiring from the navigation (see `docs/phase2/voice.md`):
 * ```
 * VoiceModule.attach(app)   // when a navigation starts or resumes (NavigationService.onStartCommand, after start/resume)
 * VoiceModule.detach()      // when it ends (NavigationService.shutDown / onDestroy)
 * ```
 * and in the navigation screen: `VoiceProblemBanner(VoiceModule.guide(ctx).status.collectAsState().value, ...)`.
 */
object VoiceModule {
    private var settingsStore: NavSettingsStore? = null
    private var voiceGuide: VoiceGuide? = null
    private var controller: VoiceNavigationController? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Synchronized
    fun settings(context: Context): NavSettingsStore =
        settingsStore ?: PrefsNavSettingsStore(context.applicationContext).also { settingsStore = it }

    @Synchronized
    fun guide(context: Context): VoiceGuide = voiceGuide ?: run {
        val app = context.applicationContext
        SpeechDirector(
            engines = { pkg -> AndroidSpeechEngine(app, pkg) },
            audio = AndroidAudioFocus(app),
            scheduler = HandlerScheduler(),
            // the user's choice, only while that engine is still installed
            preferredEngine = { settings(app).settings.value.voiceEngine.takeIf { it.isNotEmpty() && it in VoiceInstall.installedEngines(app) } },
        ).also { voiceGuide = it }
    }

    /** Starts speaking the prompts of [MapasApp.navigation]. Idempotent. */
    @Synchronized
    fun attach(app: MapasApp) {
        if (controller != null) return
        controller = VoiceNavigationController.of(app.navigation, scope, guide(app), settings(app).settings).also { it.start() }
    }

    /** Stops listening and silences the voice (the engine stays warm for the next trip). */
    @Synchronized
    fun detach() {
        controller?.close()
        controller = null
    }
}
