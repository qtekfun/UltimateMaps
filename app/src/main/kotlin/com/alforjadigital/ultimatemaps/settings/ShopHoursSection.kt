package com.alforjadigital.ultimatemaps.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.core.cameras.CameraAttribution
import com.alforjadigital.ultimatemaps.core.shops.ShopDataManager
import com.alforjadigital.ultimatemaps.shops.PrefsShopSettings
import com.alforjadigital.ultimatemaps.ui.theme.Mapas

class ShopHoursEnv(val settings: PrefsShopSettings, val data: ShopDataManager)

/** One switch, what there is and where it comes from. */
@Composable
fun ShopHoursSection(env: ShopHoursEnv) {
    val on by env.settings.enabled.collectAsState()
    val data by env.data.data.collectAsState()
    Spacer(Modifier.height(10.dp))
    SectionTitle(stringResource(R.string.shops_title))
    Card("shops_card") {
        SwitchRow(stringResource(R.string.shops_title), stringResource(R.string.shops_body), on, "shops_switch") {
            env.settings.set(it)
            if (it) env.data.onCatalog()
        }
        if (on) {
            val style = Mapas.typography.callout.copy(color = Mapas.colors.secondaryLabel)
            BasicText(
                if (data.size == 0) stringResource(R.string.shops_none)
                else stringResource(R.string.shops_count, data.size, CameraAttribution.dateText(data.generatedAtEpochSeconds * 1000, LocalConfiguration.current.locales[0])),
                style = style, modifier = Modifier.testTag("shops_count"),
            )
            if (data.size > 0) BasicText(data.brands.joinToString(", "), style = style)
            BasicText(stringResource(R.string.shops_attribution), style = style)
        }
    }
}
