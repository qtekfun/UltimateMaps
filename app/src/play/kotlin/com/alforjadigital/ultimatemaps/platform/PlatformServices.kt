package com.alforjadigital.ultimatemaps.platform

import android.content.Context
import com.alforjadigital.ultimatemaps.core.map.AvailableLocationSource
import com.alforjadigital.ultimatemaps.core.map.Geofencer
import com.alforjadigital.ultimatemaps.core.map.MovementHint
import com.alforjadigital.ultimatemaps.core.map.NoGeofencer
import com.alforjadigital.ultimatemaps.core.map.NoMovementHint
import com.alforjadigital.ultimatemaps.core.net.NetworkPolicy
import com.alforjadigital.ultimatemaps.core.search.OnlineGeocoder
import com.alforjadigital.ultimatemaps.core.search.OnlineSearchSettingsStore
import com.alforjadigital.ultimatemaps.core.traffic.FlowTrafficProvider
import com.alforjadigital.ultimatemaps.core.traffic.TrafficKeyStore
import com.alforjadigital.ultimatemaps.core.traffic.TrafficProvider
import com.alforjadigital.ultimatemaps.core.traffic.TrafficSettingsStore
import com.alforjadigital.ultimatemaps.gms.GmsAvailability
import com.alforjadigital.ultimatemaps.gms.GmsGeofencer
import com.alforjadigital.ultimatemaps.gms.GmsLocationSource
import com.alforjadigital.ultimatemaps.gms.GmsMovementHint
import com.alforjadigital.ultimatemaps.link.ShortLinkResolver
import com.alforjadigital.ultimatemaps.location.AndroidLocationSource

/**
 * What the `play` flavor uses when Google Play Services is installed: Google's Fused Location Provider (GPS plus Wi-Fi and
 * cell positioning) and Google's activity recognition as a weak "in a vehicle" hint for the public-transport trip. Without
 * Play Services (or without the permission) everything falls back to what the `foss` flavor does.
 */
object PlatformServices {
    const val GOOGLE_SERVICES_FLAVOR = true

    /**
     * The optional online fallback of the offline search (Photon, OpenStreetMap data). Off until the owner turns the switch
     * on in Settings; every request goes through [policy], so offline mode blocks it.
     */
    fun onlineGeocoder(
        policy: NetworkPolicy,
        settings: OnlineSearchSettingsStore,
        versionName: String?,
        language: () -> String?,
    ): OnlineGeocoder = PhotonGeocoder(
        settings, policy, PhotonGeocoder.fetchOver(policy, PhotonGeocoder.userAgent(versionName)), language,
    )

    /**
     * Live traffic from TomTom (Orbis flow tiles) with the user's own key. Off until the owner turns the switch on and stores a
     * key; every request goes through [policy], so offline mode blocks it.
     */
    fun trafficProvider(
        policy: NetworkPolicy,
        settings: TrafficSettingsStore,
        keys: TrafficKeyStore,
        versionName: String?,
    ): TrafficProvider = FlowTrafficProvider(
        settings, keys, TomTomFlowFetch.over(policy, PhotonGeocoder.userAgent(versionName)), clock = { System.nanoTime() / 1_000_000L },
    )

    fun locationSource(context: Context): AvailableLocationSource =
        if (GmsAvailability.isAvailable(context)) GmsLocationSource(context) else AndroidLocationSource(context)

    fun movementHint(context: Context): MovementHint =
        if (GmsAvailability.isAvailable(context)) GmsMovementHint(context) else NoMovementHint

    fun geofencer(context: Context): Geofencer =
        if (GmsAvailability.isAvailable(context)) GmsGeofencer(context) else NoGeofencer

    fun googleServicesInUse(context: Context): Boolean = GmsAvailability.isAvailable(context)

    /**
     * Expands `maps.app.goo.gl` links that the user shares into the app, through [policy] (offline mode applies). Only the
     * short URL is sent. The `foss` flavor never does this.
     */
    fun shortLinkResolver(policy: NetworkPolicy): ShortLinkResolver = HttpShortLinkResolver(policy)
}
