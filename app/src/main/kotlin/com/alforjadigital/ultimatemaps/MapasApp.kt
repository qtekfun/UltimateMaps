package com.alforjadigital.ultimatemaps

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.io.File
import com.alforjadigital.ultimatemaps.core.nav.NavStateStore
import com.alforjadigital.ultimatemaps.core.nav.LearnedTunnelStore
import com.alforjadigital.ultimatemaps.core.nav.NavigationController
import com.alforjadigital.ultimatemaps.core.net.AllowedEndpoint
import com.alforjadigital.ultimatemaps.core.net.ConnectionPurpose
import com.alforjadigital.ultimatemaps.core.net.DefaultNetworkPolicy
import com.alforjadigital.ultimatemaps.core.net.NetworkPolicy
import com.alforjadigital.ultimatemaps.core.fuel.FuelCache
import com.alforjadigital.ultimatemaps.core.fuel.FuelClient
import com.alforjadigital.ultimatemaps.core.fuel.FuelDataManager
import com.alforjadigital.ultimatemaps.core.fuel.FuelSettingsStore
import com.alforjadigital.ultimatemaps.fuel.PrefsFuelSettingsStore
import com.alforjadigital.ultimatemaps.cameras.AlertNavSink
import com.alforjadigital.ultimatemaps.cameras.CameraAlerts
import com.alforjadigital.ultimatemaps.cameras.PrefsCameraSettingsStore
import com.alforjadigital.ultimatemaps.chargers.PrefsChargerSettingsStore
import com.alforjadigital.ultimatemaps.core.chargers.ChargerAsset
import com.alforjadigital.ultimatemaps.core.chargers.ChargerDataManager
import com.alforjadigital.ultimatemaps.core.chargers.ChargerSettingsStore
import com.alforjadigital.ultimatemaps.bikeshare.PrefsBikeShareSettingsStore
import com.alforjadigital.ultimatemaps.core.bikeshare.BikeAvailabilityRepository
import com.alforjadigital.ultimatemaps.core.bikeshare.BikeShareAsset
import com.alforjadigital.ultimatemaps.core.bikeshare.BikeShareDataManager
import com.alforjadigital.ultimatemaps.core.bikeshare.BikeShareSettingsStore
import com.alforjadigital.ultimatemaps.core.zbe.ZbeAheadSpeaker
import com.alforjadigital.ultimatemaps.core.zbe.ZbeAsset
import com.alforjadigital.ultimatemaps.core.zbe.ZbeDataManager
import com.alforjadigital.ultimatemaps.core.zbe.ZbeSettingsStore
import com.alforjadigital.ultimatemaps.zbe.PrefsZbeSettingsStore
import com.alforjadigital.ultimatemaps.zbe.ZbeBannerState
import com.alforjadigital.ultimatemaps.zbe.ZbePrompter
import com.alforjadigital.ultimatemaps.core.routes.RouteAsset
import com.alforjadigital.ultimatemaps.core.routes.RouteDataManager
import com.alforjadigital.ultimatemaps.core.routes.RouteSettingsStore
import com.alforjadigital.ultimatemaps.trails.PrefsRouteSettingsStore
import com.alforjadigital.ultimatemaps.core.cameras.AlertBannerTracker
import com.alforjadigital.ultimatemaps.core.cameras.AlertVoice
import com.alforjadigital.ultimatemaps.core.cameras.ManeuverGuard
import com.alforjadigital.ultimatemaps.core.cameras.CameraAsset
import com.alforjadigital.ultimatemaps.core.cameras.CameraDataManager
import com.alforjadigital.ultimatemaps.core.cameras.CameraSettingsStore
import com.alforjadigital.ultimatemaps.core.cameras.IncidentBannerMachine
import com.alforjadigital.ultimatemaps.core.cameras.IncidentCache
import com.alforjadigital.ultimatemaps.core.cameras.IncidentDataManager
import com.alforjadigital.ultimatemaps.regions.CatalogState
import com.alforjadigital.ultimatemaps.voice.VoiceModule
import com.alforjadigital.ultimatemaps.nav.AndroidNavEnvironment
import com.alforjadigital.ultimatemaps.nav.AndroidNavServiceControl
import com.alforjadigital.ultimatemaps.nav.CoreRouteProvider
import com.alforjadigital.ultimatemaps.nav.NavScreenController
import com.alforjadigital.ultimatemaps.nav.NavSimulation
import com.alforjadigital.ultimatemaps.nav.SharedNavUiPrefs
import com.alforjadigital.ultimatemaps.nav.SimulationAwareEnvironment
import com.alforjadigital.ultimatemaps.nav.SwitchableLocationSource
import com.alforjadigital.ultimatemaps.regions.CoreLinks
import com.alforjadigital.ultimatemaps.core.data.record.FileTrackJournal
import com.alforjadigital.ultimatemaps.core.data.record.TrackRecorder
import com.alforjadigital.ultimatemaps.places.openPlacesService
import com.alforjadigital.ultimatemaps.recording.PrefsRecordingSettings
import com.alforjadigital.ultimatemaps.recording.RecordingController
import com.alforjadigital.ultimatemaps.recording.TapLocationSource
import java.text.DateFormat
import java.util.Date
import com.alforjadigital.ultimatemaps.regions.RegionsController
import com.alforjadigital.ultimatemaps.transit.follow.planOptions
import com.alforjadigital.ultimatemaps.voice.VoiceNavSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MapasApp : Application() {
    private val policy = DefaultNetworkPolicy(
        endpoints = buildList {
            add(AllowedEndpoint("tile.openstreetmap.org", ConnectionPurpose.ONLINE_TILES))
            // Only the `play` flavor ever resolves a short link a user shares into the app (one request, the short URL only;
            // offline mode blocks it). The `foss` flavor lists and allows nothing for Google hosts.
            if (com.alforjadigital.ultimatemaps.platform.PlatformServices.GOOGLE_SERVICES_FLAVOR) {
                add(AllowedEndpoint("maps.app.goo.gl", ConnectionPurpose.SHORT_LINK_RESOLVE, enabled = true))
                add(AllowedEndpoint("goo.gl", ConnectionPurpose.SHORT_LINK_RESOLVE, enabled = true))
            }
        },
    )

    /**
     * The single exit to the network. Every optional connection is listed (RF-12) but starts disabled, except
     * the map server the user typed in (and the hosts its catalog names), which is added for map downloads
     * only. The manifest requests INTERNET for that flow alone; with offline mode on, nothing connects.
     */
    val networkPolicy: NetworkPolicy = policy

    /** One lock for every search and route asked by a screen (the phone's panel and the car): they share the one native core. */
    val coreLock = kotlinx.coroutines.sync.Mutex()

    /** Region catalog, downloads and storage (the "Maps" screen and its foreground service). */
    val regions: RegionsController by lazy {
        RegionsController(this, policy, addEndpoint = policy::addEndpoint).also { it.restore() }
    }

    /** Petrol-station preferences (off by default). The map layer and the station card read these and [fuel]. */
    val fuelSettings: FuelSettingsStore by lazy { PrefsFuelSettingsStore(this) }

    /**
     * Petrol-station data: downloads (one file per configured fuel, through [networkPolicy]), local cache and in-memory
     * index ([FuelDataManager.repository]). Created lazily; nothing is downloaded when it is created or started.
     */
    val fuel: FuelDataManager by lazy {
        FuelDataManager(fuelSettings, policy, policy::addEndpoint, policy::removeEndpoint, FuelCache(File(filesDir, "fuel")), FuelClient(policy))
    }

    /** Speed-camera and traffic switches (all off by default). The map layer, the warner and Settings read these. */
    val cameraSettings: CameraSettingsStore by lazy { PrefsCameraSettingsStore(this) }

    /**
     * The static camera file (fixed cameras, average-speed sections, mobile-radar zones): fetched from the catalog's
     * `cameras` entry through [networkPolicy], cached, and absent-tolerant. Nothing is downloaded when it is created.
     */
    val cameraData: CameraDataManager by lazy {
        CameraDataManager(cameraSettings, policy, ::cameraAsset, File(filesDir, "cameras"), syncCatalog = { force -> regions.syncCatalog(force) })
    }

    /** The optional online search switch and server address (`play` flavor only; off by default). Settings and the search read these. */
    val onlineSearchSettings: com.alforjadigital.ultimatemaps.core.search.OnlineSearchSettingsStore by lazy {
        com.alforjadigital.ultimatemaps.search.PrefsOnlineSearchSettingsStore(this)
    }

    /**
     * Lists the online-search server in the connection list (RF-12) only while the switch is on, and removes the previous one
     * when the address changed. Nothing connects here; the request itself is authorised again by the policy.
     */
    fun syncOnlineSearchEndpoint() {
        if (!com.alforjadigital.ultimatemaps.platform.PlatformServices.GOOGLE_SERVICES_FLAVOR) return
        policy.possibleConnections().filter { it.purpose == ConnectionPurpose.ONLINE_SEARCH }.forEach { policy.removeEndpoint(it.host) }
        val s = onlineSearchSettings
        if (s.enabled) {
            com.alforjadigital.ultimatemaps.core.search.OnlineSearch.host(s.serverUrl)?.let {
                policy.addEndpoint(AllowedEndpoint(it, ConnectionPurpose.ONLINE_SEARCH, enabled = true))
            }
        }
    }

    /** The live-traffic switch and the user's own TomTom key (`play` flavor only; off and empty by default). */
    val trafficSettings: com.alforjadigital.ultimatemaps.core.traffic.TrafficSettingsStore by lazy {
        com.alforjadigital.ultimatemaps.traffic.PrefsTrafficSettingsStore(this)
    }
    val trafficKeys: com.alforjadigital.ultimatemaps.core.traffic.TrafficKeyStore by lazy { com.alforjadigital.ultimatemaps.traffic.TomTomKeyStore(this) }

    /** Live traffic for the route screen: TomTom flow tiles in `play`, nothing in `foss`. Every request goes through [policy]. */
    val trafficProvider: com.alforjadigital.ultimatemaps.core.traffic.TrafficProvider by lazy {
        com.alforjadigital.ultimatemaps.platform.PlatformServices.trafficProvider(
            policy, trafficSettings, trafficKeys,
            runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull(),
        )
    }

    /** Lists the TomTom host in the connection list (RF-12) only while the traffic switch is on. Nothing connects here. */
    fun syncTrafficEndpoint() {
        if (!com.alforjadigital.ultimatemaps.platform.PlatformServices.GOOGLE_SERVICES_FLAVOR) return
        policy.possibleConnections().filter { it.purpose == ConnectionPurpose.TRAFFIC_FLOW }.forEach { policy.removeEndpoint(it.host) }
        if (trafficSettings.enabled) policy.addEndpoint(AllowedEndpoint(com.alforjadigital.ultimatemaps.core.traffic.TomTomEndpoints.HOST, ConnectionPurpose.TRAFFIC_FLOW, enabled = true))
    }

    /** EV-charger switch and filters (off by default). The map layer, the card and Settings read these. */
    val chargerSettings: ChargerSettingsStore by lazy { PrefsChargerSettingsStore(this) }

    /**
     * The static charger file: fetched from the catalog's `chargers` entry through [networkPolicy] (the same server and
     * purpose as the camera file), cached, and absent-tolerant. Nothing is downloaded when it is created.
     */
    val chargerData: ChargerDataManager by lazy {
        ChargerDataManager(chargerSettings, policy, ::chargerAsset, File(filesDir, "chargers"), syncCatalog = { force -> regions.syncCatalog(force) })
    }

    /** Hiking and cycling route overlay switch and kinds (off by default). The map layer, the card and Settings read these. */
    val routeSettings: RouteSettingsStore by lazy { PrefsRouteSettingsStore(this) }

    /**
     * The route file (several MB): fetched from the catalog's `routes` entry through [networkPolicy] (same server and purpose
     * as the camera file), cached, and absent-tolerant. Nothing is downloaded when it is created or while the switch is off.
     */
    val routeData: RouteDataManager by lazy {
        RouteDataManager(routeSettings, policy, ::routeAsset, File(filesDir, "routes"), syncCatalog = { force -> regions.syncCatalog(force) })
    }

    private fun routeAsset(): RouteAsset? =
        (regions.catalogState as? CatalogState.Loaded)?.catalog?.routes?.let { RouteAsset(it.url, it.sizeBytes, it.sha256) }

    private fun chargerAsset(): ChargerAsset? =
        (regions.catalogState as? CatalogState.Loaded)?.catalog?.chargers?.let { ChargerAsset(it.url, it.sizeBytes, it.sha256) }

    /** Bike-share switches (the stations and, separately, live availability; both off by default). */
    val bikeShareSettings: BikeShareSettingsStore by lazy { PrefsBikeShareSettingsStore(this) }

    /**
     * The static bike-share station file: fetched from the catalog's `bikeshare` entry through [networkPolicy] (the same
     * server and purpose as the camera file), cached, and absent-tolerant. Nothing is downloaded when it is created.
     */
    val bikeShareData: BikeShareDataManager by lazy {
        BikeShareDataManager(bikeShareSettings, policy, ::bikeShareAsset, File(filesDir, "bikeshare"), syncCatalog = { force -> regions.syncCatalog(force) })
    }

    /**
     * Optional live bike and dock counts of a station: only while its card is open and only when both bike-share switches
     * are on; the host is listed in the policy only then. Nothing connects when it is created or started.
     */
    val bikeAvailability: BikeAvailabilityRepository by lazy {
        BikeAvailabilityRepository(bikeShareSettings.settings, policy, policy::addEndpoint, policy::removeEndpoint)
    }

    /** Weather-alert switches (the switch and the yellow level; both off by default). */
    val weatherSettings: com.alforjadigital.ultimatemaps.core.weather.WeatherAlertSettingsStore by lazy {
        com.alforjadigital.ultimatemaps.weather.PrefsWeatherAlertSettings(this)
    }

    /**
     * Optional AEMET weather warnings (opt-in, off by default): the user's own API key sits in the Android Keystore, the one
     * national bundle is fetched through [networkPolicy] only while the switch is on and a key is present, and everything is
     * matched on the phone. Nothing connects when it is created or started (see `docs/phase2/weather-alerts.md`).
     */
    val weatherAlerts: com.alforjadigital.ultimatemaps.weather.WeatherAlertsController by lazy {
        val keys = com.alforjadigital.ultimatemaps.core.weather.CachedApiKeyStore(com.alforjadigital.ultimatemaps.weather.KeystoreApiKeyStore(this))
        com.alforjadigital.ultimatemaps.weather.WeatherAlertsController(
            settings = weatherSettings,
            keys = keys,
            repository = com.alforjadigital.ultimatemaps.core.weather.WeatherAlertRepository(
                source = com.alforjadigital.ultimatemaps.core.weather.HttpAemetSource(policy),
                enabled = { weatherSettings.settings.value.enabled },
                apiKey = keys::read,
                language = { java.util.Locale.getDefault().language },
            ),
            addEndpoint = policy::addEndpoint,
            removeEndpoint = policy::removeEndpoint,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    private fun bikeShareAsset(): BikeShareAsset? =
        (regions.catalogState as? CatalogState.Loaded)?.catalog?.bikeshare?.let { BikeShareAsset(it.url, it.sizeBytes, it.sha256) }

    /** Low-emission-zone switch and options (off by default). The map layer, the route warning, the prompt and Settings read these. */
    val zbeSettings: ZbeSettingsStore by lazy { PrefsZbeSettingsStore(this) }

    /**
     * The static low-emission-zone file: fetched from the catalog's `zbe` entry through [networkPolicy] (the same server and
     * purpose as the camera file), cached, and absent-tolerant. Nothing is downloaded when it is created.
     */
    val zbeData: ZbeDataManager by lazy {
        ZbeDataManager(zbeSettings, policy, ::zbeAsset, File(filesDir, "zbe"), syncCatalog = { force -> regions.syncCatalog(force) })
    }

    private fun zbeAsset(): ZbeAsset? =
        (regions.catalogState as? CatalogState.Loaded)?.catalog?.zbe?.let { ZbeAsset(it.url, it.sizeBytes, it.sha256) }

    /** Opening hours of the supermarket chains: a switch (on by default) and a file that comes when the catalog of maps is read. */
    val shopSettings by lazy { com.alforjadigital.ultimatemaps.shops.PrefsShopSettings(this) }
    val shopData by lazy { com.alforjadigital.ultimatemaps.core.shops.ShopDataManager(shopSettings, policy, ::shopAsset, File(filesDir, "shops")) }
    val shopHours by lazy { com.alforjadigital.ultimatemaps.core.shops.ShopHours({ shopData.data.value }) }

    private fun shopAsset() = (regions.catalogState as? CatalogState.Loaded)?.catalog?.shops
        ?.let { com.alforjadigital.ultimatemaps.core.shops.ShopAsset(it.url, it.sizeBytes, it.sha256) }

    /** The "Low-emission zone ahead" banner of the navigation screen; owned here so the screens can observe it before the prompter exists. */
    val zbeBanner = kotlinx.coroutines.flow.MutableStateFlow<ZbeBannerState?>(null)

    private var zbePrompter: ZbePrompter? = null

    /**
     * Starts the one-time "ahead" prompt of car navigations the first time the zone switch is on (idempotent). Kept lazy so the
     * cold start does not build the navigation controller for users who never turn the feature on. Main thread.
     */
    fun ensureZbePrompter() {
        if (zbePrompter != null || !zbeSettings.settings.value.enabled) return
        zbePrompter = ZbePrompter(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = zbeSettings.settings,
            repository = zbeData.repository,
            state = navigation.state,
            route = navigation.route,
            profile = { navigation.tripProfile },
            speaker = ZbeAheadSpeaker(
                VoiceModule.guide(this), VoiceModule.settings(this).settings,
                mode = { zbeSettings.settings.value.promptMode },
                maneuverImminent = { navigation.state.value?.let { ManeuverGuard.blocksVoice(it.nextManeuver?.distanceMeters, it.speedMps) } ?: false },
                player = com.alforjadigital.ultimatemaps.voice.AndroidAlertChimePlayer(this),
            ),
            bannerState = zbeBanner,
        ).also { it.start() }
    }

    private fun cameraAsset(): CameraAsset? =
        (regions.catalogState as? CatalogState.Loaded)?.catalog?.cameras?.let { CameraAsset(it.url, it.sizeBytes, it.sha256) }

    /**
     * Public-transport timetables (theoretical routes): per-city indexes listed in the catalog's optional `transit` block,
     * downloaded only when the user presses Download in Maps, through [networkPolicy]. Absent-tolerant.
     */
    val transit: com.alforjadigital.ultimatemaps.transit.TransitRepository by lazy {
        val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "transit-io").also { it.isDaemon = true } }
        com.alforjadigital.ultimatemaps.transit.TransitRepository(
            manager = com.alforjadigital.ultimatemaps.core.transit.TransitDataManager(File(filesDir, "transit"), policy, { java.time.LocalDate.now() }),
            catalogAssets = { (regions.catalogState as? CatalogState.Loaded)?.catalog?.transit.orEmpty() },
            io = io,
        ).also { io.execute { it.refresh() } }
    }

    /** Live traffic incidents and V16 beacons: explicit opt-in, one national file through [networkPolicy], cached with a TTL. */
    val incidents: IncidentDataManager by lazy {
        IncidentDataManager(cameraSettings, policy, policy::addEndpoint, policy::removeEndpoint, IncidentCache(File(filesDir, "incidents")))
    }

    /** The visual alert ahead (chip on the map and the navigation screen); created with the app so the screens can observe it before any switch is on. */
    val alertBanner = AlertBannerTracker()

    /**
     * The temporary banner for incidents on the route ahead; created with the app (like [alertBanner]) so the navigation
     * screen can observe it before any switch is on. It reads the incident repository only when a position arrives.
     */
    val incidentBanner = IncidentBannerMachine({ incidents.repository }, { cameraSettings.settings.value }, System::currentTimeMillis)

    /** The phone's compass (rotation-vector sensor): where the GPS has no course (standing, slow). Declination from the last known place. */
    @Volatile var lastKnownPlace: com.alforjadigital.ultimatemaps.core.geo.LatLon? = null
    val headingSource: com.alforjadigital.ultimatemaps.core.map.HeadingSource by lazy {
        com.alforjadigital.ultimatemaps.location.AndroidHeadingSource(this, place = { lastKnownPlace })
    }

    /** What the alert warner has seen (counts and ages only); shown in Settings, About, Diagnostics. */
    val alertStats = com.alforjadigital.ultimatemaps.core.cameras.AlertStats()

    /** Alerts ahead (cameras, zones, incidents): route-based while navigating, free-driving while the app is on screen. */
    val cameraAlerts: CameraAlerts by lazy {
        val voice by lazy {
            AlertVoice(
                VoiceModule.guide(this), VoiceModule.settings(this).settings,
                maneuverImminent = { navigation.state.value?.let { ManeuverGuard.blocksVoice(it.nextManeuver?.distanceMeters, it.speedMps) } ?: false },
                modeFor = { cameraSettings.settings.value.modeFor(it) },
                alertsMuted = { cameraSettings.settings.value.alertsMuted },
                player = com.alforjadigital.ultimatemaps.voice.AndroidAlertChimePlayer(this),
            )
        }
        CameraAlerts(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = cameraSettings,
            cameras = cameraData.repository,
            incidents = incidents.repository,
            navigation = navigation,
            location = {
                com.alforjadigital.ultimatemaps.platform.PlatformServices.locationSource(this).also { alertStats.source = it.javaClass.simpleName }
            },
            stats = alertStats,
            hasLocationPermission = {
                checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            },
            onAlert = { voice.onAlert(it) },
            banner = alertBanner,
            incidentBanner = incidentBanner,
        )
    }

    /** How many of our screens are being looked at: the activities on the phone, and the car's. */
    private val screens = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var alertsStarted = false

    /**
     * Starts the camera/incident alerts the first time a switch is on (idempotent). Kept lazy so the cold start does not
     * build the navigation controller for users who never turn these features on. Call from the main thread.
     */
    fun ensureCameraAlerts() {
        if (alertsStarted || !cameraSettings.settings.value.anything) return
        alertsStarted = true
        cameraAlerts.start()
        cameraAlerts.onForeground(screens.value > 0)
        // Beacons and accidents come and go: on a long drive the list must not stay the one of the start. It is only downloaded
        // when older than the interval the user chose.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            combine(screens, navigation.state) { n, nav -> n > 0 || nav != null }.distinctUntilChanged().collectLatest { inUse ->
                while (inUse) {
                    incidents.onForeground()
                    delay(INCIDENT_CHECK_MILLIS)
                }
            }
        }
    }

    /** The location permission was answered or the switches changed outside the camera settings: re-evaluates the free-driving alerts. */
    fun refreshCameraAlerts() {
        if (alertsStarted) cameraAlerts.refreshFree()
    }

    /**
     * The one navigation in progress (see `docs/phase2/robustness.md`). It lives in the main process, outlives the
     * activity, and is kept running by [com.alforjadigital.ultimatemaps.nav.NavigationService]. Its saved state is private and
     * expires on its own, so a process killed by the system can resume.
     */
    val navigation: NavigationController by lazy { newNavigation() }

    /** The last trips, only if the user turned it on (Settings > Navigation). */
    val tripLog: com.alforjadigital.ultimatemaps.nav.TripLog by lazy {
        com.alforjadigital.ultimatemaps.nav.TripLog(
            dir = File(noBackupFilesDir, "trips"),
            enabled = { VoiceModule.settings(this).settings.value.recordTrips },
            writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mapas-trip-log").apply { isDaemon = true } },
        )
    }

    private fun newNavigation(): NavigationController {
        return NavigationController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            location = TapLocationSource(navLocation) { fix ->
                if (!navLocation.isSimulated) {
                    recording.onFix(fix)
                    tripLog.onFix(fix, navigation.state.value)
                }
            },
            store = NavStateStore(File(noBackupFilesDir, "navigation/state.bin")),
            environment = SimulationAwareEnvironment(AndroidNavEnvironment(this), navLocation),
            routes = CoreRouteProvider(this),
            // Tunnels learned from signal losses on this device; in memory only (see docs/phase2/tunnel-positioning.md).
            tunnelSpans = LearnedTunnelStore(),
            // Accelerometer stop/go, registered only while a known tunnel is being crossed without GPS (Settings > Navigation).
            stopGo = com.alforjadigital.ultimatemaps.nav.AndroidStopGoSignal(
                source = com.alforjadigital.ultimatemaps.nav.SensorManagerSampleSource(this),
                enabled = { VoiceModule.settings(this).settings.value.motionSensorsInTunnels },
            ),
        )
    }

    /**
     * Track recording (RF-08 follow-up): fixes come from the map screen and from the navigation (which keeps running
     * in the foreground service), the points go to a private journal that is stored as a track on Stop. See
     * `docs/decisions.md`.
     */
    val recording: RecordingController by lazy {
        val places = lazy { openPlacesService(this) }
        RecordingController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            serial = Dispatchers.IO.limitedParallelism(1),
            recorder = TrackRecorder(
                journal = FileTrackJournal(File(noBackupFilesDir, "recording/current.journal")),
                store = { name, notes, segments, createdAt -> places.value.trackStore().save(name, notes, segments, createdAt) },
                name = { start -> getString(R.string.recording_track_name, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(start))) },
            ),
            settings = PrefsRecordingSettings(this),
            admin = { places.value.deleteRecordedTracks() },
        )
    }

    /** The navigation's location: the real one, or the simulated walk while a route simulation runs (RF-05). */
    private val navLocation: SwitchableLocationSource by lazy { SwitchableLocationSource(com.alforjadigital.ultimatemaps.platform.PlatformServices.locationSource(this)) }

    /**
     * The model of the navigation screen (start, stop, simulate, resume, arrival summary). Lives with the application
     * so the screen survives the activity. The voice plugs in with [NavScreenController.addSink] ([VoiceNavSink]).
     */
    val navScreen: NavScreenController by lazy {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        NavScreenController(
            scope = scope,
            controller = navigation,
            simulation = NavSimulation(scope, navLocation),
            location = navLocation,
            service = AndroidNavServiceControl(this),
            prefs = SharedNavUiPrefs(this),
            settings = com.alforjadigital.ultimatemaps.voice.VoiceModule.settings(this), // the 2D/3D choice lives with the navigation settings
            cameraSettings = cameraSettings,
            traffic = trafficProvider,
            reroutes = CoreRouteProvider(this),
        ).also {
            it.addSink(VoiceNavSink(this))
            it.addSink(tripLog)
            it.addSink(AlertNavSink { if (alertsStarted) cameraAlerts else null })
        }
    }

    /** How the step-by-step public-transport trip announces boarding, changes and getting off (Settings > Navigation). */
    val transitTripSettings: com.alforjadigital.ultimatemaps.transit.follow.TransitTripSettingsStore by lazy {
        com.alforjadigital.ultimatemaps.transit.follow.PrefsTransitTripSettings(this)
    }

    /**
     * Cercanías real time (opt-in, off by default): Renfe's GTFS-RT delays for the itinerary cards and the live follower. While
     * the switch is off nothing here connects and the host is not even in the policy. Asking is always through [networkPolicy].
     */
    val cercaniasRealTime: com.alforjadigital.ultimatemaps.transit.CercaniasRealTime by lazy {
        com.alforjadigital.ultimatemaps.transit.CercaniasRealTime(
            settings = transitTripSettings,
            addEndpoint = policy::addEndpoint,
            removeEndpoint = policy::removeEndpoint,
            repository = com.alforjadigital.ultimatemaps.core.transit.rt.RealTimeRepository(com.alforjadigital.ultimatemaps.core.transit.rt.HttpRealTimeFetcher(policy)),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    /**
     * The step-by-step public-transport trip (see `docs/phase2/transit.md`): the follower over its own location source, the
     * saved state (private, 3 h expiry), the prompts through the navigation voice, and the model of its screen. Kept running
     * in the background by [com.alforjadigital.ultimatemaps.transit.follow.TransitTripService]. Re-planning only runs when the user presses
     * Re-plan: it asks the installed transit index for a trip from the current position.
     */
    /** The system's movement hint for the transit trip (activity recognition in the `play` flavor, none in `foss`). */
    val movementHint: com.alforjadigital.ultimatemaps.core.map.MovementHint by lazy { com.alforjadigital.ultimatemaps.platform.PlatformServices.movementHint(this) }

    /** The movement permission was just granted while a trip runs: start listening to the hint now. */
    fun transitTripRestartHint() {
        if (transitTrip.ui.value.active) movementHint.start()
    }

    val transitTrip: com.alforjadigital.ultimatemaps.transit.follow.TransitTripHost by lazy {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val replanner = com.alforjadigital.ultimatemaps.core.transit.follow.TransitReplanner { from, to, at ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val ready = transit.lookup(from, to) as? com.alforjadigital.ultimatemaps.transit.TransitLookup.Ready
                // the same mode chips and walking limits as the route panel
                val options = transitTripSettings.planOptions()
                (ready?.service?.plan(from, to, at, options = options) as? com.alforjadigital.ultimatemaps.core.transit.TransitPlan.Found)?.itineraries?.firstOrNull()
            }
        }
        val controller = com.alforjadigital.ultimatemaps.core.transit.follow.TransitTripController(
            scope = scope,
            location = com.alforjadigital.ultimatemaps.platform.PlatformServices.locationSource(this),
            movementHint = movementHint,
            geofencer = com.alforjadigital.ultimatemaps.platform.PlatformServices.geofencer(this),
            store = com.alforjadigital.ultimatemaps.core.transit.follow.TransitTripStore(File(noBackupFilesDir, "transit/trip.bin")),
            replanner = replanner,
            realTime = cercaniasRealTime,
        )
        val navSettings = VoiceModule.settings(this)
        val speaker = com.alforjadigital.ultimatemaps.transit.follow.TransitTripSpeaker(
            guide = VoiceModule.guide(this),
            settings = navSettings.settings,
            mode = { transitTripSettings.promptMode.value },
            player = com.alforjadigital.ultimatemaps.voice.AndroidAlertChimePlayer(this),
        )
        com.alforjadigital.ultimatemaps.transit.follow.TransitTripHost(
            scope, controller, com.alforjadigital.ultimatemaps.transit.follow.AndroidTripServiceControl(this), SharedNavUiPrefs(this), navSettings, speaker,
            realTime = cercaniasRealTime,
        )
    }

    override fun onCreate() {
        super.onCreate()
        // Local diagnostic notes of an uncaught exception (class and stack only; Settings, About shows them). Each process
        // writes its own file, and the previous handler still ends the process as before.
        if (isMainProcess()) {
            com.alforjadigital.ultimatemaps.diagnostics.Diagnostics.notes(this).installAsUncaughtHandler()
        } else {
            com.alforjadigital.ultimatemaps.diagnostics.Diagnostics.coreNotes(this).installAsUncaughtHandler()
        }
        // The native core runs in its own process (`:core`), which also creates an Application: it must not start
        // the main process's housekeeping.
        if (!isMainProcess()) return
        // Offline mode is a persisted privacy setting: it must hold before anything can connect.
        policy.offlineMode = getSharedPreferences(RegionsController.PREFS, MODE_PRIVATE).getBoolean(RegionsController.KEY_OFFLINE, false)
        // Rebuild maps-core/<version>/ (links to the installed .mwm) for the search core; files only, off the main thread.
        Thread({ runCatching { CoreLinks.sync(this) } }, "mapas-core-links").start()
        // Online search (play flavor): only lists the geocoder host while its switch is on; no connection here.
        syncOnlineSearchEndpoint()
        syncTrafficEndpoint()
        // Petrol stations: only registers the host (when enabled) and reads the local cache; no connection here.
        fuel.start()
        // Cercanias real time: only follows its switch (and lists the Renfe host while it is on); no connection here.
        cercaniasRealTime.start()
        // Cameras and incidents: only read local caches and follow the switches; nothing connects here.
        cameraData.start()
        chargerData.start()
        zbeData.start()
        // Hours of the shops: only the local file; it is renewed when something else reads the catalog.
        shopData.start()
        regions.onCatalogFetched = shopData::onCatalog
        bikeShareData.start()
        bikeAvailability.start()
        // Weather alerts: only follows the switch and the key (lists the AEMET host while both are in place); no connection unless both are.
        weatherAlerts.start()
        routeData.start()
        incidents.start()
        ensureCameraAlerts()
        ensureZbePrompter()
        // Points an interrupted recording left in its journal become a track (off the main thread, on the recorder's queue).
        recording.recoverInterrupted()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                onScreenShown()
            }
            override fun onActivityStopped(activity: Activity) {
                onScreenHidden()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** An activity or the car's screen came up. The first one refreshes what is enabled and older than its interval. Main thread. */
    fun onScreenShown() {
        if (screens.value++ > 0) return
        fuel.onForeground()
        cameraData.onForeground()
        chargerData.onForeground()
        zbeData.onForeground()
        bikeShareData.onForeground()
        weatherAlerts.ensureFresh()
        routeData.onForeground()
        incidents.onForeground()
        ensureCameraAlerts()
        ensureZbePrompter()
        if (alertsStarted) cameraAlerts.onForeground(true)
    }

    fun onScreenHidden() {
        if (--screens.value == 0 && alertsStarted) cameraAlerts.onForeground(false)
    }

    private fun isMainProcess(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 28) getProcessName() == packageName else true

    private companion object {
        const val INCIDENT_CHECK_MILLIS = 60_000L
    }
}
