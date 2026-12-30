package com.alforjadigital.ultimatemaps.nav

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.settings.TextButton
import com.alforjadigital.ultimatemaps.ui.theme.Mapas
import com.alforjadigital.ultimatemaps.voice.VoiceModule

/**
 * Whether the phone lets this app show its trip in the status bar chip. An app cannot turn it on by itself, and some phones
 * (ColorOS, OxygenOS) keep it off for every app until its owner allows it: all that can be done is to ask and to open the switch.
 */
object LiveUpdateAccess {
    /** True from Android 16 when the chip is off in the system, or all the notifications of the app are. */
    fun blocked(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < LiveUpdatePolicy.MIN_SDK) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return !manager.areNotificationsEnabled() || !manager.canPostPromotedNotifications()
    }

    /** Opens the switch of this app; a phone without that screen gets the notification settings of the app, which hold it too. */
    fun openSettings(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val actions = buildList {
            if (Build.VERSION.SDK_INT >= LiveUpdatePolicy.MIN_SDK && manager?.areNotificationsEnabled() != false) {
                add(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            }
            add(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }
        for (action in actions) {
            val intent = Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }
}

/** When to ask: at the start of a trip, [MAX_ASKS] times at most, and never again after a "not now". */
class LiveUpdateAsk(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(SharedNavUiPrefs.PREFS, Context.MODE_PRIVATE)

    fun shouldAsk(wanted: Boolean, blocked: Boolean): Boolean =
        wanted && blocked && !prefs.getBoolean(KEY_DECLINED, false) && prefs.getInt(KEY_ASKS, 0) < MAX_ASKS

    fun asked() = prefs.edit().putInt(KEY_ASKS, prefs.getInt(KEY_ASKS, 0) + 1).apply()

    fun declined() = prefs.edit().putBoolean(KEY_DECLINED, true).apply()

    companion object {
        const val MAX_ASKS = 3
        const val KEY_ASKS = "live_update_asks"
        const val KEY_DECLINED = "live_update_declined"
    }
}

/** The question over the trip that has just started; the trip goes on behind it and while the settings are open. */
@Composable
fun LiveUpdatePrompt(
    navigating: Boolean,
    blocked: (Context) -> Boolean = LiveUpdateAccess::blocked,
    open: (Context) -> Unit = LiveUpdateAccess::openSettings,
) {
    val context = LocalContext.current
    val ask = remember { LiveUpdateAsk(context) }
    var shown by rememberSaveable { mutableStateOf(false) }
    // Survives a rotation: the same trip never asks twice.
    var handled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(navigating) {
        if (!navigating) {
            shown = false
            handled = false
        } else if (!handled) {
            handled = true
            if (ask.shouldAsk(VoiceModule.settings(context).settings.value.liveUpdateChip, blocked(context))) {
                ask.asked()
                shown = true
            }
        }
    }
    if (!shown) return
    Dialog(onDismissRequest = { shown = false }) {
        Column(Modifier.clip(Mapas.shapes.control).background(Mapas.colors.sheet).padding(20.dp).testTag("live_update_ask")) {
            BasicText(stringResource(R.string.live_update_ask_title), style = Mapas.typography.title.copy(color = Mapas.colors.label))
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                BasicText(stringResource(R.string.live_update_ask_body), style = Mapas.typography.body.copy(color = Mapas.colors.label))
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.align(Alignment.End)) {
                TextButton(stringResource(R.string.live_update_ask_no), "live_update_ask_no") {
                    ask.declined()
                    shown = false
                }
                TextButton(stringResource(R.string.live_update_ask_yes), "live_update_ask_yes") {
                    shown = false
                    open(context)
                }
            }
        }
    }
}

/** Under the switch of the settings while the phone blocks the chip: says so and opens the system's switch. */
@Composable
fun LiveUpdateBlockedRow(blocked: (Context) -> Boolean = LiveUpdateAccess::blocked, open: (Context) -> Unit = LiveUpdateAccess::openSettings) {
    val context = LocalContext.current
    var off by remember { mutableStateOf(blocked(context)) }
    LifecycleResumeEffect(Unit) {
        off = blocked(context) // back from the system settings
        onPauseOrDispose { }
    }
    if (!off) return
    Spacer(Modifier.height(8.dp))
    BasicText(
        stringResource(R.string.live_update_blocked),
        style = Mapas.typography.callout.copy(color = Mapas.colors.warning), modifier = Modifier.testTag("live_update_blocked"),
    )
    TextButton(stringResource(R.string.live_update_ask_yes), "live_update_open") { open(context) }
}
