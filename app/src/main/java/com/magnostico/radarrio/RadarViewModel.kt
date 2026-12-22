package com.magnostico.radarrio

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.magnostico.radarrio.data.RadarConfig
import com.magnostico.radarrio.data.RadarSnapshot
import com.magnostico.radarrio.engine.RadarCoordinator
import kotlinx.coroutines.flow.StateFlow

class RadarViewModel(application: Application) : AndroidViewModel(application) {
    private val coordinator = RadarCoordinator(application)
    val snapshot: StateFlow<RadarSnapshot> = coordinator.snapshot

    init {
        coordinator.start()
    }

    fun forceRefresh() = coordinator.forceRefresh()
    fun updateConfig(transform: (RadarConfig) -> RadarConfig) = coordinator.updateConfig(transform)
    fun triggerTestBus() = coordinator.triggerTestBusAlert()
    fun triggerTestFlight() = coordinator.triggerTestFlightAlert()
    fun resetBusCounter() = coordinator.resetBusCounter()
    fun resetFlightCounter() = coordinator.resetFlightCounter()

    override fun onCleared() {
        super.onCleared()
        coordinator.stop()
    }
}
