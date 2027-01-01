package uk.noammm.kav.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.tile.TileOperation
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import uk.noammm.kav.ext.NativeMap
import kotlin.math.ln

// MapLibre as Kav's maps' drawer (MapDrawer). Its sources and layers are made in TileMap.kt (ensureKavLayers).
internal class LibreMap(private val ctx: Context) : MapDrawer {
    override val view: MapView = MapView(ctx, MapLibreMapOptions.createFromAttributes(ctx.also { uk.noammm.kav.data.GovMapTiles.mapLibre(it) })
        .textureMode(!MAP_ON_SURFACE)
        .compassEnabled(false).logoEnabled(false).attributionEnabled(false)
        .foregroundLoadColor(K.surface1.toArgb()))
        // At most one redraw a frame: drawing again at each change to the map (the halos' pulse, a glide's step,
        // the camera) would run about 240 times a second on the Live tab, keeping the GPU busy enough to drop the
        // whole screen's frames.
        .apply { setMaximumFps(60) }
        .apply { resizeOffMain() }

    override fun ready(then: (MapEye) -> Unit) {
        view.onCreate(null)
        view.getMapAsync { m ->
            m.uiSettings.setAllGesturesEnabled(false)
            val densityShift = ln(ctx.resources.displayMetrics.density.toDouble()) / ln(2.0)
            m.setMinZoomPreference(Geo.MIN_Z - 1.0 - densityShift)
            m.setMaxZoomPreference(Geo.MAX_Z + Geo.OVER - 1.0 - densityShift)
            // Tilted, the far part of the map takes its coarser tiles from 25° on (MapLibre's own start is 60°, Kav's
            // steepest): to the horizon in full detail is several times the tiles, and a zoom there dropped frames.
            m.tileLodPitchThreshold = Math.toRadians(25.0)
            m.tileLodMinRadius = 2.0
            then(LibreEye(ctx, view, m))
        }
    }

    override fun turning(on: Boolean) = (view.renderView as? org.maplibre.android.maps.renderer.surfaceview.MapLibreSurfaceView)
        ?.let { surface -> { if (on) surface.onResume() else surface.onPause() } }
    override fun onStart() = view.onStart()
    override fun onResume() = view.onResume()
    override fun onPause() = view.onPause()
    override fun onStop() = view.onStop()
    override fun close() = view.close()
    override fun setMaximumFps(rate: Int) = view.setMaximumFps(rate)

    override fun onDrew(told: (Boolean) -> Unit): AutoCloseable {
        val l = MapView.OnDidFinishRenderingFrameListener { fully, _, _ -> told(fully) }
        view.addOnDidFinishRenderingFrameListener(l)
        return AutoCloseable { view.removeOnDidFinishRenderingFrameListener(l) }
    }

    override fun onTaken(told: (String) -> Unit): AutoCloseable {
        val l = MapView.OnSourceChangedListener { id -> told(id) }
        view.addOnSourceChangedListener(l)
        return AutoCloseable { view.removeOnSourceChangedListener(l) }
    }

    override fun onPiece(told: (MapArrival.News, String, String) -> Unit): AutoCloseable {
        val l = MapView.OnTileActionListener { op, x, y, z, wrap, overZ, source ->
            val news = when (op) {
                TileOperation.RequestedFromNetwork -> MapArrival.News.ASKED
                TileOperation.LoadFromNetwork, TileOperation.LoadFromCache -> MapArrival.News.CAME
                TileOperation.Error -> MapArrival.News.FAILED
                TileOperation.EndParse -> MapArrival.News.BUSY
                else -> null
            }
            if (news != null) told(news, source, "$z/$x/$y/$wrap/$overZ")
        }
        view.addOnTileActionListener(l)
        return AutoCloseable { view.removeOnTileActionListener(l) }
    }
}

private class LibreEye(private val ctx: Context, private val view: MapView, private val map: MapLibreMap) : MapEye {
    // The map's own zoom is Kav's less this.
    private val shift get() = 1.0 + ln(ctx.resources.displayMetrics.density.toDouble()) / ln(2.0)
    override val zoom get() = map.cameraPosition.zoom + shift
    override val bearing get() = map.cameraPosition.bearing

    override fun look(lat: Double, lon: Double, zoom: Double, bearing: Double, tilt: Double, anchor: Offset, w: Float, h: Float, plan: MapPlan?) {
        val pad = focalPadding(anchor, w, h)
        map.moveCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder()
                .target(LatLng(lat, lon))
                .zoom(zoom - shift)
                .bearing(bearing)
                .tilt(tilt)
                .padding(pad[0], pad[1], pad[2], pad[3])
                .build(),
        ))
    }

    override fun onMove(told: () -> Unit): AutoCloseable {
        val l = MapLibreMap.OnCameraMoveListener { told() }
        map.addOnCameraMoveListener(l)
        return AutoCloseable { map.removeOnCameraMoveListener(l) }
    }

    override fun toScreen(lat: Double, lon: Double) = map.projection.toScreenLocation(LatLng(lat, lon)).let { Offset(it.x, it.y) }
    override fun toPlace(at: Offset) = map.projection.fromScreenLocation(PointF(at.x, at.y)).let { it.latitude to it.longitude }
    override fun metresPerPixel(lat: Double) = map.projection.getMetersPerPixelAtLatitude(lat)
    override fun outside() = map.projection.visibleRegion.latLngBounds.let { MapArrival.outside(it.latitudeSouth, it.longitudeWest, it.latitudeNorth, it.longitudeEast) }

    override fun setStyle(json: String, done: (MapStyle) -> Unit) {
        // A coarse tile four zooms up is drawn first wherever the map moves to, from the phone's own tiles too: with
        // none (0), a trip view's camera moving to its next step showed the style's ground in black chunks until the
        // new tiles were in.
        map.setPrefetchZoomDelta(4)
        map.setStyle(Style.Builder().fromJson(json).withShields(ctx)) {
            // No fade of MapLibre's own as marks are placed: a tile drawn new as the zoom crossed a whole level
            // placed the vehicles' marks again, each fading in from nothing over 300 ms while their halos showed at
            // once, so vehicles seemed to vanish under the fingers. Kav fades its own marks; colors still change
            // over 300 ms.
            it.transition = TransitionOptions(300, 0, false)
            done(LibreStyle(view, map, it))
        }
    }

    override fun liveMarksAt(x: Float, y: Float, r: Float) = map.liveMarksAt(x, y, r)
    override fun extShapeAt(x: Float, y: Float) = map.extShapeAt(x, y)
}

private class LibreStyle(private val view: MapView, private val map: MapLibreMap, private val style: Style) : MapStyle {
    override val isFullyLoaded get() = style.isFullyLoaded
    override fun ensureKavLayers() = style.ensureKavLayers()

    override fun clear() {
        arrow = null
        style.removeKavLayers()
        style.removeExtLayers()
    }

    override fun lines(lines: List<MapLine>, over: (MapLine) -> Boolean): Any = lineFeatures(lines, over)
    override fun dots(dots: List<MapDot>): Any = FeatureCollection.fromFeatures(dotFeatures(dots))
    override fun marks(marks: List<MapMarker>): Any = FeatureCollection.fromFeatures(markFeatures(marks))
    override fun live(g: MapGeometry, fades: Map<String, Pair<Float, Float>>): LiveShapes = LiveFeatures(g, fades)
    override fun put(source: String, shapes: Any) { style.getSourceAs<GeoJsonSource>(source)?.setGeoJson(shapes as FeatureCollection) }

    override fun driven(road: DrivenRoad, at: Pair<Double, Double>): Any? = road.through(at).takeIf { it.size >= 2 }?.let {
        Feature.fromGeometry(LineString.fromLngLats(it)).apply {
            addStringProperty("colour", rgba(MapInk.routeIdle))
            addStringProperty("casingColour", rgba(MapInk.bg))
        }
    }

    override fun rider(mark: MapMarker?, driven: Any?) =
        put(SRC_RIDER, FeatureCollection.fromFeatures(markFeatures(listOfNotNull(mark)) + listOfNotNull(driven as Feature?)))

    // Turned at each frame the phone turns, so its layer is looked up once.
    private var arrow: SymbolLayer? = null
    override fun turnRider(degrees: Float) {
        val layer = arrow ?: (style.getLayer(RIDER_LAYER) as? SymbolLayer)?.also { arrow = it }
        layer?.setProperties(PropertyFactory.iconRotate(degrees))
    }

    override fun opacity(layer: String, a: Float) {
        when (val l = style.getLayer(layer)) {
            is LineLayer -> l.setProperties(PropertyFactory.lineOpacity(a))
            is CircleLayer -> if (layer in HALO_LAYERS) l.setProperties(PropertyFactory.circleOpacity(a))
                else l.setProperties(PropertyFactory.circleOpacity(a), PropertyFactory.circleStrokeOpacity(a))
            is SymbolLayer -> l.setProperties(PropertyFactory.iconOpacity(a))
            else -> {}
        }
    }

    override fun alphas(): LiveAlpha = LibreAlpha(style)

    override fun pulse(share: Float, radius: Float?) {
        val size = radius?.let { PropertyFactory.circleRadius((it.toDouble() * share.toDouble()).toFloat()) }
            ?: PropertyFactory.circleRadius(Expression.product(Expression.toNumber(Expression.get("r")), Expression.literal(share)))
        for (id in HALO_LAYERS) style.getLayer(id)?.setProperties(size)
    }

    override fun together() {
        for ((turn, mark) in listOf(TURN_OUT to MARK_OUT, "kav-live-turn" to "kav-live-mark")) {
            style.getLayer(turn)?.let { if (style.removeLayer(it)) style.addLayerBelow(it, mark) }
            // In the order they're sent (their list's), not by a sort key: with one the map draws each
            // mark on its own, a draw for every vehicle and every heading, which a crowd made thousands.
            for (id in listOf(turn, mark)) style.getLayer(id)?.setProperties(
                PropertyFactory.symbolZOrder(Property.SYMBOL_Z_ORDER_SOURCE),
            )
        }
        for (id in listOf(HALO_OUT, HALO_LAYER)) style.getLayer(id)?.setProperties(
            PropertyFactory.circleSortKey(Expression.toNumber(Expression.get("sort"))),
        )
    }

    override fun addImage(name: String, image: Bitmap) = style.addImage(name, image)
    override fun removeImage(name: String) = style.removeImage(name)

    override fun setExtShapes(shapes: List<NativeMap.Shape>) {
        if (shapes.isEmpty() && !style.hasExtLayers) return
        style.ensureKavLayers()
        style.ensureExtLayers()
        style.setExtShapes(shapes)
    }

    override fun ghosts(): MapStyle.Ghosts {
        // A map kept for the next screen can still have the last screen's ghosts, whose own end comes after this
        // starts: ending a trip with ghosts on added them a second time and Kav closed (15 Dec 2026).
        style.getLayer(GHOSTS)?.let { style.removeLayer(it) }
        style.getSource(GHOSTS)?.let { style.removeSource(it) }
        val source = GeoJsonSource(GHOSTS)
        style.addSource(source)
        style.addLayerBelow(SymbolLayer(GHOSTS, GHOSTS).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")), PropertyFactory.iconSize(.85f),
            PropertyFactory.iconOpacity(Expression.toNumber(Expression.get("alpha"))),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
        ), RIDER_LAYER)
        return object : MapStyle.Ghosts {
            override fun put(ghosts: List<MapMarker>) = source.setGeoJson(FeatureCollection.fromFeatures(ghosts.map { g ->
                Feature.fromGeometry(Point.fromLngLat(g.lon, g.lat)).apply {
                    addStringProperty("icon", g.icon)
                    addNumberProperty("alpha", g.alpha)
                }
            }))

            // Only its own: the next screen's may have taken their place already.
            override fun close() {
                if (style.isFullyLoaded && style.getSource(GHOSTS) === source) { style.getLayer(GHOSTS)?.let { style.removeLayer(it) }; style.removeSource(source) }
            }
        }
    }

    override fun glass(): MapStyle.GlassLayer? = if (libreGlassLoaded) libreGlass(map, style) else null
    override fun leanBuildings(tilt: Float, last: Float) = style.leanBuildings(tilt, last)
    override suspend fun warmBuildings() = warmBuildings(view, map, style)
}
