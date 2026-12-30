package com.alforjadigital.ultimatemaps.platform

import android.content.Context
import com.alforjadigital.ultimatemaps.core.map.AvailableLocationSource
import com.alforjadigital.ultimatemaps.core.map.Geofencer
import com.alforjadigital.ultimatemaps.core.map.MovementHint
import com.alforjadigital.ultimatemaps.core.map.NoGeofencer
import com.alforjadigital.ultimatemaps.core.map.NoMovementHint
import com.alforjadigital.ultimatemaps.core.net.NetworkPolicy
import com.alforjadigital.ultimatemaps.core.search.NoOnlineGeocoder
import com.alforjadigital.ultimatemaps.core.search.OnlineGeocoder
import com.alforjadigital.ultimatemaps.core.search.OnlineSearchSettingsStore
import com.alforjadigital.ultimatemaps.core.traffic.NoTrafficProvider
import com.alforjadigital.ultimatemaps.core.traffic.TrafficKeyStore
import com.alforjadigital.ultimatemaps.core.traffic.TrafficProvider
import com.alforjadigital.ultimatemaps.core.traffic.TrafficSettingsStore
import com.alforjadigital.ultimatemaps.link.NoShortLinkResolver
import com.alforjadigital.ultimatemaps.link.ShortLinkResolver
import com.alforjadigital.ultimatemaps.location.AndroidLocationSource

/**
 * What the `foss` flavor (F-Droid) uses: the platform location manager only, no movement hint, no proprietary library.
 * The `play` flavor has its own file with the same name and members.
 */
object PlatformServices {
    /** True only in the `play` flavor. */
    const val GOOGLE_SERVICES_FLAVOR = false

    /** There is no online search in this flavor: the offline search is the only search and nothing is ever sent. */
    @Suppress("UNUSED_PARAMETER")
    fun onlineGeocoder(
        policy: NetworkPolicy,
        settings: OnlineSearchSettingsStore,
        versionName: String?,
        language: () -> String?,
    ): OnlineGeocoder = NoOnlineGeocoder

    /** There is no live traffic in this flavor: the router is the only source of times and nothing is ever sent. */
    @Suppress("UNUSED_PARAMETER")
    fun trafficProvider(policy: NetworkPolicy, settings: TrafficSettingsStore, keys: TrafficKeyStore, versionName: String?): TrafficProvider =
        NoTrafficProvider

    fun locationSource(context: Context): AvailableLocationSource = AndroidLocationSource(context)

    fun movementHint(context: Context): MovementHint = NoMovementHint

    fun geofencer(context: Context): Geofencer = NoGeofencer

    /** True when Google Play Services is in use right now (never in this flavor). */
    fun googleServicesInUse(context: Context): Boolean = false

    /** Short links are never resolved in this flavor: the app opens no connection to a Google host. */
    @Suppress("UNUSED_PARAMETER")
    fun shortLinkResolver(policy: NetworkPolicy): ShortLinkResolver = NoShortLinkResolver
}
