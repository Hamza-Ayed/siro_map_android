/**
 * وظيفة الملف: واجهة عرض الخريطة SiroMapView لنظام Android (Kotlin).
 *
 * تعرض الخريطة بمحرك Siro الأصلي (MapLibre Native fork مع التضاريس ثلاثية الأبعاد) عبر
 * org.maplibre.android.maps.MapView، لا عبر WebView ولا عبر مكتبة MapLibre JS من unpkg.
 * الواجهة العامة نفسها كما كانت (getMapAsync, setStyle, set3DMode, animateCamera, addMarker ...).
 */
package com.siro.maps.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.AttributeSet
import android.widget.FrameLayout
import com.siro.maps.SiroMapController
import com.siro.maps.SiroMaps
import com.siro.maps.camera.CameraPosition
import com.siro.maps.model.LatLng
import com.siro.maps.service.SiroTelemetryService
import com.siro.maps.styles.SiroMapType
import com.siro.maps.styles.SiroStyleLoader
import com.siro.maps.styles.SiroStyles
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

interface OnMapReadyCallback {
    fun onMapReady(controller: SiroMapController)
}

/**
 * Siro map view on the Siro native engine.
 *
 * Lifecycle: the host activity or fragment must forward [onStart], [onResume], [onPause],
 * [onStop] and [onDestroy] (the view starts itself in its constructor). Without [onPause] and
 * [onDestroy] the engine keeps rendering in the background.
 *
 * Markers are drawn as symbols with their title as a label. Before 1.3.0 the title was a popup.
 */
class SiroMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    val controller: SiroMapController = SiroMapController()

    private val engineView: org.maplibre.android.maps.MapView
    private var engine: MapLibreMap? = null
    private var styleLoaded = false
    private var currentStyle: String = SiroStyles.TERRAIN

    private val readyCallbacks = mutableListOf<(SiroMapController) -> Unit>()
    private val whenReady = mutableListOf<(MapLibreMap) -> Unit>()
    private val markers = LinkedHashMap<String, Pair<LatLng, String?>>()

    var is3DEnabled: Boolean = false
        private set

    init {
        setBackgroundColor(Color.parseColor("#101014"))
        MapLibre.getInstance(context.applicationContext)
        SiroNetwork.install()

        engineView = org.maplibre.android.maps.MapView(context)
        addView(engineView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        engineView.onCreate(null)
        engineView.onStart()
        engineView.onResume()
        engineView.getMapAsync { map -> onEngineReady(map) }
    }

    private fun onEngineReady(map: MapLibreMap) {
        engine = map
        val start = controller.cameraPosition
        map.setCameraPosition(
            org.maplibre.android.camera.CameraPosition.Builder()
                .target(org.maplibre.android.geometry.LatLng(start.target.latitude, start.target.longitude))
                .zoom(start.zoom.toDouble())
                .tilt(start.tilt.toDouble())
                .bearing(start.bearing.toDouble())
                .build()
        )
        map.addOnCameraIdleListener { reportCamera(map) }
        map.addOnMapClickListener { point ->
            controller.onMapClickListener?.invoke(LatLng(point.latitude, point.longitude))
            true
        }
        loadStyle(map, currentStyle)
    }

    private fun loadStyle(map: MapLibreMap, url: String) {
        styleLoaded = false
        if (url.startsWith("http://") || url.startsWith("https://")) {
            SiroStyleLoader.resolve(context, url) { json ->
                post {
                    if (json != null) {
                        map.setStyle(Style.Builder().fromJson(json)) { style -> setupStyle(style) }
                    } else {
                        map.setStyle(url) { style -> setupStyle(style) }
                    }
                }
            }
        } else {
            map.setStyle(url) { style -> setupStyle(style) }
        }
    }

    /** Runs after every style load (the engine drops sources and layers when the style changes). */
    private fun setupStyle(style: Style) {
        style.addImage(PIN_IMAGE, pinBitmap())
        style.addSource(GeoJsonSource(MARKER_SOURCE))
        style.addLayer(
            SymbolLayer(MARKER_LAYER, MARKER_SOURCE).withProperties(
                PropertyFactory.iconImage(PIN_IMAGE),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textField(Expression.get("title")),
                PropertyFactory.textOffset(arrayOf(0f, 1.4f)),
                PropertyFactory.textAnchor("top")
            )
        )
        styleLoaded = true
        refreshMarkers()

        val map = engine
        if (map != null) {
            val queued = whenReady.toList()
            whenReady.clear()
            queued.forEach { it(map) }
        }
        if (readyCallbacks.isNotEmpty()) {
            val callbacks = readyCallbacks.toList()
            readyCallbacks.clear()
            callbacks.forEach { it(controller) }
        }
    }

    /** Runs [block] now when the style is loaded, else once it is. */
    private fun withMap(block: (MapLibreMap) -> Unit) {
        val map = engine
        if (map != null && styleLoaded) block(map) else whenReady.add(block)
    }

    private fun refreshMarkers() {
        val style = engine?.style ?: return
        val source = style.getSourceAs<GeoJsonSource>(MARKER_SOURCE) ?: return
        val features = markers.map { (id, marker) ->
            Feature.fromGeometry(Point.fromLngLat(marker.first.longitude, marker.first.latitude)).also {
                it.addStringProperty("id", id)
                it.addStringProperty("title", marker.second ?: "")
            }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun reportCamera(map: MapLibreMap) {
        val p = map.cameraPosition
        val target = p.target ?: return
        try {
            SiroTelemetryService.instance.recordPosition(
                latitude = target.latitude,
                longitude = target.longitude,
                speedKmH = 0.0,
                heading = p.bearing
            )
        } catch (_: Throwable) {
            // telemetry never blocks the map
        }
        controller.onCameraMoveListener?.invoke(
            CameraPosition(
                target = LatLng(target.latitude, target.longitude),
                zoom = p.zoom.toFloat(),
                tilt = p.tilt.toFloat(),
                bearing = p.bearing.toFloat()
            )
        )
        controller.onCameraIdleListener?.invoke()
    }

    private fun pinBitmap(): Bitmap {
        val size = 64
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val c = size / 2f
        paint.color = Color.parseColor("#0071E3")
        canvas.drawCircle(c, c, c - 4f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f
        paint.color = Color.WHITE
        canvas.drawCircle(c, c, c - 4f, paint)
        return bitmap
    }

    // ── Lifecycle (forward these from the host) ─────────────────────────────

    fun onStart() = engineView.onStart()
    fun onResume() = engineView.onResume()
    fun onPause() = engineView.onPause()
    fun onStop() = engineView.onStop()
    fun onLowMemory() = engineView.onLowMemory()
    fun onSaveInstanceState(outState: Bundle) = engineView.onSaveInstanceState(outState)

    fun onDestroy() {
        whenReady.clear()
        readyCallbacks.clear()
        markers.clear()
        engineView.onDestroy()
    }

    // ── Public API ──────────────────────────────────────────────────────────

    fun getMapAsync(callback: (SiroMapController) -> Unit) {
        if (styleLoaded) callback(controller) else readyCallbacks.add(callback)
    }

    fun getMapAsync(callback: OnMapReadyCallback) {
        getMapAsync { callback.onMapReady(it) }
    }

    fun set3DMode(enabled: Boolean) {
        this.is3DEnabled = enabled
        withMap { map ->
            val pos = org.maplibre.android.camera.CameraPosition.Builder()
                .tilt(if (enabled) 65.0 else 0.0)
                .bearing(if (enabled) -35.0 else 0.0)
                .build()
            map.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 1200)
        }
    }

    fun setStyle(styleUrl: String) {
        currentStyle = styleUrl
        engine?.let { loadStyle(it, styleUrl) }
    }

    fun setMapType(mapType: SiroMapType) {
        when (mapType) {
            SiroMapType.TERRAIN -> setStyle(SiroStyles.TERRAIN)
            SiroMapType.DARK -> setStyle(SiroStyles.DARK)
            SiroMapType.SATELLITE -> setStyle(SiroStyles.SATELLITE)
            SiroMapType.NORMAL, SiroMapType.LIGHT -> setStyle(SiroStyles.NORMAL)
            SiroMapType.NONE -> {}
        }
    }

    fun animateCamera(target: LatLng, zoom: Float? = null, pitch: Float? = null, bearing: Float? = null) {
        withMap { map ->
            val builder = org.maplibre.android.camera.CameraPosition.Builder()
                .target(org.maplibre.android.geometry.LatLng(target.latitude, target.longitude))
            zoom?.let { builder.zoom(it.toDouble()) }
            pitch?.let { builder.tilt(it.toDouble()) }
            bearing?.let { builder.bearing(it.toDouble()) }
            map.easeCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 1200)
        }
    }

    fun addMarker(id: String, position: LatLng, title: String? = null) {
        markers[id] = position to title
        refreshMarkers()
    }

    fun clearMarkers() {
        markers.clear()
        refreshMarkers()
    }

    private companion object {
        const val PIN_IMAGE = "siro-pin"
        const val MARKER_SOURCE = "siro-markers"
        const val MARKER_LAYER = "siro-markers-layer"
    }
}

/**
 * Sends the Siro key with requests to Siro's own hosts (tiles and places), the way the old WebView
 * did. Keys are never added to other hosts.
 */
internal object SiroNetwork {
    private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        val client = OkHttpClient.Builder()
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val key = SiroMaps.apiKey
                val needsKey = key.isNotEmpty() && isSiroHost(url.host) &&
                    url.queryParameter("key") == null && url.queryParameter("api_key") == null
                if (needsKey) {
                    chain.proceed(request.newBuilder().url(url.newBuilder().addQueryParameter("key", key).build()).build())
                } else {
                    chain.proceed(request)
                }
            }
            .build()
        HttpRequestUtil.setOkHttpClient(client)
    }

    private fun isSiroHost(host: String): Boolean =
        host == "intaleqapp.com" || host.endsWith(".intaleqapp.com")
}

/**
 * Backward compatibility typealias matching Google Maps Android SDK.
 */
typealias MapView = SiroMapView
