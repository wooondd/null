package it.smartparking.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.location.Location
import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.mutableFloatStateOf
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import it.smartparking.android.data.Format
import it.smartparking.android.ui.car.Car3D
import it.smartparking.android.ui.car.label
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.datetime.Clock
import kotlin.math.roundToInt
import org.maplibre.android.style.expressions.Expression
import android.view.animation.OvershootInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import it.smartparking.android.data.ParkedCar
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.ui.car.MapArt
import it.smartparking.android.ui.theme.Brand
import kotlinx.coroutines.delay
import it.smartparking.core.geo.GeoMath
import it.smartparking.core.zone.StallGeometry
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.ParkingZone
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/*
 * Mappa 3D su MapLibre con tile vettoriali OpenFreeMap (gratuite, senza chiave; dati OpenStreetMap).
 * Lo stile "liberty" ha già gli edifici in rilievo; sopra aggiungiamo le zone a pagamento come
 * "piastre" blu rialzate (strisce blu con stalli tratteggiati, parcheggi a raso), le tariffe e
 * l'auto parcheggiata 3D nel suo stallo. Mentre guidi la tua posizione è la tua auto 3D, girata
 * nella direzione di marcia; a piedi è il cerchio blu di MapLibre.
 */
private const val STYLE_LIGHT = "https://tiles.openfreemap.org/styles/liberty"
private const val STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val TILT_3D = 55.0
private const val ZOOM = 16.8

@Composable
fun ParkingMap3D(
    zones: List<ParkingZone>,
    parked: ParkedCar?,
    center: GeoPoint?,
    dark: Boolean,
    tilted: Boolean,
    recenter: Int,
    carIcon: Bitmap,
    focusCar: Int,
    /** Disegna l'auto dell'utente per un angolo e un'inclinazione: è il "puntino" mentre guidi. */
    carSprite: (yawDeg: Float, pitchDeg: Float) -> Bitmap,
    /** Cambia quando cambiano carrozzeria o colore (svuota le immagini già pronte). */
    carKey: Any,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // Chiamato dalla mappa a ogni movimento della camera (rotazione/inclinazione cambiano l'auto da disegnare).
    val onCamera = remember { mutableStateOf({}) }
    var style by remember { mutableStateOf<Style?>(null) }
    // La prima volta che la posizione è nota la mappa la inquadra; dopo, solo su richiesta (pulsante).
    var framed by remember { mutableStateOf(false) }

    val view = remember {
        MapLibre.getInstance(ctx)
        MapView(ctx).apply {
            onCreate(Bundle())
            getMapAsync { m ->
                m.uiSettings.isCompassEnabled = true
                // Attribuzione mostrata dall'app sopra il pannello (quella di MapLibre finirebbe sotto).
                m.uiSettings.isAttributionEnabled = false
                m.uiSettings.isLogoEnabled = false
                m.uiSettings.setCompassMargins(0, 160, 32, 0)
                m.uiSettings.isRotateGesturesEnabled = true
                m.uiSettings.isTiltGesturesEnabled = true
                val start = center?.let { LatLng(it.lat, it.lon) } ?: parked?.let { LatLng(it.lat, it.lon) } ?: LatLng(41.9028, 12.4964)
                m.cameraPosition = CameraPosition.Builder().target(start).zoom(ZOOM).tilt(if (tilted) TILT_3D else 0.0).build()
                m.setStyle(Style.Builder().fromUri(if (dark) STYLE_DARK else STYLE_LIGHT)) { s ->
                    addParkingLayers(ctx, s, carIcon, dark)
                    enableLocation(ctx, m, s)
                    m.addOnCameraMoveListener { onCamera.value() }
                    map = m
                    style = s
                }
            }
        }
    }

    DisposableEffect(lifecycle) {
        var destroyed = false
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                Lifecycle.Event.ON_DESTROY -> if (!destroyed) { destroyed = true; view.onDestroy() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!destroyed) {
                destroyed = true
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
                view.onDestroy()
            }
        }
    }

    // Dati: zone vicine e auto parcheggiata.
    LaunchedEffect(style, zones, parked, center) {
        val s = style ?: return@LaunchedEffect
        val ref = center ?: parked?.let { GeoPoint(it.lat, it.lon) }
        val nearZones = zones.asSequence()
            .filter { ref == null || GeoMath.distanceMeters(ref, it.polygon.outer.first()) < 6_000 }
            .take(400)
            .toList()
        // Sosta su strada: corsia e linee blu degli stalli dove sono davvero (lato e disposizione da OSM).
        // Il corridoio largo serve solo al rilevamento e non si disegna quando c'è la segnaletica.
        val drawings = nearZones.associate { z -> z.id to z.street?.let { runCatching { StallGeometry.build(it) }.getOrNull() } }
        val features = nearZones.flatMap { z ->
            val d = drawings[z.id]
            if (d != null && d.lanes.isNotEmpty()) {
                d.lanes.map { lane ->
                    val ring = (lane + lane.first()).map { Point.fromLngLat(it.lon, it.lat) }
                    Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).apply { addStringProperty("kind", "lane") }
                } + d.markings.map { m ->
                    Feature.fromGeometry(LineString.fromLngLats(m.map { Point.fromLngLat(it.lon, it.lat) })).apply { addStringProperty("kind", "mark") }
                }
            } else {
                val ring = (z.polygon.outer + z.polygon.outer.first()).map { Point.fromLngLat(it.lon, it.lat) }
                listOf(
                    Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).apply {
                        addStringProperty("name", z.name)
                        addStringProperty("kind", if (isStreet(z)) "street" else "lot")
                    },
                )
            }
        }
        s.getSourceAs<GeoJsonSource>(SRC_ZONES)?.setGeoJson(FeatureCollection.fromFeatures(features))
        // Etichette "P ≈1,20 €/h" / "Gratis ora" al centro di ogni zona (o della corsia di sosta).
        val now = Clock.System.now()
        val density = ctx.resources.displayMetrics.density
        val labels = nearZones.map { z ->
            val calc = TariffCalculator(z)
            val text = if (calc.isPaidAt(now)) (if (z.tariffNote != null) "≈" else "") + Format.rate(calc.centsPerHourAt(now)) else "Gratis ora"
            val img = "sp-lbl-" + text.hashCode()
            if (s.getImage(img) == null) s.addImage(img, MapArt.label(text, density))
            val c = z.polygon.outer
            val at = drawings[z.id]?.labelAt
            Feature.fromGeometry(Point.fromLngLat(at?.lon ?: c.map { it.lon }.average(), at?.lat ?: c.map { it.lat }.average())).apply { addStringProperty("img", img) }
        }
        s.getSourceAs<GeoJsonSource>(SRC_LABELS)?.setGeoJson(FeatureCollection.fromFeatures(labels))
        s.getSourceAs<GeoJsonSource>(SRC_CAR)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(parked?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })),
        )
    }

    // ---- La tua auto come segnaposto della posizione (mentre guidi) ----
    var me by remember { mutableStateOf<Location?>(null) }
    var heading by remember { mutableFloatStateOf(0f) }
    DisposableEffect(Unit) {
        if (!MonitoringScheduler.hasLocationPermission(ctx)) return@DisposableEffect onDispose { }
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        val cb = object : LocationCallback() {
            override fun onLocationResult(r: LocationResult) {
                val l = r.lastLocation ?: return
                me = l
                // La direzione è affidabile solo in movimento; da fermi resta l'ultima.
                if (l.hasBearing() && l.hasSpeed() && l.speed > 1.5f) heading = l.bearing
            }
        }
        // Solo finché la mappa è sullo schermo.
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L).setMinUpdateIntervalMillis(500L).build()
        startUpdates(client, req, cb)
        onDispose { client.removeLocationUpdates(cb) }
    }
    val updateMe = {
        val m = map; val s = style
        if (m != null && s != null) {
            // A piedi (auto parcheggiata) resti il puntino; in auto sei la tua auto.
            val l = me
            val asCar = parked == null && l != null
            s.getLayer(LAYER_ME)?.setProperties(PropertyFactory.visibility(if (asCar) Property.VISIBLE else Property.NONE))
            setPuckEnabled(m, !asCar)
            if (asCar && l != null) {
                s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(Point.fromLngLat(l.longitude, l.latitude))
                val rel = (((heading - m.cameraPosition.bearing.toFloat()) % 360f) + 360f) % 360f
                val yb = (rel / 15f).roundToInt() % 24
                val flat = m.cameraPosition.tilt < 25.0
                val name = "sp-me-${carKey.hashCode()}-$yb-${if (flat) "f" else "t"}"
                if (s.getImage(name) == null) {
                    s.addImage(name, carSprite(Car3D.yawForScreenHeading(yb * 15f), Car3D.pitchForMapTilt(if (flat) 0f else TILT_3D.toFloat())))
                }
                s.getLayerAs<SymbolLayer>(LAYER_ME)?.setProperties(PropertyFactory.iconImage(name))
            }
        }
    }
    onCamera.value = updateMe
    LaunchedEffect(style, me, heading, parked, carKey) { updateMe() }

    // Auto personalizzata: se cambia carrozzeria o colore si aggiorna l'immagine.
    LaunchedEffect(style, carIcon) { style?.addImage(IMG_CAR, carIcon) }

    // All'apertura: prima la posizione dell'utente; se c'è un'auto parcheggiata, poi un volo
    // ravvicinato in 3D sull'auto nel suo stallo.
    var flownToCar by remember { mutableStateOf(false) }
    LaunchedEffect(map, center, parked) {
        val m = map ?: return@LaunchedEffect
        if (!framed) {
            val target = center?.let { LatLng(it.lat, it.lon) } ?: lastKnown(m)
            if (target != null) {
                framed = true
                m.animateCamera(CameraUpdateFactory.newCameraPosition(cameraAt(m, target, tilted)), 900)
            }
        }
        if (parked != null && !flownToCar) {
            flownToCar = true
            delay(if (framed) 1_100 else 300)
            flyToCar(m, parked)
            style?.let { popCar(it) }
        }
    }
    LaunchedEffect(focusCar) {
        if (focusCar == 0) return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        parked?.let { flyToCar(m, it); style?.let(::popCar) }
    }

    // Pulsante "la mia posizione".
    LaunchedEffect(recenter) {
        val m = map ?: return@LaunchedEffect
        if (recenter == 0) return@LaunchedEffect
        val target = me?.let { LatLng(it.latitude, it.longitude) } ?: lastKnown(m) ?: center?.let { LatLng(it.lat, it.lon) } ?: return@LaunchedEffect
        m.animateCamera(CameraUpdateFactory.newCameraPosition(cameraAt(m, target, tilted)), 700)
    }

    // Pulsante 3D / 2D.
    // La camera nasce già inclinata come richiesto: si anima solo quando l'utente cambia vista
    // (un'animazione in più all'avvio interromperebbe quella verso la sua posizione).
    var appliedTilt by remember { mutableStateOf(tilted) }
    LaunchedEffect(tilted, map) {
        val m = map ?: return@LaunchedEffect
        if (appliedTilt == tilted) return@LaunchedEffect
        appliedTilt = tilted
        m.animateCamera(CameraUpdateFactory.tiltTo(if (tilted) TILT_3D else 0.0), 600)
    }

    AndroidView(factory = { view }, modifier = modifier)
}

private const val SRC_ZONES = "sp-zones"
private const val SRC_CAR = "sp-car"
private const val IMG_CAR = "sp-car-3d"
private const val IMG_BAY = "sp-bay"
private const val IMG_SIGN = "sp-sign"
private const val LAYER_CAR = "sp-car"
// Entrambe chiamate solo dopo MonitoringScheduler.hasLocationPermission(); un permesso revocato nel
// frattempo dà SecurityException, gestita qui.
@SuppressLint("MissingPermission")
private fun startUpdates(client: FusedLocationProviderClient, req: LocationRequest, cb: LocationCallback) {
    runCatching { client.requestLocationUpdates(req, cb, Looper.getMainLooper()) }
}

@SuppressLint("MissingPermission")
private fun setPuckEnabled(m: MapLibreMap, enabled: Boolean) {
    runCatching { if (m.locationComponent.isLocationComponentActivated) m.locationComponent.isLocationComponentEnabled = enabled }
}

private const val LAYER_ME = "sp-me"
private const val SRC_ME = "sp-me-src"
private const val SRC_LABELS = "sp-labels-src"

/** Edifici in rilievo garantiti: se lo stile non li ha già in 3D, li aggiungiamo dai dati OpenMapTiles. */
private fun addBuildingsIfMissing(s: Style, dark: Boolean) {
    if (s.layers.any { it is FillExtrusionLayer }) return
    if (s.getSource("openmaptiles") == null) return
    s.addLayer(
        FillExtrusionLayer("sp-buildings", "openmaptiles").withSourceLayer("building").withProperties(
            PropertyFactory.fillExtrusionColor(if (dark) 0xFF2A3347.toInt() else 0xFFE3E1DC.toInt()),
            PropertyFactory.fillExtrusionHeight(Expression.coalesce(Expression.get("render_height"), Expression.literal(10))),
            PropertyFactory.fillExtrusionBase(Expression.coalesce(Expression.get("render_min_height"), Expression.literal(0))),
            PropertyFactory.fillExtrusionOpacity(0.9f),
        ).also { it.setMinZoom(14f) },
    )
}

/** Zona lungo la strada (corridoio stretto e lungo) o parcheggio a raso (area compatta). */
private fun isStreet(z: ParkingZone): Boolean {
    val pts = z.polygon.outer
    if (pts.size < 3) return false
    val lat0 = pts.first().lat
    val kx = 111_320.0 * kotlin.math.cos(Math.toRadians(lat0)); val ky = 110_540.0
    var area = 0.0; var per = 0.0
    for (i in pts.indices) {
        val a = pts[i]; val b = pts[(i + 1) % pts.size]
        val ax = a.lon * kx; val ay = a.lat * ky; val bx = b.lon * kx; val by = b.lat * ky
        area += ax * by - bx * ay
        per += kotlin.math.hypot(bx - ax, by - ay)
    }
    area = kotlin.math.abs(area) / 2
    return area > 0 && per * per / area > 30
}

/** Volo verso l'auto: zoom ravvicinato, vista inclinata e una leggera rotazione. */
private fun flyToCar(m: MapLibreMap, car: ParkedCar) {
    val pos = CameraPosition.Builder()
        .target(LatLng(car.lat, car.lon)).zoom(18.1).tilt(60.0)
        .bearing(m.cameraPosition.bearing - 25.0).build()
    m.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 2_200)
}

/** L'auto "atterra" nello stallo con un piccolo rimbalzo. */
private fun popCar(s: Style) {
    val layer = s.getLayerAs<SymbolLayer>(LAYER_CAR) ?: return
    ValueAnimator.ofFloat(0.2f, 1f).apply {
        startDelay = 1_400
        duration = 650
        interpolator = OvershootInterpolator(2.2f)
        addUpdateListener { runCatching { layer.setProperties(PropertyFactory.iconSize(it.animatedValue as Float)) } }
        start()
    }
}

private fun cameraAt(m: MapLibreMap, target: LatLng, tilted: Boolean) =
    CameraPosition.Builder().target(target).zoom(maxOf(m.cameraPosition.zoom, 16.0)).tilt(if (tilted) TILT_3D else 0.0)
        .bearing(m.cameraPosition.bearing).build()

@SuppressLint("MissingPermission")
private fun lastKnown(m: MapLibreMap): LatLng? = runCatching {
    m.locationComponent.takeIf { it.isLocationComponentActivated }?.lastKnownLocation?.let { LatLng(it.latitude, it.longitude) }
}.getOrNull()

private fun addParkingLayers(ctx: Context, s: Style, carIcon: Bitmap, dark: Boolean) {
    val blue = Brand.Blue.toArgb()
    addBuildingsIfMissing(s, dark)
    s.addSource(GeoJsonSource(SRC_LABELS, FeatureCollection.fromFeatures(emptyList())))
    s.addSource(GeoJsonSource(SRC_ME, FeatureCollection.fromFeatures(emptyList())))
    s.addSource(GeoJsonSource(SRC_ZONES, FeatureCollection.fromFeatures(emptyList())))
    s.addSource(GeoJsonSource(SRC_CAR, FeatureCollection.fromFeatures(emptyList())))
    // Parcheggi a raso: piastra blu leggermente rialzata. Lungo le strade: area piatta e leggera
    // (il corridoio è largo per tollerare l'errore del GPS, in rilievo coprirebbe la strada).
    s.addLayer(
        FillExtrusionLayer("sp-zones-3d", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "lot")).withProperties(
            PropertyFactory.fillExtrusionColor(blue),
            PropertyFactory.fillExtrusionHeight(0.8f),
            PropertyFactory.fillExtrusionBase(0f),
            PropertyFactory.fillExtrusionOpacity(0.5f),
        ),
    )
    s.addLayer(
        FillLayer("sp-zones-street", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "street")).withProperties(
            PropertyFactory.fillColor(blue),
            PropertyFactory.fillOpacity(0.12f),
        ),
    )
    // Come sono i parcheggi: sulla strada le strisce blu con gli stalli tratteggiati,
    // i parcheggi a raso con il bordo pieno.
    s.addLayer(
        LineLayer("sp-zones-line", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "lot")).withProperties(
            PropertyFactory.lineColor(blue),
            PropertyFactory.lineWidth(2.5f),
        ),
    )
    s.addLayer(
        LineLayer("sp-street-blue", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "street")).withProperties(
            PropertyFactory.lineColor(blue),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(2f), Expression.zoom(), Expression.stop(15, 2f), Expression.stop(19, 9f))),
        ),
    )
    s.addLayer(
        LineLayer("sp-street-stalls", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "street")).withProperties(
            PropertyFactory.lineColor(0xFFFFFFFF.toInt()),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(2f), Expression.zoom(), Expression.stop(15, 0.6f), Expression.stop(19, 2.4f))),
            PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
        ),
    )
    // Sosta su strada ricostruita: corsia lungo il marciapiede e stalli disegnati con le linee blu.
    s.addLayer(
        FillLayer("sp-lane", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "lane")).withProperties(
            PropertyFactory.fillColor(blue),
            PropertyFactory.fillOpacity(if (dark) 0.30f else 0.22f),
        ).also { it.setMinZoom(14f) },
    )
    s.addLayer(
        LineLayer("sp-lane-marks", SRC_ZONES).withFilter(Expression.eq(Expression.get("kind"), "mark")).withProperties(
            PropertyFactory.lineColor(if (dark) 0xFF60A5FA.toInt() else 0xFF1D4ED8.toInt()),
            PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(2f), Expression.zoom(), Expression.stop(15, 0.5f), Expression.stop(20, 3.5f))),
        ).also { it.setMinZoom(15f) },
    )
    s.addLayer(
        SymbolLayer("sp-labels", SRC_LABELS).withProperties(
            PropertyFactory.iconImage(Expression.get("img")),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(false),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        ).also { it.setMinZoom(15.5f) },
    )
    val density = ctx.resources.displayMetrics.density
    s.addImage(IMG_CAR, carIcon)
    s.addImage(IMG_BAY, MapArt.bay(density))
    s.addImage(IMG_SIGN, MapArt.sign(density))
    // Stallo dipinto a terra: steso sulla mappa (segue l'inclinazione), sempre orizzontale sullo schermo.
    s.addLayer(
        SymbolLayer("sp-bay", SRC_CAR).withProperties(
            PropertyFactory.iconImage(IMG_BAY),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        ),
    )
    // Cartello "P" in piedi accanto allo stallo.
    s.addLayer(
        SymbolLayer("sp-sign", SRC_CAR).withProperties(
            PropertyFactory.iconImage(IMG_SIGN),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconOffset(arrayOf(-62f, -14f)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        ),
    )
    // Tu, in auto: la tua auto 3D girata nella direzione di marcia.
    s.addLayer(
        SymbolLayer(LAYER_ME, SRC_ME).withProperties(
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            PropertyFactory.visibility(Property.NONE),
        ),
    )
    // L'auto 3D: il centro dell'immagine è il punto a terra sotto l'auto.
    s.addLayer(
        SymbolLayer(LAYER_CAR, SRC_CAR).withProperties(
            PropertyFactory.iconImage(IMG_CAR),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        ),
    )
}

@SuppressLint("MissingPermission")
private fun enableLocation(ctx: Context, m: MapLibreMap, s: Style) {
    if (!MonitoringScheduler.hasLocationPermission(ctx)) return
    runCatching {
        val lc = m.locationComponent
        lc.activateLocationComponent(LocationComponentActivationOptions.builder(ctx, s).build())
        lc.isLocationComponentEnabled = true
        lc.cameraMode = CameraMode.NONE
        lc.renderMode = RenderMode.COMPASS
    }
}
