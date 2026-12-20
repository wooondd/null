package it.smartparking.android

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import it.smartparking.android.data.ParkedCar
import it.smartparking.android.ui.HealthLevel
import it.smartparking.android.ui.LocalStaticMap
import it.smartparking.android.ui.screens.HomeActions
import it.smartparking.android.ui.screens.HomeContent
import it.smartparking.android.ui.screens.HomeMode
import it.smartparking.android.ui.screens.HomeState
import it.smartparking.android.ui.theme.SmartParkingTheme
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.osm.GeoBox
import it.smartparking.core.osm.OsmParkingImporter
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Duration.Companion.minutes

/**
 * Rende la schermata principale nei suoi stati, con zone reali OpenStreetMap di Roma centro.
 * Le immagini finiscono in build/outputs/roborazzi: servono a rivedere la grafica senza un telefono.
 * La mappa è sostituita da un'anteprima disegnata (i tile non si scaricano nei test).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi", application = android.app.Application::class)
class HomeScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val zones = OsmParkingImporter.toPack(
        javaClass.getResource("/osm/roma.json")!!.readText(), "OSM-test", GeoBox(41.890, 12.465, 41.910, 12.495), "v",
    ).toDomain()
    private val at = Instant.parse("2026-12-20T09:40:00Z")
    private val car = ParkedCar(41.9009, 12.4833, 8.0, at, zones.first().name, "In attesa di conferma", null)

    private val outside = car.copy(zoneName = null, outcome = "Nessuna zona a pagamento nota qui")

    private fun state(mode: HomeMode, health: HealthLevel = HealthLevel.OK, parked: ParkedCar? = null) = HomeState(
        health = health,
        healthText = when (health) { HealthLevel.OK -> "Tutto pronto"; HealthLevel.WARNING -> "Funziona con limitazioni"; else -> "Serve un'azione" },
        simulation = true, mode = mode, zones = zones, parked = parked, center = GeoPoint(41.9009, 12.4833),
        nearbyZones = 6, osmEnabled = true, osmBusy = false, vehicleLabel = "Panda · AB123CD", message = null,
        carBody = it.smartparking.android.data.CarBody.UTILITARIA, carColor = 0xFFDC2626.toInt(),
    )

    private fun shot(name: String, s: HomeState, dark: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(LocalStaticMap provides true) {
                SmartParkingTheme(dark = dark) { HomeContent(s, HomeActions()) }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun idle() = shot("01-pronto", state(HomeMode.Idle))
    @Test fun driving() = shot("02-in-viaggio", state(HomeMode.Driving(stopped = false)))
    @Test fun stoppedInTraffic() = shot("03-fermo-nel-traffico", state(HomeMode.Driving(stopped = true), HealthLevel.WARNING))
    @Test fun parkedOutside() = shot(
        "04-parcheggiato-fuori-zona",
        state(HomeMode.Parked(outside, zoneKnown = false), parked = outside),
    )
    @Test fun confirm() = shot("05-conferma", state(HomeMode.Confirm("s1", zones.first().name), parked = car))
    @Test fun active() = shot(
        "06-sosta-attiva",
        state(HomeMode.Active("s1", zones.first().name, 42.minutes, 84, "1,20 €/h", false), parked = car),
    )
    @Test fun activeDark() = shot(
        "07-sosta-attiva-scuro",
        state(HomeMode.Active("s1", zones.first().name, 42.minutes, 84, "1,20 €/h", false), parked = car), dark = true,
    )
    @Test fun returned() = shot(
        "08-sei-tornato",
        state(HomeMode.Active("s1", zones.first().name, 1.minutes * 95, 190, "1,20 €/h", true), parked = car),
    )

    @Test fun carToken3d() {
        compose.setContent {
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(R.drawable.ic_car_3d), "auto",
                androidx.compose.ui.Modifier.size(192.dp),
            )
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/09-gettone-auto-3d.png")
    }

    @Test fun carPicker() {
        compose.setContent {
            SmartParkingTheme(dark = false) {
                androidx.compose.material3.Surface {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(20.dp)) {
                        it.smartparking.android.ui.car.CarPicker(
                            it.smartparking.android.data.CarBody.SPORTIVA, 0xFFF97316.toInt(), false, {}, {},
                        )
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/11-scelta-auto.png")
    }
}
