package com.alforjadigital.ultimatemaps.nav

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.alforjadigital.ultimatemaps.ui.theme.MapasTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Asking for the status bar chip: when, how often, and what the two answers do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class LiveUpdateAccessTest {
    @get:Rule
    val rule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val ask = LiveUpdateAsk(app)

    @Test fun `it asks only when the chip is wanted and the phone blocks it`() {
        assertTrue(ask.shouldAsk(wanted = true, blocked = true))
        assertFalse(ask.shouldAsk(wanted = false, blocked = true))
        assertFalse(ask.shouldAsk(wanted = true, blocked = false))
    }

    @Test fun `it asks three times at most and never after a no`() {
        repeat(LiveUpdateAsk.MAX_ASKS) {
            assertTrue(ask.shouldAsk(wanted = true, blocked = true))
            ask.asked()
        }
        assertFalse(ask.shouldAsk(wanted = true, blocked = true))
        app.getSharedPreferences(SharedNavUiPrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        ask.declined()
        assertFalse(LiveUpdateAsk(app).shouldAsk(wanted = true, blocked = true))
    }

    private var navigating by mutableStateOf(false)
    private var opened = 0

    private fun show(blocked: Boolean) = rule.setContent {
        MapasTheme(darkTheme = false) { LiveUpdatePrompt(navigating, blocked = { blocked }, open = { opened++ }) }
    }

    @Test fun `a trip brings the question once and yes opens the settings`() {
        show(blocked = true)
        rule.onNodeWithTag("live_update_ask").assertDoesNotExist()
        navigating = true
        rule.onNodeWithTag("live_update_ask_yes").performClick()
        rule.onNodeWithTag("live_update_ask").assertDoesNotExist()
        assertEquals(1, opened)
    }

    @Test fun `no closes it for good`() {
        show(blocked = true)
        navigating = true
        rule.onNodeWithTag("live_update_ask_no").performClick()
        rule.waitForIdle()
        navigating = false
        rule.waitForIdle()
        navigating = true
        rule.waitForIdle()
        rule.onNodeWithTag("live_update_ask").assertDoesNotExist()
        assertEquals(0, opened)
    }

    @Test fun `nothing is asked when the phone already allows it`() {
        show(blocked = false)
        navigating = true
        rule.waitForIdle()
        rule.onNodeWithTag("live_update_ask").assertDoesNotExist()
    }

    @Test fun `it opens the switch of this app, or its notification settings when they are all off`() {
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        LiveUpdateAccess.openSettings(app)
        val promoted = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS, promoted.action)
        assertEquals(app.packageName, promoted.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        shadowOf(manager).setNotificationsEnabled(false)
        assertTrue(LiveUpdateAccess.blocked(app))
        LiveUpdateAccess.openSettings(app)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }
}
