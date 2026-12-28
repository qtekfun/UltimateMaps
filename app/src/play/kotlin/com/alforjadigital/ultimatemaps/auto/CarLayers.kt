package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.MapasApp
import com.alforjadigital.ultimatemaps.map.BikeMapLayer
import com.alforjadigital.ultimatemaps.map.ChargerMapLayer
import com.alforjadigital.ultimatemaps.map.FuelMapLayer
import com.alforjadigital.ultimatemaps.map.HazardMapLayer
import com.alforjadigital.ultimatemaps.map.MapLibreEngine
import com.alforjadigital.ultimatemaps.map.TrafficMapLayer
import com.alforjadigital.ultimatemaps.map.TrailMapLayer
import com.alforjadigital.ultimatemaps.zbe.ZbeMapLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The phone's own layers over the car's map: the same data and the same switches, so both always show the same things. Main thread. */
internal class CarLayers(app: MapasApp, scope: CoroutineScope, private val map: MapLibreEngine) {
    private val traffic = TrafficMapLayer(
        scope, Dispatchers.IO, app.trafficProvider, { app.trafficProvider.enabled && app.trafficSettings.mapLayer }, map::showTraffic,
    )
    private val hazards = HazardMapLayer(
        scope, Dispatchers.Default, app.cameraData.repository, app.incidents.repository, app.cameraSettings.settings, map::showHazards,
    )
    private val zones = ZbeMapLayer(scope, app.zbeData.repository, app.zbeSettings.settings, map::showLowEmissionZones)
    private val fuel = FuelMapLayer(scope, Dispatchers.Default, app.fuel.repository, app.fuelSettings.settings, map::showFuel)
    private val chargers = ChargerMapLayer(scope, Dispatchers.Default, app.chargerData.repository, app.chargerSettings.settings, map::showChargers)
    private val bikes = BikeMapLayer(scope, Dispatchers.Default, app.bikeShareData.repository, app.bikeShareSettings.settings, map::showBikeStations)
    private val trails = TrailMapLayer(scope, Dispatchers.Default, app.routeData.repository, app.routeSettings.settings, map::showTrails)

    fun start() {
        map.setViewportListener { bounds, zoom ->
            traffic.onViewport(bounds, zoom)
            hazards.onViewport(bounds, zoom)
            fuel.onViewport(bounds, zoom)
            chargers.onViewport(bounds, zoom)
            bikes.onViewport(bounds, zoom)
            trails.onViewport(bounds, zoom)
        }
        traffic.start()
        hazards.start()
        zones.start()
        fuel.start()
        chargers.start()
        bikes.start()
        trails.start()
    }

    fun stop() {
        map.setViewportListener(null)
        traffic.stop()
        hazards.stop()
        zones.stop()
        fuel.stop()
        chargers.stop()
        bikes.stop()
        trails.stop()
    }
}
