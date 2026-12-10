package it.smartparking.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import it.smartparking.android.AppGraph
import it.smartparking.android.monitoring.MonitoringService

enum class HealthLevel { OK, WARNING, ERROR }

data class HealthItem(val label: String, val level: HealthLevel, val fix: String? = null, val action: HealthAction? = null)

enum class HealthAction { OPEN_PERMISSIONS, OPEN_APP_SETTINGS, OPEN_BATTERY_SETTINGS, OPEN_VEHICLES, OPEN_PAYMENTS, OPEN_PRIVACY }

/**
 * Diagnostica mostrata in dashboard: l'utente deve capire subito se l'app sta funzionando.
 * Verde solo se TUTTO ciò che serve all'avvio automatico è operativo.
 */
object Health {
    fun check(context: Context, g: AppGraph): List<HealthItem> {
        val s = g.settings.current
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val pm = context.getSystemService(PowerManager::class.java)

        return buildList {
            add(
                if (!s.monitoringConsent) HealthItem("Monitoraggio automatico non autorizzato", HealthLevel.WARNING, "Solo avvio manuale", HealthAction.OPEN_PRIVACY)
                else if (!s.monitoringEnabled) HealthItem("Monitoraggio in pausa", HealthLevel.WARNING, "Riattivalo dalla dashboard")
                else HealthItem("Monitoraggio attivo", HealthLevel.OK),
            )
            add(
                when {
                    !granted(Manifest.permission.ACCESS_FINE_LOCATION) -> HealthItem("Posizione precisa non consentita", HealthLevel.ERROR, "Necessaria per riconoscere la zona", HealthAction.OPEN_PERMISSIONS)
                    !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> HealthItem("Posizione in background non consentita", HealthLevel.ERROR, "Scegli \"Consenti sempre\"", HealthAction.OPEN_APP_SETTINGS)
                    else -> HealthItem("Posizione: consentita sempre", HealthLevel.OK)
                },
            )
            add(
                if (granted(Manifest.permission.ACTIVITY_RECOGNITION)) HealthItem("Riconoscimento attività consentito", HealthLevel.OK)
                else HealthItem("Riconoscimento attività non consentito", HealthLevel.ERROR, "Serve a capire quando guidi", HealthAction.OPEN_PERMISSIONS),
            )
            if (Build.VERSION.SDK_INT >= 33) add(
                if (granted(Manifest.permission.POST_NOTIFICATIONS)) HealthItem("Notifiche consentite", HealthLevel.OK)
                else HealthItem("Notifiche disattivate", HealthLevel.ERROR, "Non potremmo avvisarti di anomalie", HealthAction.OPEN_PERMISSIONS),
            )
            add(
                if (pm.isIgnoringBatteryOptimizations(context.packageName)) HealthItem("Nessuna restrizione batteria", HealthLevel.OK)
                else HealthItem("Ottimizzazione batteria attiva", HealthLevel.WARNING, "Il sistema potrebbe ritardare il rilevamento", HealthAction.OPEN_BATTERY_SETTINGS),
            )
            add(
                when {
                    s.vehicles.isEmpty() -> HealthItem("Nessun veicolo registrato", HealthLevel.ERROR, "Aggiungi targa e Bluetooth dell'auto", HealthAction.OPEN_VEHICLES)
                    s.vehicles.none { it.bluetoothAddress != null } -> HealthItem("Bluetooth dell'auto non associato", HealthLevel.WARNING, "Senza, ti chiederemo sempre conferma", HealthAction.OPEN_VEHICLES)
                    else -> HealthItem("Veicolo associato", HealthLevel.OK)
                },
            )
            add(
                if (s.paymentMandateValid) HealthItem("Pagamento: ${s.paymentMethodLabel}", HealthLevel.OK)
                else HealthItem("Nessun metodo di pagamento", HealthLevel.ERROR, "Le soste non possono essere avviate", HealthAction.OPEN_PAYMENTS),
            )
            add(
                if (g.zones.zones.isEmpty()) HealthItem("Nessuna zona a pagamento disponibile", HealthLevel.ERROR, "La tua città non è ancora coperta")
                else HealthItem("Zone disponibili: ${g.zones.zones.size}", HealthLevel.OK),
            )
            MonitoringService.lastStartError?.let { add(HealthItem(it, HealthLevel.WARNING, "Apri l'app prima di partire")) }
        }
    }

    fun overall(items: List<HealthItem>) = when {
        items.any { it.level == HealthLevel.ERROR } -> HealthLevel.ERROR
        items.any { it.level == HealthLevel.WARNING } -> HealthLevel.WARNING
        else -> HealthLevel.OK
    }
}
