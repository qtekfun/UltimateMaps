package com.alforjadigital.ultimatemaps.auto

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.core.cameras.AlertCategory
import com.alforjadigital.ultimatemaps.core.cameras.AlertEvent
import com.alforjadigital.ultimatemaps.core.cameras.AlertStage
import com.alforjadigital.ultimatemaps.core.cameras.AlertTarget
import com.alforjadigital.ultimatemaps.core.cameras.AxisSense
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import com.alforjadigital.ultimatemaps.zbe.ZbeBannerState
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The warnings as the driver sees them, on a small car screen with the guidance card on the left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w800dp-h480dp-land-mdpi", application = MapasApp::class)
class CarNoticesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a camera and a zone are shown together, in the part that is free, until they are over`() {
        val app = ApplicationProvider.getApplicationContext<MapasApp>()
        compose.setContent { CarNotices(app, CameraPadding(330, 70, 0, 60)) }
        compose.onNodeWithTag("camera_alert").assertDoesNotExist()
        app.alertBanner.onAlert(
            AlertEvent(
                AlertTarget("c", "c", AlertCategory.FIXED_CAMERA, 40.41, -3.7, 0, AxisSense.BOTH, 50, 120), AlertStage.FAR, 700, 120, 100, false,
            ),
        )
        app.zbeBanner.value = ZbeBannerState("Centro", 400)
        compose.waitForIdle()
        compose.onNodeWithTag("camera_alert").assertIsDisplayed()
        compose.onNodeWithTag("zbe_ahead").assertIsDisplayed()
        val camera = compose.onNodeWithTag("camera_alert").getUnclippedBoundsInRoot()
        assertTrue(camera.left >= 330.dp && camera.top >= 70.dp && camera.right <= 800.dp, "$camera")
        app.alertBanner.clear()
        app.zbeBanner.value = null
        compose.waitForIdle()
        compose.onNodeWithTag("camera_alert").assertDoesNotExist()
        compose.onNodeWithTag("zbe_ahead").assertDoesNotExist()
    }
}
