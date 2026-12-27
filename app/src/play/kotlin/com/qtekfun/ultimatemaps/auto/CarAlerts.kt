package com.qtekfun.ultimatemaps.auto

import com.qtekfun.ultimatemaps.core.cameras.AlertBannerState

/** Tells a new warning from the same one counting its metres down. */
object CarAlerts {
    fun isNew(before: AlertBannerState?, now: AlertBannerState): Boolean =
        before == null || before.category != now.category || before.limitKmh != now.limitKmh || now.distanceMeters > before.distanceMeters + JUMP_METERS

    /** The distance of one target only falls, but for the noise of the GPS. */
    private const val JUMP_METERS = 50
}
