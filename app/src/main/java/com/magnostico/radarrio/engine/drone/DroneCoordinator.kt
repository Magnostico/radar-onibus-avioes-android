package com.magnostico.radarrio.engine.drone

import android.content.Context
import com.magnostico.radarrio.alerts.RadarAlertManager
import com.magnostico.radarrio.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates strictly local, passive OpenDroneID (Remote ID) listening & 1 Hz state evaluation.
 * Zero network calls, zero hardcoded coordinates, zero telemetry upload.
 */
class DroneCoordinator(
    private val context: Context,
    private val store: ConfigStore = ConfigStore(context),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = DroneRadarEngine()
    private val alertManager = RadarAlertManager(context)

    @Volatile private var userLat: Double = 0.0
    @Volatile private var userLon: Double = 0.0
    @Volatile private var userAltM: Double = 0.0
    @Volatile private var config: DroneConfig = store.loadDroneConfig()
    @Volatile private var scannerStatus: DroneScannerStatus = DroneScannerStatus()
    @Volatile private var lastAlert: DroneAlertEvent? = null

    private val _snapshot = MutableStateFlow(DroneSnapshot(config = config))
    val snapshot: StateFlow<DroneSnapshot> = _snapshot.asStateFlow()

    private val scanner = DroneRemoteIdScanner(
        context = context,
        onPacket = { sourceKey, transport, rssi, packet ->
            engine.onDecodedPacket(sourceKey, transport, rssi, packet, System.currentTimeMillis())
        },
        onStatusChanged = { st ->
            scannerStatus = st
            emitSnapshotNow()
        },
    )

    private var tickJob: Job? = null

    fun start(initialLat: Double, initialLon: Double) {
        userLat = initialLat
        userLon = initialLon
        scannerStatus = scanner.currentStatus()
        if (config.scanningEnabled) {
            scanner.start()
        }
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                evaluateAndEmit()
                delay(1000L)
            }
        }
    }

    fun onObserverLocationChanged(lat: Double, lon: Double, altM: Double = 0.0) {
        userLat = lat
        userLon = lon
        if (altM != 0.0) userAltM = altM
        evaluateAndEmit()
    }

    fun onPermissionsOrHardwareChanged() {
        if (config.scanningEnabled) {
            scanner.start()
        } else {
            scannerStatus = scanner.currentStatus()
            emitSnapshotNow()
        }
    }

    fun updateConfig(transform: (DroneConfig) -> DroneConfig) {
        val prev = config
        val next = transform(prev)
        config = next
        scope.launch(Dispatchers.IO) {
            store.saveDroneConfig(next)
        }
        if (prev.scanningEnabled != next.scanningEnabled) {
            if (next.scanningEnabled) scanner.start() else scanner.stop()
        }
        evaluateAndEmit()
    }

    private fun evaluateAndEmit() {
        val nowMs = System.currentTimeMillis()
        val cfg = config
        val (drones, newAlerts) = engine.evaluate(
            userLat = userLat,
            userLon = userLon,
            userAltM = userAltM,
            config = cfg,
            nowMs = nowMs,
        )

        if (newAlerts.isNotEmpty()) {
            val latest = newAlerts.last()
            lastAlert = latest
            val radarCfg = store.loadConfig()
            val silent = cfg.silentAlerts || radarCfg.silenciarAlertas
            alertManager.onDroneAlert(silent = silent, vibrateEnabled = radarCfg.vibrarAlertas)
            com.magnostico.radarrio.alerts.DroneAlertNotifier.notifyNearbyDrone(context, latest, silent)
        }

        _snapshot.value = DroneSnapshot(
            updatedAtMs = nowMs,
            config = cfg,
            scanner = scannerStatus,
            drones = drones,
            lastAlert = lastAlert,
        )
    }

    private fun emitSnapshotNow() {
        _snapshot.value = _snapshot.value.copy(
            config = config,
            scanner = scannerStatus,
        )
    }

    fun stop() {
        tickJob?.cancel()
        scanner.stop()
        alertManager.release()
        scope.cancel()
    }
}
