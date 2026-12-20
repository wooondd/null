package it.smartparking.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.Bundle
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
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/*
 * Mappa 3D su MapLibre con tile vettoriali OpenFreeMap (gratuite, senza chiave; dati OpenStreetMap).
 * Lo stile "liberty" ha già gli edifici in rilievo; sopra aggiungiamo le zone a pagamento come
 * "piastre" blu rialzate e l'auto parcheggiata come gettone 3D. La posizione dell'utente è il
 * cerchio blu con la direzione (bussola) di MapLibre.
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
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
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
                    addParkingLayers(ctx, s, carIcon)
                    enableLocation(ctx, m, s)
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
        val near = zones.asSequence()
            .filter { ref == null || GeoMath.distanceMeters(ref, it.polygon.outer.first()) < 6_000 }
            .take(400)
            .map { z ->
                val ring = (z.polygon.outer + z.polygon.outer.first()).map { Point.fromLngLat(it.lon, it.lat) }
                Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).apply { addStringProperty("name", z.name) }
            }.toList()
        s.getSourceAs<GeoJsonSource>(SRC_ZONES)?.setGeoJson(FeatureCollection.fromFeatures(near))
        s.getSourceAs<GeoJsonSource>(SRC_CAR)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(parked?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })),
        )
    }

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
        val target = lastKnown(m) ?: center?.let { LatLng(it.lat, it.lon) } ?: return@LaunchedEffect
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

/** Volo verso l'auto: zoom ravvicinato, vista inclinata e una leggera rotazione. */
private fun flyToCar(m: MapLibreMap, car: ParkedCar) {
    val pos = CameraPosition.Builder()
        .target(LatLng(car.lat, car.lon)).zoom(18.6).tilt(60.0)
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

private fun addParkingLayers(ctx: Context, s: Style, carIcon: Bitmap) {
    val blue = Brand.Blue.toArgb()
    s.addSource(GeoJsonSource(SRC_ZONES, FeatureCollection.fromFeatures(emptyList())))
    s.addSource(GeoJsonSource(SRC_CAR, FeatureCollection.fromFeatures(emptyList())))
    // Zone a pagamento: piastra blu alta 1,5 m, visibile anche tra gli edifici in 3D.
    s.addLayer(
        FillExtrusionLayer("sp-zones-3d", SRC_ZONES).withProperties(
            PropertyFactory.fillExtrusionColor(blue),
            PropertyFactory.fillExtrusionHeight(1.5f),
            PropertyFactory.fillExtrusionBase(0f),
            PropertyFactory.fillExtrusionOpacity(0.55f),
        ),
    )
    s.addLayer(
        LineLayer("sp-zones-line", SRC_ZONES).withProperties(
            PropertyFactory.lineColor(blue),
            PropertyFactory.lineWidth(2.5f),
        ),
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
