package it.smartparking.android

import android.app.Application
import it.smartparking.android.monitoring.MonitoringScheduler
import kotlinx.coroutines.launch

class SmartParkingApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.notifier.createChannels()
        // Ogni avvio del processo (anche se rilanciato dall'OS in background) riparte dal disco.
        graph.scope.launch {
            graph.runtime.recover()
            graph.processPending()
            MonitoringScheduler.sync(this@SmartParkingApp, graph)
        }
    }
}

val android.content.Context.graph: AppGraph get() = (applicationContext as SmartParkingApp).graph
