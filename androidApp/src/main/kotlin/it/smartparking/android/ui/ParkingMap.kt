package it.smartparking.android.ui

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import it.smartparking.android.R
import it.smartparking.android.data.ParkedCar
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.ui.theme.Brand
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.ParkingZone
import it.smartparking.core.zone.StallGeometry
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint as OsmPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import it.smartparking.android.ui.car.MapArt
import it.smartparking.android.ui.car.label
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.platform.LocalDensity
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors
import it.smartparking.android.ui.car.Car3D

/** Nei test di screenshot (Robolectric) la mappa reale non può scaricare tile: si disegna un'anteprima. */
val LocalStaticMap = compositionLocalOf { false }

private fun tiles(dark: Boolean) = XYTileSource(
    if (dark) "CartoDark" else "CartoVoyager", 1, 19, 256, ".png",
    (if (dark) listOf("a", "b", "c", "d").map { "https://$it.basemaps.cartocdn.com/dark_all/" }
    else listOf("a", "b", "c", "d").map { "https://$it.basemaps.cartocdn.com/rastertiles/voyager/" }).toTypedArray(),
    "© OpenStreetMap contributors © CARTO",
)

private fun configureOsmdroid(context: Context) {
    val conf = Configuration.getInstance()
    if (conf.userAgentValue == context.packageName) return
    conf.userAgentValue = context.packageName
    conf.osmdroidBasePath = File(context.cacheDir, "osmdroid")
    conf.osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
}

/**
 * Mappa principale: zone a pagamento (blu), auto parcheggiata (segnaposto giallo), posizione
 * dell'utente. [center] è il punto su cui centrare la vista all'apertura.
 */
@SuppressLint("MissingPermission")
@Composable
fun ParkingMap(
    zones: List<ParkingZone>,
    parked: ParkedCar?,
    center: GeoPoint?,
    modifier: Modifier = Modifier,
    use3d: Boolean = false,
    tilted: Boolean = true,
    recenter: Int = 0,
    carIcon: Bitmap? = null,
    focusCar: Int = 0,
    carSprite: ((Float, Float) -> Bitmap)? = null,
    carKey: Any = Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    if (LocalInspectionMode.current || LocalStaticMap.current) {
        StaticMapPreview(zones.isNotEmpty(), parked != null, dark, modifier, carIcon)
        return
    }
    if (use3d) {
        val icon = carIcon ?: Car3D.render(CarBody.BERLINA, false, CarColors.default, (96 * LocalDensity.current.density).toInt())
        val px = (90 * LocalDensity.current.density).toInt()
        val sprite = carSprite ?: { yaw: Float, pitch: Float -> Car3D.render(CarBody.BERLINA, false, CarColors.default, px, yaw, pitch) }
        ParkingMap3D(zones, parked, center, dark, tilted, recenter, icon, focusCar, sprite, carKey, modifier)
        return
    }
    FlatMap(zones, parked, center, dark, recenter, carIcon, modifier)
}

/** Mappa semplice (osmdroid, tile raster CARTO): alternativa se la mappa 3D dà problemi sul telefono. */
@SuppressLint("MissingPermission")
@Composable
private fun FlatMap(zones: List<ParkingZone>, parked: ParkedCar?, center: GeoPoint?, dark: Boolean, recenter: Int, carIcon: Bitmap?, modifier: Modifier) {
    val ctx = LocalContext.current
    val zoneFill = Brand.Blue.copy(alpha = 0.22f).toArgb()
    val zoneStroke = Brand.Blue.copy(alpha = 0.85f).toArgb()
    val map = remember {
        configureOsmdroid(ctx)
        MapView(ctx).apply {
            setTileSource(tiles(dark))
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            controller.setZoom(16.5)
            (center?.let { OsmPoint(it.lat, it.lon) } ?: parked?.let { OsmPoint(it.lat, it.lon) } ?: OsmPoint(41.9028, 12.4964))
                .let { controller.setCenter(it) }
            if (MonitoringScheduler.hasLocationPermission(ctx)) {
                overlays += MyLocationNewOverlay(GpsMyLocationProvider(ctx), this).apply { enableMyLocation() }
            }
        }
    }
    // La posizione arriva dopo la creazione della mappa: la si inquadra appena nota, una volta sola.
    var framed by remember { mutableStateOf(false) }
    LaunchedEffect(center) {
        if (center != null && !framed) { framed = true; map.controller.animateTo(OsmPoint(center.lat, center.lon)) }
    }
    LaunchedEffect(recenter) {
        if (recenter == 0) return@LaunchedEffect
        val me = map.overlays.filterIsInstance<MyLocationNewOverlay>().firstOrNull()?.myLocation
        (me ?: center?.let { OsmPoint(it.lat, it.lon) })?.let { map.controller.animateTo(it) }
    }
    DisposableEffect(Unit) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    AndroidView(factory = { map }, modifier = modifier, update = { view ->
        view.overlays.removeAll { it is Polygon || it is Marker }
        // Solo le zone vicine al centro: la mappa resta fluida anche con molti parcheggi OSM.
        val c = view.mapCenter
        zones.asSequence()
            .map { z -> z to it.smartparking.core.geo.GeoMath.distanceMeters(GeoPoint(c.latitude, c.longitude), z.polygon.outer.first()) }
            .filter { it.second < 6_000 }.sortedBy { it.second }.take(400)
            .forEach { (z, _) ->
                // Sulla mappa 2D: per le vie con sosta ricostruita la sola corsia lungo il marciapiede.
                val lanes = z.street?.let { runCatching { StallGeometry.build(it).lanes }.getOrNull() }.orEmpty()
                val rings = lanes.ifEmpty { listOf(z.polygon.outer) }
                rings.forEach { ring ->
                    view.overlays.add(0, Polygon(view).apply {
                        points = ring.map { OsmPoint(it.lat, it.lon) } + OsmPoint(ring.first().lat, ring.first().lon)
                        fillPaint.color = zoneFill
                        outlinePaint.color = zoneStroke
                        outlinePaint.strokeWidth = if (lanes.isEmpty()) 4f else 2f
                        title = z.name
                        setOnClickListener { p, _, _ -> p.showInfoWindow(); true }
                    })
                }
            }
        parked?.let { car ->
            view.overlays.add(Marker(view).apply {
                position = OsmPoint(car.lat, car.lon)
                icon = carIcon?.let { BitmapDrawable(view.context.resources, it) } ?: ContextCompat.getDrawable(view.context, R.drawable.ic_car_pin)
                if (carIcon != null) setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER) else setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "La tua auto"
                snippet = car.zoneName ?: car.outcome
            })
        }
        view.invalidate()
    })
}

/** Anteprima disegnata (screenshot, anteprime): strade stilizzate, una zona e i segnaposto. */
@Composable
private fun StaticMapPreview(showZone: Boolean, showCar: Boolean, dark: Boolean, modifier: Modifier, carIcon: Bitmap? = null) {
    val density = LocalDensity.current.density
    val bay = remember(density) { MapArt.bay(density).asImageBitmap() }
    val sign = remember(density) { MapArt.sign(density).asImageBitmap() }
    val car = remember(carIcon) { carIcon?.asImageBitmap() }
    val label = remember(density) { MapArt.label("≈1,20 €/h", density).asImageBitmap() }
    val bg = if (dark) Color(0xFF1B2333) else Color(0xFFEFF1EC)
    val road = if (dark) Color(0xFF2E3A52) else Color.White
    val block = if (dark) Color(0xFF222B3D) else Color(0xFFE3E6DF)
    val park = if (dark) Color(0xFF1F3A2C) else Color(0xFFCFE8C6)
    Box(modifier.background(bg)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            drawRect(park, topLeft = Offset(w * 0.62f, h * 0.06f), size = androidx.compose.ui.geometry.Size(w * 0.3f, h * 0.18f))
            for (i in 0..6) drawRect(block, topLeft = Offset(w * (0.05f + (i % 3) * 0.3f), h * (0.3f + (i / 3) * 0.2f)), size = androidx.compose.ui.geometry.Size(w * 0.22f, h * 0.13f))
            val roads = listOf(
                Offset(0f, h * 0.27f) to Offset(w, h * 0.25f), Offset(0f, h * 0.48f) to Offset(w, h * 0.5f),
                Offset(0f, h * 0.68f) to Offset(w, h * 0.7f), Offset(w * 0.3f, 0f) to Offset(w * 0.28f, h),
                Offset(w * 0.58f, 0f) to Offset(w * 0.6f, h), Offset(0f, h * 0.9f) to Offset(w, h * 0.55f),
            )
            roads.forEach { (a, b) -> drawLine(road, a, b, strokeWidth = 18.dp.toPx()) }
            if (showZone) {
                // Sosta su strada come sulla mappa 3D: corsia lungo il marciapiede (lato reale della via)
                // e stalli in linea separati dalle linee blu.
                fun yc(x: Float) = h * (0.48f + 0.02f * x / w)
                val curb = 9.dp.toPx(); val inner = 3.5.dp.toPx()
                val x0 = w * 0.05f; val x1 = w * 0.95f
                val lane = Path().apply {
                    moveTo(x0, yc(x0) - curb); lineTo(x1, yc(x1) - curb); lineTo(x1, yc(x1) - inner); lineTo(x0, yc(x0) - inner); close()
                }
                val stall = if (dark) Color(0xFF60A5FA) else Color(0xFF1D4ED8)
                drawPath(lane, Brand.Blue.copy(alpha = if (dark) 0.30f else 0.22f))
                drawLine(stall, Offset(x0, yc(x0) - inner), Offset(x1, yc(x1) - inner), strokeWidth = 1.2.dp.toPx())
                val step = 13.dp.toPx()
                var x = x0
                while (x <= x1 + 0.5f) {
                    drawLine(stall, Offset(x, yc(x) - inner), Offset(x, yc(x) - curb), strokeWidth = 1.2.dp.toPx())
                    x += step
                }
                val q = Path().apply {
                    moveTo(w * 0.62f, h * 0.06f); lineTo(w * 0.92f, h * 0.06f); lineTo(w * 0.92f, h * 0.24f); lineTo(w * 0.62f, h * 0.24f); close()
                }
                drawPath(q, Brand.Blue.copy(alpha = 0.22f)); drawPath(q, Brand.Blue.copy(alpha = 0.85f), style = Stroke(3.dp.toPx()))
            }
            if (showZone) {
                drawImage(label, Offset(w * 0.2f - label.width / 2f, h * 0.47f - label.height))
                drawImage(label, Offset(w * 0.77f - label.width / 2f, h * 0.15f - label.height / 2f))
            }
            // posizione utente: in auto sei la tua auto, a piedi il puntino blu
            val me = Offset(w * 0.42f, h * 0.36f)
            if (!showCar && car != null) {
                drawImage(car, Offset(me.x - car.width / 2f, me.y - car.height / 2f))
            } else {
                drawCircle(Brand.Blue.copy(alpha = 0.18f), 30.dp.toPx(), me)
                drawCircle(Color.White, 11.dp.toPx(), me)
                drawCircle(Brand.Blue, 8.dp.toPx(), me)
            }
            if (showCar) {
                // Come sulla mappa 3D: stallo a terra (schiacciato dalla prospettiva), cartello, auto.
                val c = Offset(w * 0.55f, h * 0.47f)
                withTransform({ scale(1f, 0.62f, c) }) {
                    drawImage(bay, Offset(c.x - bay.width / 2f, c.y - bay.height / 2f))
                }
                drawImage(sign, Offset(c.x - 62 * density - sign.width / 2f, c.y - 14 * density - sign.height))
                if (car != null) drawImage(car, Offset(c.x - car.width / 2f, c.y - car.height / 2f))
                else { drawCircle(Color.White, 21.dp.toPx(), c); drawCircle(Brand.Sun, 18.dp.toPx(), c) }
            }
        }
    }
}


