package com.alforjadigital.ultimatemaps.places

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.alforjadigital.ultimatemaps.R
import com.alforjadigital.ultimatemaps.core.search.OpeningHours
import com.alforjadigital.ultimatemaps.core.search.OpeningHours.Summary.Kind
import java.time.format.TextStyle

/** "Open now · Closes at 20:00", "Closed · Opens tomorrow at 09:00"... for the place card and the list of results. */
@Composable
fun openingText(summary: OpeningHours.Summary): String {
    val time = "%02d:%02d".format(summary.minutes / 60 % 24, summary.minutes % 60)
    val day = summary.day?.getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0]).orEmpty()
    return when (summary.kind) {
        Kind.OPEN_ALWAYS -> stringResource(R.string.place_open_now)
        Kind.CLOSES_AT -> stringResource(R.string.place_open_closes_at, time)
        Kind.CLOSES_ON -> stringResource(R.string.place_open_closes_on, day, time)
        Kind.CLOSED_ALWAYS -> stringResource(R.string.place_closed_now)
        Kind.OPENS_AT -> stringResource(R.string.place_closed_opens_at, time)
        Kind.OPENS_TOMORROW -> stringResource(R.string.place_closed_opens_tomorrow, time)
        Kind.OPENS_ON -> stringResource(R.string.place_closed_opens_on, day, time)
        Kind.UNKNOWN -> stringResource(R.string.place_open_unknown)
    }
}
