package it.smartparking.android.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import it.smartparking.android.graph
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.ui.screens.DashboardScreen
import it.smartparking.android.ui.screens.HistoryScreen
import it.smartparking.android.ui.screens.OnboardingScreen
import it.smartparking.android.ui.screens.PaymentsScreen
import it.smartparking.android.ui.screens.SessionScreen
import it.smartparking.android.ui.screens.SettingsScreen
import it.smartparking.android.ui.screens.VehiclesScreen
import it.smartparking.android.ui.theme.SmartParkingTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingSession = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingSession.value = intent.getStringExtra(EXTRA_SESSION_ID)
        val g = graph

        setContent {
            SmartParkingTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val settings by g.settings.state.collectAsState()
                    val nav = rememberNavController()
                    val openSession by pendingSession
                    LaunchedEffect(openSession, settings.onboardingDone) {
                        val id = openSession
                        if (id != null && settings.onboardingDone) {
                            nav.navigate("session/$id")
                            pendingSession.value = null
                        }
                    }
                    NavHost(nav, startDestination = if (settings.onboardingDone) "dashboard" else "onboarding") {
                        composable("onboarding") {
                            OnboardingScreen(g) {
                                nav.navigate("dashboard") { popUpTo("onboarding") { inclusive = true } }
                            }
                        }
                        composable("dashboard") { DashboardScreen(g, nav) }
                        composable("session/{id}") { SessionScreen(g, it.arguments?.getString("id")!!) { nav.popBackStack() } }
                        composable("history") { HistoryScreen(g, onOpen = { id -> nav.navigate("session/$id") }) { nav.popBackStack() } }
                        composable("vehicles") { VehiclesScreen(g) { nav.popBackStack() } }
                        composable("payments") { PaymentsScreen(g) { nav.popBackStack() } }
                        composable("settings") {
                            SettingsScreen(g, onDeleted = {
                                nav.navigate("onboarding") { popUpTo(0) }
                            }) { nav.popBackStack() }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // In primo piano l'avvio del servizio è sempre consentito: riallinea il monitoraggio.
        val g = graph
        g.scope.launch { MonitoringScheduler.sync(this@MainActivity, g); g.bump() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_SESSION_ID)?.let { pendingSession.value = it }
    }

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
    }
}
