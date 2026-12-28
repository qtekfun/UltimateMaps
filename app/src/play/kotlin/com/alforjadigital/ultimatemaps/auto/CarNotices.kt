package com.alforjadigital.ultimatemaps.auto

import android.app.Presentation
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.cameras.CameraAlertBanner
import com.alforjadigital.ultimatemaps.cameras.IncidentBanner
import com.alforjadigital.ultimatemaps.cameras.LocalAlertBanner
import com.alforjadigital.ultimatemaps.cameras.LocalIncidentBanner
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import com.alforjadigital.ultimatemaps.zbe.LocalZbeBanner
import com.alforjadigital.ultimatemaps.zbe.ZbeAheadBanner

/**
 * The warnings over the car's map, in the part the host leaves free: many cars are driven without sound, so what is ahead must be
 * seen. They are the phone's own (camera with its limit, beacon or accident, low-emission zone) in their large size, with the
 * distance counting down, and unlike the host's alerts they also work without a trip and stay until the camera is passed.
 */
internal class CarNoticeWindow(context: Context, private val app: MapasApp) : SavedStateRegistryOwner {
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle = LifecycleRegistry(this)
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    private var covered by mutableStateOf(CameraPadding.NONE)
    private val view = ComposeView(context).apply { setContent { CarNotices(app, covered) } }

    init {
        saved.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
    }

    /** Puts [map] and the warnings over it in [window]. */
    fun attach(window: Presentation, map: View) {
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        window.setContentView(FrameLayout(window.context).apply { addView(map); addView(view) })
    }

    /** What the host's cards cover, in pixels. */
    fun cover(padding: CameraPadding) {
        covered = padding
    }

    fun close() {
        lifecycle.currentState = Lifecycle.State.DESTROYED
    }
}

@Composable
internal fun CarNotices(app: MapasApp, covered: CameraPadding) {
    val free = with(LocalDensity.current) {
        Modifier.padding(covered.left.toDp(), covered.top.toDp(), covered.right.toDp(), covered.bottom.toDp())
    }
    CompositionLocalProvider(
        LocalAlertBanner provides app.alertBanner.state, LocalIncidentBanner provides app.incidentBanner, LocalZbeBanner provides app.zbeBanner,
    ) {
        Box(Modifier.fillMaxSize().then(free).padding(8.dp), contentAlignment = Alignment.TopCenter) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CameraAlertBanner(glove = true)
                IncidentBanner(glove = true)
                ZbeAheadBanner(glove = true)
            }
        }
    }
}
