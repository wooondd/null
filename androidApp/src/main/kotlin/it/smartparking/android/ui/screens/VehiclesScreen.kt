package it.smartparking.android.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import it.smartparking.android.AppGraph
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors
import it.smartparking.android.data.Vehicle
import it.smartparking.android.ui.car.CarImage
import it.smartparking.android.ui.car.CarPicker
import it.smartparking.android.ui.ScreenBar
import it.smartparking.android.ui.SectionCard
import it.smartparking.core.zone.VehicleType
import kotlinx.coroutines.launch
import java.util.UUID

private val PLATE = Regex("^[A-Z]{2}[0-9]{3}[A-Z]{2}$|^[A-Z0-9]{5,8}$")

/** Gestione veicoli: targa, tipo e Bluetooth dell'autoradio (segnale forte "sono nella MIA auto"). */
@Composable
fun VehiclesScreen(g: AppGraph, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by g.settings.state.collectAsState()
    var name by remember { mutableStateOf("") }
    var plate by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(VehicleType.CAR) }
    var body by remember { mutableStateOf(CarBody.BERLINA) }
    var color by remember { mutableStateOf(CarColors.default) }
    var pickFor by remember { mutableStateOf<Vehicle?>(null) }
    var styleFor by remember { mutableStateOf<Vehicle?>(null) }

    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun save(transform: (List<Vehicle>) -> List<Vehicle>) {
        g.settings.update { vehicles(transform) }
        scope.launch { g.engine.reloadVehicles(); g.bump() }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenBar("Veicoli", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            settings.vehicles.forEach { v ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CarImage(v.body, v.color, v.type == VehicleType.MOTORCYCLE, 96.dp)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text("${v.name} · ${v.plate}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (v.type == VehicleType.CAR) v.body.label else "Motociclo",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text("Bluetooth: ${v.bluetoothAddress ?: "non associato"}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            // BLUETOOTH_CONNECT esiste da Android 12; prima l'elenco dei dispositivi associati è libero.
                            if (Build.VERSION.SDK_INT >= 31 &&
                                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                            ) {
                                btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                pickFor = v
                            }
                        }) { Text("Associa Bluetooth") }
                        TextButton(onClick = { styleFor = v }) { Text("Personalizza") }
                        if (!v.isDefault) TextButton(onClick = { save { l -> l.map { it.copy(isDefault = it.id == v.id) } } }) { Text("Predefinito") }
                        TextButton(onClick = { save { l -> l.filterNot { it.id == v.id } } }) { Text("Elimina") }
                    }
                }
            }

            SectionCard {
                Text("Aggiungi veicolo", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(name, { name = it }, label = { Text("Nome (es. Panda)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(plate, { plate = it.uppercase().filter(Char::isLetterOrDigit) }, label = { Text("Targa") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(type == VehicleType.CAR, { type = VehicleType.CAR }, label = { Text("Auto") })
                    FilterChip(type == VehicleType.MOTORCYCLE, { type = VehicleType.MOTORCYCLE }, label = { Text("Moto") })
                }
                CarPicker(body, color, type == VehicleType.MOTORCYCLE, { body = it }, { color = it })
                val valid = name.isNotBlank() && PLATE.matches(plate)
                Button(
                    onClick = {
                        save { it + Vehicle(UUID.randomUUID().toString(), name.trim(), plate, type, body = body, color = color) }
                        name = ""; plate = ""
                    },
                    enabled = valid, modifier = Modifier.fillMaxWidth(),
                ) { Text("Salva") }
                if (plate.isNotEmpty() && !PLATE.matches(plate)) Text("Targa non valida", color = MaterialTheme.colorScheme.error)
            }
            Text(
                "Il Bluetooth dell'auto permette di capire che stai viaggiando sul TUO veicolo e non su un bus o un taxi: " +
                    "senza, l'app ti chiederà sempre conferma prima di avviare una sosta.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    styleFor?.let { v ->
        var b by remember(v.id) { mutableStateOf(v.body) }
        var c by remember(v.id) { mutableStateOf(v.color) }
        AlertDialog(
            onDismissRequest = { styleFor = null },
            title = { Text("La tua ${if (v.type == VehicleType.MOTORCYCLE) "moto" else "auto"} sulla mappa") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { CarPicker(b, c, v.type == VehicleType.MOTORCYCLE, { b = it }, { c = it }) } },
            confirmButton = {
                TextButton(onClick = {
                    save { l -> l.map { if (it.id == v.id) it.copy(body = b, color = c) else it } }
                    styleFor = null
                }) { Text("Salva") }
            },
            dismissButton = { TextButton(onClick = { styleFor = null }) { Text("Annulla") } },
        )
    }

    pickFor?.let { v -> BondedDevicePicker(onPick = { addr -> save { l -> l.map { if (it.id == v.id) it.copy(bluetoothAddress = addr) else it } }; pickFor = null }) { pickFor = null } }
}

@SuppressLint("MissingPermission")
@Composable
private fun BondedDevicePicker(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val devices = remember {
        runCatching { ctx.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address } }
            .getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scegli l'autoradio") },
        text = {
            Column {
                if (devices.isEmpty()) Text("Nessun dispositivo associato. Abbina prima il telefono all'auto dalle impostazioni Bluetooth.")
                devices.forEach { (n, a) -> TextButton(onClick = { onPick(a) }) { Text(n) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}
