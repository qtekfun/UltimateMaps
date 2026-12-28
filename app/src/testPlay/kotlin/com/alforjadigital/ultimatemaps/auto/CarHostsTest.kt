package com.alforjadigital.ultimatemaps.auto

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarHostsTest {
    private val hosts = carHosts(ApplicationProvider.getApplicationContext()).allowedHosts

    @Test
    fun `AARE may draw the car screen, only with the signature of its releases`() {
        assertEquals(listOf(AARE_CERTIFICATE), hosts[AARE_PACKAGE])
    }

    @Test
    fun `Google's Android Auto still may`() {
        assertTrue(hosts["com.google.android.projection.gearhead"].orEmpty().isNotEmpty())
    }
}
