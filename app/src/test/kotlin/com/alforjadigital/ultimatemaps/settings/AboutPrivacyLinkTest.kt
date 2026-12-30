package com.alforjadigital.ultimatemaps.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.alforjadigital.ultimatemaps.ui.theme.MapasTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** Google Play asks for a link to the privacy policy inside the app (Settings, About). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AboutPrivacyLinkTest {
    @get:Rule
    val rule = createComposeRule()

    private fun tapWith(open: (String) -> Unit) {
        val handler = object : UriHandler {
            override fun openUri(uri: String) = open(uri)
        }
        rule.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                MapasTheme(darkTheme = false) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { AboutSettingsSection(AboutSettingsEnv()) }
                }
            }
        }
        rule.onNodeWithTag("about_privacy_open").performScrollTo().performClick()
    }

    @Test fun opensThePolicyInEnglish() {
        val opened = mutableListOf<String>()
        tapWith { opened += it }
        assertEquals(listOf("https://alforjadigital.com/en/apps/maps/privacy/"), opened)
        rule.onNodeWithTag("about_privacy_no_browser").assertDoesNotExist()
    }

    @Test @Config(sdk = [34], qualifiers = "es-w411dp-h891dp-xxhdpi")
    fun opensThePolicyInSpanish() {
        val opened = mutableListOf<String>()
        tapWith { opened += it }
        assertEquals(listOf("https://alforjadigital.com/apps/maps/privacidad/"), opened)
    }

    @Test fun showsTheAddressWhenThereIsNoBrowser() {
        tapWith { throw IllegalArgumentException("no browser") }
        rule.onNodeWithTag("about_privacy_no_browser").performScrollTo().assertIsDisplayed()
    }
}
