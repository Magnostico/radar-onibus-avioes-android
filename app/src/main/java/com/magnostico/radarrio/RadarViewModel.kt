package com.magnostico.radarrio

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.magnostico.radarrio.data.RadarConfig
import com.magnostico.radarrio.data.RadarSnapshot
import com.magnostico.radarrio.data.SkyConfig
import com.magnostico.radarrio.data.SkySnapshot
import com.magnostico.radarrio.engine.RadarCoordinator
import com.magnostico.radarrio.engine.sky.SkyCoordinator
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RadarViewModel(application: Application) : AndroidViewModel(application) {
    private val coordinator = RadarCoordinator(application)
    private val skyCoordinator = SkyCoordinator(application)

    val snapshot: StateFlow<RadarSnapshot> = coordinator.snapshot
    val skySnapshot: StateFlow<SkySnapshot> = skyCoordinator.snapshot

    init {
        coordinator.start()
        val initCfg = coordinator.snapshot.value.config
        skyCoordinator.start(initCfg.homeLat, initCfg.homeLon, initCfg.homeLabel)

        viewModelScope.launch {
            coordinator.snapshot
                .map { Triple(it.config.homeLat, it.config.homeLon, it.config.homeLabel) }
                .distinctUntilChanged()
                .collect { (lat, lon, label) ->
                    skyCoordinator.onObserverLocationChanged(lat, lon, label)
                }
        }
    }

    fun forceRefresh() = coordinator.forceRefresh()
    fun updateConfig(transform: (RadarConfig) -> RadarConfig) = coordinator.updateConfig(transform)
    fun triggerTestBus() = coordinator.triggerTestBusAlert()
    fun triggerTestFlight() = coordinator.triggerTestFlightAlert()
    fun resetBusCounter() = coordinator.resetBusCounter()
    fun resetFlightCounter() = coordinator.resetFlightCounter()

    // Sky (Astronomy) controls
    fun updateSkyConfig(transform: (SkyConfig) -> SkyConfig) = skyCoordinator.updateSkyConfig(transform)
    fun toggleWatchSkyEvent(eventId: String) = skyCoordinator.toggleWatchEvent(eventId)
    fun forceRefreshSky() = skyCoordinator.forceRefresh()
    fun getTrackedSatellites() = skyCoordinator.getTrackedSatellites()

    override fun onCleared() {
        super.onCleared()
        coordinator.stop()
        skyCoordinator.stop()
    }
}
