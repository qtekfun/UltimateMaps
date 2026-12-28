package com.alforjadigital.ultimatemaps.map

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.map.CameraState
import com.alforjadigital.ultimatemaps.core.map.CameraStateStore
import com.alforjadigital.ultimatemaps.core.map.MapEngine
import com.alforjadigital.ultimatemaps.core.map.MapTheme
import com.alforjadigital.ultimatemaps.core.map.TrackLine
import com.alforjadigital.ultimatemaps.core.map.TrailLine
import com.alforjadigital.ultimatemaps.core.map.TransitMapLeg
import com.alforjadigital.mapcore.MapEngineOptions
import com.alforjadigital.mapcore.UltimateMapEngine
import java.io.File
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionVerticalGradient
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconPitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.visibility
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import com.alforjadigital.ultimatemaps.core.map.ZoneShape
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import android.graphics.RectF
import com.alforjadigital.ultimatemaps.core.map.BikePin
import com.alforjadigital.ultimatemaps.core.map.ChargerPin
import com.alforjadigital.ultimatemaps.core.map.FuelPin
import com.alforjadigital.ultimatemaps.core.map.HazardLine
import com.alforjadigital.ultimatemaps.core.map.HazardKind
import com.alforjadigital.ultimatemaps.core.map.HazardPin
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import com.alforjadigital.ultimatemaps.core.map.GeoBounds
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.symbolSortKey
import org.maplibre.android.style.layers.PropertyFactory.textAnchor
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.android.style.layers.PropertyFactory.textOptional
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * [MapEngine] on MapLibre Native reading local PMTiles (spike option C render path).
 *
 * Render-loop discipline: no listener is registered on per-frame callbacks. The only callback is
 * camera-idle (end of a gesture/animation), which saves the camera and updates the compass. The
 * user-position and pin overlays update at GNSS rate or on demand, never per frame.
 * Performance of this class has not been measured (no device available).
 */
class MapLibreEngine(
    context: Context,
    private val files: MapFiles,
    private val store: CameraStateStore,
    initialTheme: MapTheme,
    private val onCameraIdle: (CameraState) -> Unit = {},
    /** Draws into a TextureView instead of a SurfaceView: needed inside another window's surface (the car screen). */
    textureMode: Boolean = false,
    /** Enlarges the markers of cameras and incidents, for a screen read at a glance from further away (the car). */
    private val hazardScale: Float = 1f,
) : MapEngine, DefaultLifecycleObserver {

    private val main = Handler(Looper.getMainLooper())
    private var map: MapLibreMap? = null
    private var theme = initialTheme
    private var loadedTheme: MapTheme? = null
    private var loadedTiles: String? = null
    private var pendingUser: LatLon? = null
    private var pendingPin: LatLon? = null
    private var pendingMarkers: List<LatLon> = emptyList()
    private var pendingCamera: CameraState? = null
    private var lastIdle: CameraState
    private var closed = false
    private var pendingRoute: List<LatLon> = emptyList()
    private var routeFit = false
    private var tapListener: ((LatLon) -> Unit)? = null
    private var routeSource: GeoJsonSource? = null
    private var pendingAlternatives: List<List<LatLon>> = emptyList()
    private var alternativesSource: GeoJsonSource? = null
    private var pendingTransit: List<TransitMapLeg> = emptyList()
    private var transitFit = false
    private var transitSource: GeoJsonSource? = null
    private var pendingCategory: List<LatLon> = emptyList()
    private var categoryFit = false
    private var categorySource: GeoJsonSource? = null
    private var pendingTracks: List<TrackLine> = emptyList()
    private var tracksSource: GeoJsonSource? = null
    private var pendingFuel: List<FuelPin> = emptyList()
    private var fuelSource: GeoJsonSource? = null
    private var fuelTapListener: ((String) -> Unit)? = null
    private var pendingZones: List<ZoneShape> = emptyList()
    private var zoneSource: GeoJsonSource? = null
    private var pendingChargers: List<ChargerPin> = emptyList()
    private var chargerSource: GeoJsonSource? = null
    private var chargerTapListener: ((String) -> Unit)? = null
    private var pendingBikes: List<BikePin> = emptyList()
    private var bikeSource: GeoJsonSource? = null
    private var bikeTapListener: ((String) -> Unit)? = null
    private var pendingTrails: List<TrailLine> = emptyList()
    private var trailSource: GeoJsonSource? = null
    private var pendingTraffic: String? = null
    private var trafficSource: GeoJsonSource? = null
    private var trailTapListener: ((Int, LatLon) -> Unit)? = null
    private var pendingHazardPins: List<HazardPin> = emptyList()
    private var pendingHazardLines: List<HazardLine> = emptyList()
    private var hazardPinSource: GeoJsonSource? = null
    private var hazardLineSource: GeoJsonSource? = null
    private var hazardTapListener: ((String) -> Unit)? = null
    private var viewportListener: ((GeoBounds, Double) -> Unit)? = null
    private var gestureListener: (() -> Unit)? = null
    private val extraGestureListeners = mutableListOf<() -> Unit>()
    private var originSource: GeoJsonSource? = null
    private var pendingOrigin: LatLon? = null
    private var heading: Float? = null
    private var buildings3d = false

    // Sources belong to one style: they are recreated on every style load (day/night switch).
    private var userSource: GeoJsonSource? = null
    private var pinSource: GeoJsonSource? = null
    private var markersSource: GeoJsonSource? = null
    private var parkingSource: GeoJsonSource? = null
    private var pendingParking: LatLon? = null

    /**
     * The shared viewer (ultimate-mapcore, AGPL-3.0): it owns the [MapView], its lifecycle, the style loading and the
     * camera-idle, camera-gesture and tap callbacks. This class stays the adapter that turns the app's [MapEngine]
     * contract into it and keeps every overlay layer. Its own packaged style and core layers are switched off (see [MapEngineOptions]).
     */
    private val core = UltimateMapEngine(
        context, File(context.filesDir, "maps"),
        MapEngineOptions(
            autoLoadStyle = false, // our generated style is the only one; nothing packaged is loaded or copied
            addCoreLayers = false, // the viewer's own empty route, marker and user layers: every overlay here is ours
            mapOptions = MapLibreMapOptions.createFromAttributes(context)
                .textureMode(textureMode)
                .attributionEnabled(false) // we draw our own always-visible OSM attribution (RF-13)
                .logoEnabled(false)
                .compassEnabled(false),
        ),
    )

    /** The view to host (the viewer's). The saved camera is applied as soon as the map exists, before any style loads. */
    val view: MapView get() = core.view

    /** Metrics of the style being loaded, logged when it is up. */
    private var styleT0 = 0L
    private var styleBuildMs = 0L
    private var styleBuilt: MultiRegionStyle.Result? = null
    private var styleTheme: MapTheme = initialTheme

    init {
        val initial = store.load() ?: CameraState.DEFAULT
        lastIdle = initial
        core.onCreate(null)
        core.onCameraIdle { map?.let { onIdle(it) } }
        core.onCameraGesture {
            // A framing still waiting for its source (style loading) must not take the camera from the user later.
            routeFit = false
            transitFit = false
            categoryFit = false
            gestureListener?.invoke()
            extraGestureListeners.forEach { it() }
        }
        core.onMapTap { handleTap(LatLng(it.lat, it.lon)) }
        core.onMapReady { _, style -> onStyleLoaded(style) }
        // Queued after the viewer's own callback, so its map exists.
        view.getMapAsync { m ->
            map = m
            m.setMaxPitchPreference(MAX_PITCH) // the navigation's 3D view tilts up to 60 degrees
            m.moveCamera(CameraUpdateFactory.newCameraPosition((pendingCamera ?: initial).toPosition()))
            pendingCamera = null
            loadStyle()
        }
    }

    // --- MapEngine ---

    override fun setCamera(center: LatLon, zoom: Double) {
        val m = map
        val state = CameraState(center, zoom, lastIdle.bearing, lastIdle.tilt)
        if (m == null) pendingCamera = state else m.moveCamera(CameraUpdateFactory.newCameraPosition(state.toPosition()))
    }

    override fun camera(): Pair<LatLon, Double> = lastIdle.let { it.center to it.zoom }

    override fun cameraState(): CameraState = map?.cameraPosition?.toState() ?: lastIdle

    override fun animateTo(state: CameraState, durationMillis: Int) {
        val m = map
        if (m == null) {
            pendingCamera = state
        } else if (durationMillis <= 0) {
            m.moveCamera(CameraUpdateFactory.newCameraPosition(state.toPosition()))
        } else {
            m.animateCamera(CameraUpdateFactory.newCameraPosition(state.toPosition()), durationMillis)
        }
    }

    /** Moves the view by hand, for a screen whose gestures do not reach the map view (the car): the content follows the finger. */
    fun panBy(dx: Float, dy: Float) {
        map?.scrollBy(dx, dy)
    }

    /** Zooms by [levels] around ([x], [y]) in pixels, or around the centre. */
    fun zoomBy(levels: Double, x: Float? = null, y: Float? = null) {
        val m = map ?: return
        val step = if (x == null || y == null) CameraUpdateFactory.zoomBy(levels)
        else CameraUpdateFactory.zoomBy(levels, android.graphics.Point(x.toInt(), y.toInt()))
        m.moveCamera(step)
    }

    override fun resetNorth() {
        val m = map ?: return
        val p = m.cameraPosition
        val north = CameraPosition.Builder(p).bearing(0.0).tilt(0.0).padding(0.0, 0.0, 0.0, 0.0).build()
        m.animateCamera(CameraUpdateFactory.newCameraPosition(north), 300)
    }

    override fun setTheme(theme: MapTheme) {
        if (this.theme == theme && loadedTheme == theme) return
        this.theme = theme
        if (map != null) loadStyle()
    }

    override fun showUserLocation(point: LatLon?, accuracyMeters: Float?) {
        pendingUser = point
        pushUser()
    }

    override fun setUserHeading(degrees: Float?) {
        val wasArrow = heading != null
        heading = degrees?.takeIf { it.isFinite() }
        if (wasArrow != (heading != null)) applyUserMode()
    }

    /** The plain dot when there is no heading, the arrow when there is: only one of the two layers is visible. */
    private fun applyUserMode() {
        val style = map?.style ?: return
        val arrow = heading != null
        style.getLayer(USER_LAYER)?.setProperties(visibility(if (arrow) Property.NONE else Property.VISIBLE))
        style.getLayer(USER_ARROW_LAYER)?.setProperties(visibility(if (arrow) Property.VISIBLE else Property.NONE))
    }

    private fun pushUser() {
        val source = userSource ?: return
        if (map == null) return
        val point = pendingUser
        if (point == null) {
            idleFilter.reset()
            source.setGeoJson(EMPTY_COLLECTION)
            return
        }
        val now = SystemClock.uptimeMillis()
        // The idle map: a standing phone's GPS wobbles by a few metres and its compass by a few degrees (see [IdleMarkerFilter]).
        if (!idleFilter.shouldShow(point, heading ?: 0f, now, navigating = navigating)) return
        source.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)).apply { addNumberProperty(USER_BEARING, heading ?: 0f) },
        )
    }

    private val idleFilter = IdleMarkerFilter()

    /** A navigation is on screen: every marker change goes to the map (see [IdleMarkerFilter]). */
    private var navigating = false

    override fun setNavigating(enabled: Boolean) {
        navigating = enabled
    }

    override fun setBuildings3d(enabled: Boolean) {
        buildings3d = enabled
        applyBuildings()
    }

    /** Removes the extrusion layers and, when wanted, adds one per region source below the first symbol layer of the style. */
    private fun applyBuildings() {
        val style = map?.style ?: return
        style.layers.filter { Buildings3d.isOurs(it.id) }.forEach { style.removeLayer(it) }
        if (!buildings3d) return
        val specs = Buildings3d.specs(style.sources.map { it.id }, theme == MapTheme.DARK)
        if (specs.isEmpty()) return
        val anchor = Buildings3d.anchorLayerId(style.layers.map { Buildings3d.LayerInfo(it.id, it is SymbolLayer) })
        for (spec in specs) {
            val layer = FillExtrusionLayer(spec.id, spec.sourceId).apply {
                sourceLayer = Buildings3d.SOURCE_LAYER
                minZoom = spec.minZoom
                setFilter(Expression.any(*Buildings3d.KINDS.map { Expression.eq(Expression.get("kind"), Expression.literal(it)) }.toTypedArray()))
                setProperties(
                    fillExtrusionColor(spec.color),
                    fillExtrusionOpacity(spec.opacity),
                    fillExtrusionVerticalGradient(false),
                    fillExtrusionHeight(Expression.coalesce(Expression.get("height"), Expression.literal(spec.fallbackHeightMeters))),
                    fillExtrusionBase(Expression.coalesce(Expression.get("min_height"), Expression.literal(0f))),
                )
            }
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
    }

    override fun showPin(point: LatLon?) {
        pendingPin = point
        pushOverlay(pinSource, point)
    }

    override fun showParking(point: LatLon?) {
        pendingParking = point
        pushOverlay(parkingSource, point)
    }

    override fun showMarkers(points: List<LatLon>) {
        pendingMarkers = points
        pushMarkers()
    }

    private fun pushMarkers() {
        val source = markersSource ?: return
        if (map == null) return
        source.setGeoJson(
            org.maplibre.geojson.FeatureCollection.fromFeatures(
                pendingMarkers.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) },
            ),
        )
    }

    // --- Route preview ---

    override fun showRoute(points: List<LatLon>, fit: Boolean) {
        pendingRoute = points
        routeFit = fit
        pushRoute()
    }

    override fun showTracks(tracks: List<TrackLine>) {
        pendingTracks = tracks
        pushTracks()
    }

    private fun pushTracks() {
        val source = tracksSource ?: return
        if (map == null) return
        source.setGeoJson(TrackFeatures.collection(pendingTracks))
    }

    /** Imported tracks: a thin translucent casing plus the coloured line, under the route and the markers. */
    private fun addTracksLayer(style: Style, dark: Boolean) {
        val source = GeoJsonSource(TRACKS_SOURCE).also { tracksSource = it }
        style.addSource(source)
        style.addLayer(
            LineLayer(TRACKS_CASING_LAYER, TRACKS_SOURCE).withProperties(
                lineColor(if (dark) 0xFF1C1C1E.toInt() else WHITE), lineWidth(routeWidth(TRACKS_CASING_EXTRA - 2f)),
                lineOpacity(0.7f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        style.addLayer(
            LineLayer(TRACKS_LAYER, TRACKS_SOURCE).withProperties(
                lineColor(Expression.toColor(Expression.get(TrackFeatures.COLOR))), lineWidth(routeWidth(-2f)),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        pushTracks()
    }

    override fun clearRoute() {
        showRouteOrigin(null)
        showRoute(emptyList(), fit = false)
    }

    override fun showRouteOrigin(point: LatLon?) {
        pendingOrigin = point
        pushOverlay(originSource, point)
    }

    override fun showAlternativeRoutes(routes: List<List<LatLon>>) {
        pendingAlternatives = routes
        pushAlternatives()
    }

    private fun pushAlternatives() {
        val source = alternativesSource ?: return
        if (map == null) return
        val lines = pendingAlternatives.filter { it.size >= 2 }
        if (lines.isEmpty()) {
            source.setGeoJson(EMPTY_COLLECTION)
            return
        }
        source.setGeoJson(
            Feature.fromGeometry(
                org.maplibre.geojson.MultiLineString.fromLngLats(lines.map { l -> l.map { Point.fromLngLat(it.lon, it.lat) } }),
            ),
        )
    }

    override fun showTransitItinerary(legs: List<TransitMapLeg>, fit: Boolean) {
        pendingTransit = legs
        transitFit = fit
        pushTransit()
    }

    private fun pushTransit() {
        val source = transitSource ?: return
        if (map == null) return
        val legs = pendingTransit.filter { it.points.size >= 2 }
        if (legs.isEmpty()) {
            source.setGeoJson(EMPTY_COLLECTION)
            return
        }
        source.setGeoJson(
            org.maplibre.geojson.FeatureCollection.fromFeatures(
                legs.map { leg ->
                    Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(leg.points.map { Point.fromLngLat(it.lon, it.lat) })).also {
                        it.addStringProperty(TRANSIT_COLOR, "#%06X".format(leg.color and 0xFFFFFF))
                        it.addBooleanProperty(TRANSIT_DASHED, leg.dashed)
                    }
                },
            ),
        )
        if (transitFit) {
            transitFit = false
            val d = view.resources.displayMetrics.density
            fitPoints(legs.flatMap { it.points }, (40 * d).toInt(), (80 * d).toInt(), (40 * d).toInt(), (300 * d).toInt(), 600)
        }
    }

    /** Transit itinerary: white casing, solid line-coloured rides and dashed walking legs, under the markers. */
    private fun addTransitLayer(style: Style, dark: Boolean) {
        val source = GeoJsonSource(TRANSIT_SOURCE).also { transitSource = it }
        style.addSource(source)
        style.addLayer(
            LineLayer(TRANSIT_CASING_LAYER, TRANSIT_SOURCE).withProperties(
                lineColor(if (dark) 0xFF1C1C1E.toInt() else WHITE), lineWidth(routeWidth(ROUTE_CASING_EXTRA)),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(Expression.eq(Expression.get(TRANSIT_DASHED), false)),
        )
        style.addLayer(
            LineLayer(TRANSIT_LAYER, TRANSIT_SOURCE).withProperties(
                lineColor(Expression.toColor(Expression.get(TRANSIT_COLOR))), lineWidth(routeWidth(0f)),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(Expression.eq(Expression.get(TRANSIT_DASHED), false)),
        )
        style.addLayer(
            LineLayer(TRANSIT_WALK_LAYER, TRANSIT_SOURCE).withProperties(
                lineColor(Expression.toColor(Expression.get(TRANSIT_COLOR))), lineWidth(routeWidth(-1f)),
                lineDasharray(arrayOf(1f, 1.5f)), lineCap(Property.LINE_CAP_BUTT), lineJoin(Property.LINE_JOIN_ROUND),
            ).withFilter(Expression.eq(Expression.get(TRANSIT_DASHED), true)),
        )
        pushTransit()
    }

    override fun showCategoryPins(points: List<LatLon>, fit: Boolean) {
        pendingCategory = points
        categoryFit = fit
        pushCategory()
    }

    private fun pushCategory() {
        val source = categorySource ?: return
        if (map == null) return
        source.setGeoJson(
            org.maplibre.geojson.FeatureCollection.fromFeatures(
                pendingCategory.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) },
            ),
        )
        if (categoryFit && pendingCategory.isNotEmpty()) {
            categoryFit = false
            val d = view.resources.displayMetrics.density
            // The bottom sheet covers roughly the lower half of the screen while the results are listed.
            if (pendingCategory.size >= 2) fitPoints(pendingCategory, (40 * d).toInt(), (80 * d).toInt(), (40 * d).toInt(), (300 * d).toInt(), 600)
        }
    }

    override fun frameRoute(points: List<LatLon>, padding: CameraPadding) {
        if (points.isEmpty()) return
        fitPoints(points, padding.left, padding.top, padding.right, padding.bottom, 700)
    }

    /** Animates to a flat north-up camera showing [points] inside the pixel margins, with NO camera padding left over. */
    private fun fitPoints(points: List<LatLon>, left: Int, top: Int, right: Int, bottom: Int, durationMillis: Int) {
        val m = map ?: return
        val padding = com.alforjadigital.ultimatemaps.core.map.CameraPadding(left.coerceAtLeast(0), top.coerceAtLeast(0), right.coerceAtLeast(0), bottom.coerceAtLeast(0))
        // The margins are folded into the position itself, so the camera padding of the navigation does not apply twice.
        val target = com.alforjadigital.ultimatemaps.core.map.RouteCameraFit.fit(
            points, view.width, view.height, padding, density = view.resources.displayMetrics.density.toDouble(),
        )?.let {
            CameraPosition.Builder().target(LatLng(it.center.lat, it.center.lon)).zoom(it.zoom).bearing(0.0).tilt(0.0)
                .padding(0.0, 0.0, 0.0, 0.0).build()
        } ?: run {
            // The view has no size yet: let MapLibre do it.
            val bounds = LatLngBounds.Builder().apply { points.forEach { include(LatLng(it.lat, it.lon)) } }.build()
            val fitted = runCatching { m.getCameraForLatLngBounds(bounds, intArrayOf(left, top, right, bottom), 0.0, 0.0) }.getOrNull() ?: return
            CameraPosition.Builder(fitted).padding(0.0, 0.0, 0.0, 0.0).build()
        }
        val update = CameraUpdateFactory.newCameraPosition(target)
        if (animationsDisabled()) m.moveCamera(update) else m.animateCamera(update, durationMillis)
    }

    /** True when the user turned system animations off ("remove animations" / animator scale 0): move instead of animate. */
    private fun animationsDisabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(view.context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    override fun setMapTapListener(listener: ((LatLon) -> Unit)?) {
        tapListener = listener
    }

    // --- Petrol stations (RF-15) ---

    override fun showFuel(pins: List<FuelPin>) {
        pendingFuel = pins
        pushFuel()
    }

    override fun setFuelTapListener(listener: ((String) -> Unit)?) {
        fuelTapListener = listener
    }

    // --- Low-emission zones ---

    override fun showLowEmissionZones(zones: List<ZoneShape>) {
        pendingZones = zones
        pushZones()
    }

    private fun pushZones() {
        val source = zoneSource ?: return
        if (map == null) return
        source.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingZones.map { z ->
                    Feature.fromGeometry(
                        org.maplibre.geojson.Polygon.fromLngLats(
                            z.rings.map { ring -> ring.map { Point.fromLngLat(it.lon, it.lat) } },
                        ),
                    )
                },
            ),
        )
    }

    // --- Hiking and cycling routes ---

    override fun showTrails(lines: List<TrailLine>) {
        pendingTrails = lines
        pushTrails()
    }

    override fun showTraffic(geoJson: String) {
        pendingTraffic = geoJson
        pushTraffic()
    }

    /** The string is parsed by MapLibre on its own worker; nothing is built here. */
    private fun pushTraffic() {
        val source = trafficSource ?: return
        if (map == null) return
        source.setGeoJson(pendingTraffic ?: com.alforjadigital.ultimatemaps.core.traffic.FlowGeoJson.EMPTY)
    }

    /** Live traffic: coloured lines under the tracks and the route, above the hiking routes. */
    private fun addTrafficLayer(style: Style) {
        style.addSource(GeoJsonSource(TrafficStyle.SOURCE).also { trafficSource = it })
        // One layer per level (a filter each), worst last so it is on top; slower levels are a little wider, not only another colour.
        for (level in 0..3) {
            val factor = if (level == 0) 1f else if (level == 1) 1.3f else 1.5f
            style.addLayer(
                LineLayer("${TrafficStyle.LAYER}-$level", TrafficStyle.SOURCE)
                    .withFilter(Expression.eq(Expression.get(TrafficStyle.LEVEL), level))
                    .withProperties(
                        lineColor(TrafficStyle.colorOf(level)),
                        lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), *TrafficStyle.WIDTH_STOPS.map { (z, w) -> Expression.stop(z, w * factor) }.toTypedArray())),
                        lineOpacity(0.85f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                    ),
            )
        }
        pushTraffic()
    }

    override fun setTrailTapListener(listener: ((Int, LatLon) -> Unit)?) {
        trailTapListener = listener
    }

    private fun pushTrails() {
        val source = trailSource ?: return
        if (map == null) return
        source.setGeoJson(
            FeatureCollection.fromFeatures(
                TrailStyle.drawable(pendingTrails).map { l ->
                    Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(l.points.map { Point.fromLngLat(it.lon, it.lat) })).apply {
                        val props = TrailStyle.properties(l)
                        addNumberProperty(TrailStyle.ID, props.getValue(TrailStyle.ID) as Int)
                        addNumberProperty(TrailStyle.LEVEL, props.getValue(TrailStyle.LEVEL) as Int)
                        addBooleanProperty(TrailStyle.CYCLING, props.getValue(TrailStyle.CYCLING) as Boolean)
                    }
                },
            ),
        )
    }

    /** Zones: a translucent amber fill and a dashed outline (the dashes tell it apart from a route without colour), under the route line. */
    private fun addZoneLayer(style: Style, dark: Boolean) {
        style.addSource(GeoJsonSource(ZBE_SOURCE).also { zoneSource = it })
        val color = if (dark) ZBE_COLOR_DARK else ZBE_COLOR_LIGHT
        style.addLayer(FillLayer(ZBE_FILL_LAYER, ZBE_SOURCE).withProperties(fillColor(color), fillOpacity(if (dark) 0.22f else 0.16f)))
        style.addLayer(
            LineLayer(ZBE_LINE_LAYER, ZBE_SOURCE).withProperties(
                lineColor(color), lineWidth(2f), lineOpacity(0.9f), lineDasharray(arrayOf(3f, 2f)),
                lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        pushZones()
    }

    /** Route lines go below everything the app draws (tracks, the route, markers); walking and cycling differ by dash. */
    private fun addTrailLayers(style: Style, dark: Boolean) {
        style.addSource(GeoJsonSource(TrailStyle.SOURCE).also { trailSource = it })
        fun width(extra: Float): Expression = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            *TrailStyle.WIDTH_STOPS.map { (z, w) -> Expression.stop(z, w + extra) }.toTypedArray(),
        )
        val color = Expression.match(
            Expression.get(TrailStyle.LEVEL),
            Expression.color(TrailStyle.colorOf(0)),
            Expression.stop(1, Expression.color(TrailStyle.colorOf(1))),
            Expression.stop(2, Expression.color(TrailStyle.colorOf(2))),
            Expression.stop(3, Expression.color(TrailStyle.colorOf(3))),
        )
        style.addLayer(
            LineLayer(TrailStyle.CASING_LAYER, TrailStyle.SOURCE).withProperties(
                lineColor(if (dark) 0xFF1C1C1E.toInt() else WHITE), lineWidth(width(1.6f)),
                lineOpacity(0.55f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        for ((id, cycling, dash) in listOf(
            Triple(TrailStyle.HIKING_LAYER, false, TrailStyle.HIKING_DASH),
            Triple(TrailStyle.CYCLING_LAYER, true, TrailStyle.CYCLING_DASH),
        )) {
            style.addLayer(
                LineLayer(id, TrailStyle.SOURCE).withFilter(Expression.eq(Expression.get(TrailStyle.CYCLING), cycling)).withProperties(
                    lineColor(color), lineWidth(width(0f)), lineDasharray(dash.toTypedArray()),
                    lineCap(Property.LINE_CAP_BUTT), lineJoin(Property.LINE_JOIN_ROUND),
                ),
            )
        }
        pushTrails()
    }

    /** A route line under the finger (within [TrailStyle.TOUCH_DP]); reports it with the tapped point. */
    private fun trailAt(m: MapLibreMap, p: LatLng): Boolean {
        val listener = trailTapListener ?: return false
        if (trailSource == null || pendingTrails.isEmpty()) return false
        val d = view.resources.displayMetrics.density
        val at = m.projection.toScreenLocation(p)
        val half = TrailStyle.TOUCH_DP / 2 * d
        val hits = m.queryRenderedFeatures(RectF(at.x - half, at.y - half, at.x + half, at.y + half), TrailStyle.HIKING_LAYER, TrailStyle.CYCLING_LAYER)
        val id = hits.firstNotNullOfOrNull { f -> f.getNumberProperty(TrailStyle.ID)?.toInt() } ?: return false
        listener(id, LatLon.ofOrNull(p.latitude, p.longitude) ?: return false)
        return true
    }

    // --- EV charging stations ---

    override fun showChargers(pins: List<ChargerPin>) {
        pendingChargers = pins
        pushChargers()
    }

    override fun setChargerTapListener(listener: ((String) -> Unit)?) {
        chargerTapListener = listener
    }

    private fun pushChargers() {
        val source = chargerSource ?: return
        if (map == null) return
        source.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingChargers.map { p ->
                    Feature.fromGeometry(Point.fromLngLat(p.point.lon, p.point.lat)).apply {
                        addStringProperty(CHG_ID, p.id)
                        addBooleanProperty(CHG_FAST, p.fast)
                    }
                },
            ),
        )
    }

    private fun addChargerLayer(style: Style, dark: Boolean) {
        val d = view.resources.displayMetrics
        style.addImage(ChargerIcons.NORMAL, ChargerIcons.render(false, dark, d.density, d.densityDpi))
        style.addImage(ChargerIcons.FAST, ChargerIcons.render(true, dark, d.density, d.densityDpi))
        style.addSource(GeoJsonSource(CHG_SOURCE).also { chargerSource = it })
        style.addLayer(
            SymbolLayer(CHG_LAYER, CHG_SOURCE).withProperties(
                iconImage(Expression.switchCase(Expression.get(CHG_FAST), Expression.literal(ChargerIcons.FAST), Expression.literal(ChargerIcons.NORMAL))),
                iconAllowOverlap(true), iconAnchor(Property.ICON_ANCHOR_CENTER),
            ),
        )
        pushChargers()
    }

    /** Charger under the finger (within a 48 dp square), unless a saved marker sits right under it. */
    private fun chargerAt(m: MapLibreMap, p: LatLng): String? {
        val listener = chargerTapListener ?: return null
        if (chargerSource == null || pendingChargers.isEmpty()) return null
        val d = view.resources.displayMetrics.density
        val at = m.projection.toScreenLocation(p)
        val half = HZ_TOUCH_DP / 2 * d
        val hits = m.queryRenderedFeatures(RectF(at.x - half, at.y - half, at.x + half, at.y + half), CHG_LAYER)
        if (hits.isEmpty()) return null
        val best = hits.minByOrNull { f ->
            val g = f.geometry() as? Point
            if (g == null) Double.MAX_VALUE else (g.latitude() - p.latitude).let { a -> a * a } + (g.longitude() - p.longitude).let { a -> a * a }
        }
        val id = best?.getStringProperty(CHG_ID) ?: return null
        listener(id)
        return id
    }

    // --- Bike-share stations ---

    override fun showBikeStations(pins: List<BikePin>) {
        pendingBikes = pins
        pushBikes()
    }

    override fun setBikeTapListener(listener: ((String) -> Unit)?) {
        bikeTapListener = listener
    }

    private fun pushBikes() {
        val source = bikeSource ?: return
        if (map == null) return
        source.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingBikes.map { p ->
                    Feature.fromGeometry(Point.fromLngLat(p.point.lon, p.point.lat)).apply { addStringProperty(BIKE_ID, p.id) }
                },
            ),
        )
    }

    private fun addBikeLayer(style: Style, dark: Boolean) {
        val d = view.resources.displayMetrics
        style.addImage(BikeIcons.STATION, BikeIcons.render(dark, d.density, d.densityDpi))
        style.addSource(GeoJsonSource(BIKE_SOURCE).also { bikeSource = it })
        style.addLayer(
            SymbolLayer(BIKE_LAYER, BIKE_SOURCE).withProperties(
                iconImage(BikeIcons.STATION), iconAllowOverlap(true), iconAnchor(Property.ICON_ANCHOR_CENTER),
            ),
        )
        pushBikes()
    }

    /** Bike-share station under the finger (within a 48 dp square). */
    private fun bikeAt(m: MapLibreMap, p: LatLng): String? {
        val listener = bikeTapListener ?: return null
        if (bikeSource == null || pendingBikes.isEmpty()) return null
        val d = view.resources.displayMetrics.density
        val at = m.projection.toScreenLocation(p)
        val half = HZ_TOUCH_DP / 2 * d
        val hits = m.queryRenderedFeatures(RectF(at.x - half, at.y - half, at.x + half, at.y + half), BIKE_LAYER)
        if (hits.isEmpty()) return null
        val best = hits.minByOrNull { f ->
            val g = f.geometry() as? Point
            if (g == null) Double.MAX_VALUE else (g.latitude() - p.latitude).let { a -> a * a } + (g.longitude() - p.longitude).let { a -> a * a }
        }
        val id = best?.getStringProperty(BIKE_ID) ?: return null
        listener(id)
        return id
    }

    // --- Speed cameras and traffic incidents ---

    override fun showHazards(pins: List<HazardPin>, lines: List<HazardLine>) {
        pendingHazardPins = pins
        pendingHazardLines = lines
        pushHazards()
    }

    override fun setHazardTapListener(listener: ((String) -> Unit)?) {
        hazardTapListener = listener
    }

    private fun pushHazards() {
        if (map == null) return
        hazardLineSource?.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingHazardLines.filter { it.points.size >= 2 }.map { l ->
                    Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(l.points.map { Point.fromLngLat(it.lon, it.lat) })).apply {
                        addStringProperty(HZ_ID, l.id)
                        addBooleanProperty(HZ_ZONE, l.zone)
                    }
                },
            ),
        )
        hazardPinSource?.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingHazardPins.map { p ->
                    Feature.fromGeometry(Point.fromLngLat(p.point.lon, p.point.lat)).apply {
                        addStringProperty(HZ_ID, p.id)
                        addStringProperty(HZ_KIND, HazardIcons.name(p.kind))
                    }
                },
            ),
        )
    }

    private fun addHazardLayers(style: Style, dark: Boolean) {
        val d = view.resources.displayMetrics
        HazardKind.entries.forEach { style.addImage(HazardIcons.name(it), HazardIcons.render(it, dark, d.density * hazardScale, d.densityDpi)) }
        style.addSource(GeoJsonSource(HZ_LINE_SOURCE).also { hazardLineSource = it })
        style.addSource(GeoJsonSource(HZ_PIN_SOURCE).also { hazardPinSource = it })
        // Mobile-radar zones are rough stretches: dashed and translucent, so they never look like an exact position.
        style.addLayer(
            LineLayer(HZ_ZONE_LAYER, HZ_LINE_SOURCE).withFilter(Expression.eq(Expression.get(HZ_ZONE), true)).withProperties(
                lineColor(HZ_ZONE_COLOR), lineWidth(6f), lineOpacity(0.6f), lineDasharray(arrayOf(1.5f, 1.5f)), lineCap(Property.LINE_CAP_BUTT),
            ),
        )
        style.addLayer(
            LineLayer(HZ_LINE_LAYER, HZ_LINE_SOURCE).withFilter(Expression.eq(Expression.get(HZ_ZONE), false)).withProperties(
                lineColor(HZ_LINE_COLOR), lineWidth(5f), lineOpacity(0.8f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        style.addLayer(
            SymbolLayer(HZ_PIN_LAYER, HZ_PIN_SOURCE).withProperties(
                iconImage(Expression.get(HZ_KIND)), iconAllowOverlap(true), iconAnchor(Property.ICON_ANCHOR_CENTER),
            ),
        )
        pushHazards()
    }

    /** Marker or stretch under the finger (within a 48 dp square), unless a saved marker sits right under it. */
    private fun hazardAt(m: MapLibreMap, p: LatLng): String? {
        val listener = hazardTapListener ?: return null
        if (pendingHazardPins.isEmpty() && pendingHazardLines.isEmpty()) return null
        val d = view.resources.displayMetrics.density
        val at = m.projection.toScreenLocation(p)
        val half = HZ_TOUCH_DP / 2 * d
        val box = RectF(at.x - half, at.y - half, at.x + half, at.y + half)
        val pins = m.queryRenderedFeatures(box, HZ_PIN_LAYER)
        val hits = pins.ifEmpty { m.queryRenderedFeatures(box, HZ_ZONE_LAYER, HZ_LINE_LAYER) }
        if (hits.isEmpty()) return null
        val best = hits.minByOrNull { f ->
            val g = f.geometry() as? Point
            if (g == null) Double.MAX_VALUE / 2 else (g.latitude() - p.latitude).let { a -> a * a } + (g.longitude() - p.longitude).let { a -> a * a }
        }
        val id = best?.getStringProperty(HZ_ID) ?: return null
        listener(id)
        return id
    }

    override fun setCameraGestureListener(listener: (() -> Unit)?) {
        gestureListener = listener
    }

    override fun addCameraGestureListener(listener: () -> Unit) {
        extraGestureListeners += listener
    }

    override fun setViewportListener(listener: ((GeoBounds, Double) -> Unit)?) {
        viewportListener = listener
        dispatchViewport()
    }

    private fun pushFuel() {
        val source = fuelSource ?: return
        if (map == null) return
        source.setGeoJson(
            FeatureCollection.fromFeatures(
                pendingFuel.map {
                    Feature.fromGeometry(Point.fromLngLat(it.point.lon, it.point.lat)).apply {
                        addStringProperty(FUEL_ID, it.id)
                        addStringProperty(FUEL_LABEL, it.label)
                        addBooleanProperty(FUEL_CHEAP, it.cheap)
                        addNumberProperty(FUEL_RANK, it.rank)
                    }
                },
            ),
        )
    }

    private fun addFuelLayer(style: Style, dark: Boolean) {
        val res = view.resources
        val d = res.displayMetrics
        style.addImage(FuelIcons.NORMAL, FuelIcons.render(false, dark, d.density, d.densityDpi))
        style.addImage(FuelIcons.CHEAP, FuelIcons.render(true, dark, d.density, d.densityDpi))
        style.addSource(GeoJsonSource(FUEL_SOURCE).also { fuelSource = it })
        val cheap = Expression.get(FUEL_CHEAP)
        style.addLayer(
            SymbolLayer(FUEL_LAYER, FUEL_SOURCE).withProperties(
                iconImage(Expression.switchCase(cheap, Expression.literal(FuelIcons.CHEAP), Expression.literal(FuelIcons.NORMAL))),
                iconAllowOverlap(true), // the badge always shows; only the price text yields to collisions
                iconAnchor(Property.ICON_ANCHOR_CENTER),
                textField(Expression.get(FUEL_LABEL)),
                textFont(arrayOf("Noto Sans Medium")),
                textSize(Expression.switchCase(cheap, Expression.literal(15f), Expression.literal(12f))),
                textAnchor(Property.TEXT_ANCHOR_TOP),
                textOffset(arrayOf(0f, 1.1f)),
                textOptional(true),
                textColor(if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()),
                textHaloColor(if (dark) 0xFF1C1C1E.toInt() else WHITE),
                textHaloWidth(2f),
                symbolSortKey(Expression.get(FUEL_RANK)),
            ),
        )
        pushFuel()
    }

    /** Station under the finger: icon or price within a 48 dp square, unless a saved marker sits right under it. */
    private fun fuelAt(m: MapLibreMap, p: LatLng): String? {
        val listener = fuelTapListener ?: return null
        if (fuelSource == null || pendingFuel.isEmpty()) return null
        val d = view.resources.displayMetrics.density
        val at = m.projection.toScreenLocation(p)
        fun box(halfDp: Float) = RectF(at.x - halfDp * d, at.y - halfDp * d, at.x + halfDp * d, at.y + halfDp * d)
        val hits = m.queryRenderedFeatures(box(FUEL_TOUCH_DP / 2), FUEL_LAYER)
        if (hits.isEmpty()) return null
        val tight = box(TIGHT_DP)
        if (m.queryRenderedFeatures(tight, MARKERS_LAYER, PIN_LAYER, USER_LAYER).isNotEmpty() &&
            m.queryRenderedFeatures(tight, FUEL_LAYER).isEmpty()
        ) {
            return null // the finger is on another marker, not on a station
        }
        val best = hits.minByOrNull { f ->
            val g = f.geometry() as? Point
            if (g == null) Double.MAX_VALUE else (g.latitude() - p.latitude).let { a -> a * a } + (g.longitude() - p.longitude).let { a -> a * a }
        }
        val id = best?.getStringProperty(FUEL_ID) ?: return null
        listener(id)
        return id
    }

    private fun dispatchViewport() {
        val l = viewportListener ?: return
        val m = map ?: return
        val r = runCatching { m.projection.visibleRegion.latLngBounds }.getOrNull() ?: return
        if (r.longitudeWest > r.longitudeEast) return
        l(GeoBounds(r.latitudeSouth, r.longitudeWest, r.latitudeNorth, r.longitudeEast), m.cameraPosition.zoom)
    }

    private fun handleTap(p: LatLng): Boolean {
        val m = map
        if (m != null && fuelAt(m, p) != null) return true
        if (m != null && chargerAt(m, p) != null) return true
        if (m != null && bikeAt(m, p) != null) return true
        if (m != null && hazardAt(m, p) != null) return true
        if (m != null && trailAt(m, p)) return true
        val listener = tapListener ?: return false
        listener(LatLon.ofOrNull(p.latitude, p.longitude) ?: return false)
        return true
    }

    private fun pushRoute() {
        val source = routeSource ?: return
        if (map == null) return
        val points = pendingRoute
        if (points.size < 2) {
            source.setGeoJson(EMPTY_COLLECTION)
            return
        }
        source.setGeoJson(
            Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) })),
        )
        if (routeFit) {
            routeFit = false
            val d = view.resources.displayMetrics.density
            // The bottom sheet covers roughly the lower half of the screen while the route is shown.
            fitPoints(points, (40 * d).toInt(), (80 * d).toInt(), (40 * d).toInt(), (300 * d).toInt(), 600)
        }
    }

    private fun addRouteLayer(style: Style, dark: Boolean) {
        val source = GeoJsonSource(ROUTE_SOURCE).also { routeSource = it }
        style.addSource(source)
        // Alternatives first so they stay under the selected route: the same blue, lighter.
        val altSource = GeoJsonSource(ALTERNATIVES_SOURCE).also { alternativesSource = it }
        style.addSource(altSource)
        style.addLayer(
            LineLayer(ALTERNATIVES_LAYER, ALTERNATIVES_SOURCE).withProperties(
                lineColor(ROUTE_COLOR), lineWidth(routeWidth(-1f)), lineOpacity(ALTERNATIVES_OPACITY),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        pushAlternatives()
        // Readable when tilted: the width grows with the zoom and a casing separates it from roads and buildings.
        style.addLayer(
            LineLayer(ROUTE_CASING_LAYER, ROUTE_SOURCE).withProperties(
                lineColor(if (dark) 0xFF1C1C1E.toInt() else WHITE), lineWidth(routeWidth(ROUTE_CASING_EXTRA)),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        style.addLayer(
            LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                lineColor(ROUTE_COLOR), lineWidth(routeWidth(0f)), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        pushRoute()
    }

    // --- Style ---

    private fun loadStyle() {
        if (map == null) return
        val wanted = theme
        if (files.isInstalled()) {
            applyStyle(wanted)
        } else {
            // First run: copy sprites and glyphs off the main thread, then load.
            Thread({
                runCatching { files.install() }
                main.post { if (!closed && map != null) applyStyle(theme) }
            }, "mapas-assets").start()
        }
    }

    /**
     * Reloads the style if the set of installed tiles changed (a region was downloaded, deleted or replaced) since
     * it was loaded. Cheap when nothing changed: a directory scan and a stat per region, no style work.
     */
    fun refreshTilesIfChanged() {
        if (map != null && loadedTheme != null && files.tilesSignature() != loadedTiles) loadStyle()
    }

    private fun applyStyle(wanted: MapTheme) {
        loadedTiles = files.tilesSignature()
        val t0 = SystemClock.elapsedRealtime()
        val built = files.style(wanted)
        styleT0 = t0
        styleBuildMs = SystemClock.elapsedRealtime() - t0
        styleBuilt = built
        styleTheme = wanted
        // Our own generated style (all installed regions) replaces the viewer's packaged one; the viewer loads it
        // and calls onStyleLoaded when it is up. A region change builds a new JSON, so refreshTiles() is not needed.
        core.setStyle(built.json)
    }

    /** The viewer calls this after EVERY style load: add the app's layers on top of it (a reload drops them all). */
    private fun onStyleLoaded(style: Style) {
        val built = styleBuilt ?: return
        val wanted = styleTheme
        loadedTheme = wanted
        // Metrics only (no locations, no paths): to size the cost of many regions on a device later.
        Log.i(
            METRICS_TAG,
            "sources=${built.sources} layers=${built.layers} template_layers=${built.templateLayers} " +
                "skipped=${built.skipped} json_kb=${built.json.length / 1024} build_ms=$styleBuildMs " +
                "style_load_ms=${SystemClock.elapsedRealtime() - styleT0 - styleBuildMs}",
        )
        idleFilter.reset() // a new source starts empty
        val user = GeoJsonSource(USER_SOURCE).also { userSource = it }
        val pin = GeoJsonSource(PIN_SOURCE).also { pinSource = it }
        addZoneLayer(style, wanted == MapTheme.DARK) // low-emission zones: below everything drawn on top of the map
        addTrailLayers(style, wanted == MapTheme.DARK) // hiking and cycling routes: below everything else
        addTrafficLayer(style) // live traffic (play, optional): above the trails, below the route
        addTracksLayer(style, wanted == MapTheme.DARK) // below the route line
        addRouteLayer(style, wanted == MapTheme.DARK) // below the markers, pin and user dots
        addTransitLayer(style, wanted == MapTheme.DARK)
        addHazardLayers(style, wanted == MapTheme.DARK)
        addBikeLayer(style, wanted == MapTheme.DARK)
        addChargerLayer(style, wanted == MapTheme.DARK)
        addFuelLayer(style, wanted == MapTheme.DARK)
        style.addSource(user)
        style.addSource(pin)
        style.addSource(GeoJsonSource(MARKERS_SOURCE).also { markersSource = it })
        style.addSource(GeoJsonSource(PARKING_SOURCE).also { parkingSource = it })
        style.addSource(GeoJsonSource(ORIGIN_SOURCE).also { originSource = it })
        style.addLayer(
            CircleLayer(MARKERS_LAYER, MARKERS_SOURCE).withProperties(
                circleRadius(6f), circleColor(MARKER_COLOR), circleStrokeColor(WHITE), circleStrokeWidth(2f),
            ),
        )
        style.addSource(GeoJsonSource(CATEGORY_SOURCE).also { categorySource = it })
        style.addLayer(
            CircleLayer(CATEGORY_LAYER, CATEGORY_SOURCE).withProperties(
                circleRadius(7f), circleColor(CATEGORY_COLOR), circleStrokeColor(WHITE), circleStrokeWidth(2f),
            ),
        )
        pushCategory()
        style.addLayer(
            CircleLayer(PARKING_LAYER, PARKING_SOURCE).withProperties(
                circleRadius(8f), circleColor(PARKING_COLOR), circleStrokeColor(WHITE), circleStrokeWidth(3f),
            ),
        )
        style.addLayer(
            CircleLayer(ORIGIN_LAYER, ORIGIN_SOURCE).withProperties(
                circleRadius(7f), circleColor(WHITE), circleStrokeColor(ROUTE_COLOR), circleStrokeWidth(4f),
            ),
        )
        style.addLayer(
            CircleLayer(PIN_LAYER, PIN_SOURCE).withProperties(
                circleRadius(8f), circleColor(PIN_COLOR), circleStrokeColor(WHITE), circleStrokeWidth(2.5f),
            ),
        )
        style.addLayer(
            CircleLayer(USER_LAYER, USER_SOURCE).withProperties(
                circleRadius(8f), circleColor(USER_COLOR), circleStrokeColor(WHITE), circleStrokeWidth(3f),
            ),
        )
        // The heading arrow (navigation): flat on the map plane, rotated by the course; hidden until a heading is set.
        val screen = view.resources.displayMetrics
        style.addImage(UserArrowIcon.NAME, UserArrowIcon.render(screen.density, screen.densityDpi))
        style.addLayer(
            SymbolLayer(USER_ARROW_LAYER, USER_SOURCE).withProperties(
                iconImage(UserArrowIcon.NAME), iconRotate(Expression.get(USER_BEARING)),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                iconAllowOverlap(true), iconIgnorePlacement(true), iconAnchor(Property.ICON_ANCHOR_CENTER),
                visibility(Property.NONE),
            ),
        )
        applyUserMode()
        applyBuildings() // a style reload (day/night, new region) drops the extrusion layers: put them back if still wanted
        pushUser()
        pushOverlay(pinSource, pendingPin)
        pushOverlay(parkingSource, pendingParking)
        pushOverlay(originSource, pendingOrigin)
        pushMarkers()
        dispatchViewport() // the first station draw (a new style has no camera-idle of its own)
    }

    private fun pushOverlay(source: GeoJsonSource?, point: LatLon?) {
        if (map == null || source == null) return
        if (point == null) {
            source.setGeoJson(EMPTY_COLLECTION)
        } else {
            source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)))
        }
    }

    private var idleAt = 0L
    private var idlePosted = false

    /**
     * On a trip the camera is moved once per frame and the library calls every one of those moves a stop. The layers wait for a quiet
     * moment before they look for what to draw, so they never drew anything new while driving: here the stops come at most every
     * [NAV_IDLE_MILLIS], and the last one always arrives.
     */
    private fun onIdle(m: MapLibreMap) {
        val wait = if (navigating) idleAt + NAV_IDLE_MILLIS - SystemClock.uptimeMillis() else 0L
        if (wait <= 0) {
            idleAt = SystemClock.uptimeMillis()
            handleIdle(m)
        } else if (!idlePosted) {
            idlePosted = true
            main.postDelayed({
                idlePosted = false
                idleAt = SystemClock.uptimeMillis()
                if (!closed) handleIdle(m)
            }, wait)
        }
    }

    private fun handleIdle(m: MapLibreMap) {
        val state = runCatching { m.cameraPosition.toState() }.getOrNull() ?: return
        lastIdle = state
        store.save(state)
        onCameraIdle(state)
        dispatchViewport()
    }

    // --- Lifecycle ---

    override fun onStart(owner: LifecycleOwner) = core.onStart()
    override fun onResume(owner: LifecycleOwner) = core.onResume()
    override fun onPause(owner: LifecycleOwner) = core.onPause()
    override fun onStop(owner: LifecycleOwner) {
        map?.let { handleIdle(it) } // persist even if the process dies in the background
        core.onStop()
    }

    override fun onDestroy(owner: LifecycleOwner) = close()

    override fun close() {
        if (closed) return
        closed = true
        core.onDestroy()
    }

    private fun CameraState.toPosition(): CameraPosition = CameraPosition.Builder()
        .target(LatLng(center.lat, center.lon)).zoom(zoom).bearing(bearing).tilt(tilt)
        .padding(padding.left.toDouble(), padding.top.toDouble(), padding.right.toDouble(), padding.bottom.toDouble()).build()

    private fun CameraPosition.toState(): CameraState {
        val t = target ?: return lastIdle
        return CameraState(
            LatLon.ofOrNull(t.latitude, t.longitude) ?: lastIdle.center,
            zoom.coerceIn(0.0, 24.0),
            if (bearing.isFinite()) bearing else 0.0,
            tilt.coerceIn(0.0, 85.0),
            padding?.takeIf { it.size >= 4 }?.let { CameraPadding(it[0].toInt().coerceAtLeast(0), it[1].toInt().coerceAtLeast(0), it[2].toInt().coerceAtLeast(0), it[3].toInt().coerceAtLeast(0)) }
                ?: CameraPadding.NONE,
        )
    }

    private companion object {
        const val METRICS_TAG = "UMSTYLE"
        const val USER_SOURCE ="mapas-user-src"
        const val NAV_IDLE_MILLIS = 2_000L
        const val USER_LAYER = "mapas-user"
        const val PIN_SOURCE = "mapas-pin-src"
        const val PIN_LAYER = "mapas-pin"
        const val ORIGIN_SOURCE = "mapas-origin-src"
        const val ORIGIN_LAYER = "mapas-origin"
        const val PARKING_SOURCE = "mapas-parking-src"
        const val PARKING_LAYER = "mapas-parking"
        const val MARKERS_SOURCE = "mapas-saved-src"
        const val MARKERS_LAYER = "mapas-saved"
        const val ALTERNATIVES_SOURCE = "mapas-route-alt-src"
        const val ALTERNATIVES_LAYER = "mapas-route-alt"
        const val ALTERNATIVES_OPACITY = 0.45f
        const val CATEGORY_SOURCE = "mapas-category-src"
        const val CATEGORY_LAYER = "mapas-category"
        const val CATEGORY_COLOR = 0xFF34C759.toInt()
        const val ROUTE_SOURCE = "mapas-route-src"
        const val ROUTE_LAYER = "mapas-route"
        const val ROUTE_CASING_LAYER = "mapas-route-casing"
        const val ROUTE_CASING_EXTRA = 4f
        const val TRANSIT_SOURCE = "mapas-transit-src"
        const val TRANSIT_LAYER = "mapas-transit"
        const val TRANSIT_CASING_LAYER = "mapas-transit-casing"
        const val TRANSIT_WALK_LAYER = "mapas-transit-walk"
        const val TRANSIT_COLOR = "color"
        const val TRANSIT_DASHED = "dashed"
        const val TRACKS_SOURCE = "mapas-tracks-src"
        const val TRACKS_LAYER = "mapas-tracks"
        const val TRACKS_CASING_LAYER = "mapas-tracks-casing"
        const val TRACKS_CASING_EXTRA = 4f
        const val USER_ARROW_LAYER = "mapas-user-arrow"
        const val USER_BEARING = "bearing"
        const val MAX_PITCH = 60.0
        const val HZ_LINE_SOURCE = "mapas-hz-line-src"
        const val HZ_PIN_SOURCE = "mapas-hz-pin-src"
        const val HZ_ZONE_LAYER = "mapas-hz-zone"
        const val HZ_LINE_LAYER = "mapas-hz-line"
        const val HZ_PIN_LAYER = "mapas-hz-pin"
        const val HZ_ID = "id"
        const val HZ_KIND = "kind"
        const val HZ_ZONE = "zone"
        const val HZ_TOUCH_DP = 44f
        const val HZ_ZONE_COLOR = 0xFFE8710A.toInt()
        const val HZ_LINE_COLOR = 0xFFD93025.toInt()
        const val ZBE_SOURCE = "mapas-zbe-src"
        const val ZBE_FILL_LAYER = "mapas-zbe-fill"
        const val ZBE_LINE_LAYER = "mapas-zbe-line"
        const val ZBE_COLOR_LIGHT = 0xFFB35C00.toInt() // dark amber: contrast on the light map
        const val ZBE_COLOR_DARK = 0xFFFFA64D.toInt()
        const val BIKE_SOURCE = "mapas-bike-src"
        const val BIKE_LAYER = "mapas-bike"
        const val BIKE_ID = "id"
        const val CHG_SOURCE = "mapas-chg-src"
        const val CHG_LAYER = "mapas-chg"
        const val CHG_ID = "id"
        const val CHG_FAST = "fast"
        const val FUEL_SOURCE = "mapas-fuel-src"
        const val FUEL_LAYER = "mapas-fuel"
        const val FUEL_ID = "id"
        const val FUEL_LABEL = "label"
        const val FUEL_CHEAP = "cheap"
        const val FUEL_RANK = "rank"
        const val FUEL_TOUCH_DP = 48f
        const val TIGHT_DP = 14f
        const val ROUTE_COLOR = 0xFF0A84FF.toInt()
        const val MARKER_COLOR = 0xFFFF9500.toInt()
        const val USER_COLOR = 0xFF007AFF.toInt()
        const val PIN_COLOR = 0xFFFF3B30.toInt()
        const val PARKING_COLOR = 0xFF5856D6.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()

        /** Route line width in dp by zoom (3 at z10, 6 at z14, 10 at z17, 16 at z20) plus [extra] (the casing). */
        fun routeWidth(extra: Float): Expression = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(10, 3f + extra), Expression.stop(14, 6f + extra), Expression.stop(17, 10f + extra), Expression.stop(20, 16f + extra),
        )

        val EMPTY_COLLECTION = org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList<Feature>())
    }
}
