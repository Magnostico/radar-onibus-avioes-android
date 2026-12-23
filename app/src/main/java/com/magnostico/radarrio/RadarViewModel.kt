package com.magnostico.radarrio

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.magnostico.radarrio.data.DroneConfig
import com.magnostico.radarrio.data.DroneSnapshot
import com.magnostico.radarrio.data.RadarConfig
import com.magnostico.radarrio.data.RadarSnapshot
import com.magnostico.radarrio.data.SkyConfig
import com.magnostico.radarrio.data.SkySnapshot
import com.magnostico.radarrio.engine.RadarCoordinator
import com.magnostico.radarrio.engine.drone.DroneCoordinator
import com.magnostico.radarrio.engine.sky.SkyCoordinator
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RadarViewModel(application: Application) : AndroidViewModel(application) {
    private val coordinator = RadarCoordinator(application)
    private val skyCoordinator = SkyCoordinator(application)
    private val droneCoordinator = DroneCoordinator(application)

    val snapshot: StateFlow<RadarSnapshot> = coordinator.snapshot
    val skySnapshot: StateFlow<SkySnapshot> = skyCoordinator.snapshot
    val droneSnapshot: StateFlow<DroneSnapshot> = droneCoordinator.snapshot

    init {
        coordinator.start()
        val initCfg = coordinator.snapshot.value.config
        skyCoordinator.start(initCfg.homeLat, initCfg.homeLon, initCfg.homeLabel)
        droneCoordinator.start(initCfg.homeLat, initCfg.homeLon)

        viewModelScope.launch {
            coordinator.snapshot
                .map { Triple(it.config.homeLat, it.config.homeLon, it.config.homeLabel) }
                .distinctUntilChanged()
                .collect { (lat, lon, label) ->
                    skyCoordinator.onObserverLocationChanged(lat, lon, label)
                    droneCoordinator.onObserverLocationChanged(lat, lon)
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

    // Drone (OpenDroneID Remote ID) controls
    fun updateDroneConfig(transform: (DroneConfig) -> DroneConfig) = droneCoordinator.updateConfig(transform)
    fun onDronePermissionsUpdated() = droneCoordinator.onPermissionsOrHardwareChanged()
    fun onUserAltitudeUpdated(altM: Double) {
        val cfg = coordinator.snapshot.value.config
        droneCoordinator.onObserverLocationChanged(cfg.homeLat, cfg.homeLon, altM)
    }

    override fun onCleared() {
        super.onCleared()
        coordinator.stop()
        skyCoordinator.stop()
        droneCoordinator.stop()
    }
}
