package com.magnostico.radarrio.data

enum class DroneTransport(val label: String) {
    BT4("BT4"),
    BT5_LR("BT5 LR"),
    WIFI_BEACON("Wi-Fi Beacon"),
    WIFI_NAN("Wi-Fi NAN"),
}

enum class DroneUaType(val code: Int, val labelPt: String) {
    NONE(0, "Drone"),
    AEROPLANE(1, "Asa Fixa"),
    HELICOPTER_MULTIROTOR(2, "Multirrotor"),
    GYROPLANE(3, "Giroplano"),
    HYBRID_LIFT(4, "Híbrido VTOL"),
    ORNITHOPTER(5, "Ornitóptero"),
    GLIDER(6, "Planador"),
    KITE(7, "Pipa"),
    FREE_BALLOON(8, "Balão Livre"),
    CAPTIVE_BALLOON(9, "Balão Cativo"),
    AIRSHIP(10, "Dirigível"),
    PARACHUTE(11, "Paraquedas"),
    ROCKET(12, "Foguete"),
    TETHERED(13, "Cativo"),
    GROUND_OBSTACLE(14, "Obstáculo"),
    OTHER(15, "Outro UAS"),
    ;

    companion object {
        fun fromCode(code: Int): DroneUaType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

enum class DroneFlightStatus(val code: Int, val labelPt: String) {
    UNDECLARED(0, "Não informado"),
    GROUND(1, "No solo"),
    AIRBORNE(2, "Em voo"),
    EMERGENCY(3, "Emergência"),
    SYSTEM_FAILURE(4, "Falha Remote ID"),
    ;

    companion object {
        fun fromCode(code: Int): DroneFlightStatus = entries.firstOrNull { it.code == code } ?: UNDECLARED
    }
}

data class DroneConfig(
    val scanningEnabled: Boolean = true,
    val alertsEnabled: Boolean = true,
    val alertRadiusM: Int = 500,          // default 500 m (100..1500 m)
    val silentAlerts: Boolean = false,
    val showOnMap: Boolean = true,
    val showInSkyView: Boolean = true,
)

data class DroneScannerStatus(
    val scanning: Boolean = false,
    val btSupported: Boolean = false,
    val btEnabled: Boolean = false,
    val bt5LongRangeSupported: Boolean = false,
    val btActive: Boolean = false,
    val wifiBeaconActive: Boolean = false,
    val wifiNanSupported: Boolean = false,
    val wifiNanActive: Boolean = false,
    val hasBluetoothPermission: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val hasNearbyWifiPermission: Boolean = false,
    val wifiThrottledHint: Boolean = false,
    val statusMessage: String = "Aguardando permissões de Bluetooth/Wi-Fi...",
)

data class DroneDetection(
    val id: String,                        // internal stable key (never exposes raw serial)
    val maskedSerial: String,              // privacy-safe partial ID, e.g. "••••3F9A"
    val displayLabel: String,              // e.g. "Multirrotor ••••3F9A" or "Drone ••••3F9A"
    val uaType: DroneUaType = DroneUaType.HELICOPTER_MULTIROTOR,
    val status: DroneFlightStatus = DroneFlightStatus.AIRBORNE,
    val selfIdText: String = "",
    val transport: DroneTransport = DroneTransport.BT4,
    val rssiDbm: Int = -99,
    val lat: Double? = null,
    val lon: Double? = null,
    val altitudeGeoM: Double? = null,
    val altitudeBaroM: Double? = null,
    val heightAglM: Double? = null,
    val displayAltitudeM: Int? = null,     // best height/altitude in meters
    val speedMs: Double? = null,
    val verticalSpeedMs: Double? = null,
    val trackDeg: Double? = null,
    val pilotLat: Double? = null,
    val pilotLon: Double? = null,
    val pilotAltM: Double? = null,
    val pilotLocationTypeLabel: String = "Piloto / Decolagem",
    val distM: Double? = null,
    val bearingDeg: Double? = null,
    val dirSigla: String = "--",
    val dirNome: String = "--",
    val elevDeg: Int? = null,
    val firstSeenMs: Long = 0L,
    val lastSeenMs: Long = 0L,
    val ageSec: Int = 0,
    val trackedSec: Int = 0,
    val signalLost: Boolean = false,       // true when ageSec > 30
    val inAlertRadius: Boolean = false,
    val trail: List<Pair<Double, Double>> = emptyList(),
)

data class DroneAlertEvent(
    val droneId: String,
    val messagePt: String,
    val timestampMs: Long,
)

data class DroneSnapshot(
    val updatedAtMs: Long = 0L,
    val config: DroneConfig = DroneConfig(),
    val scanner: DroneScannerStatus = DroneScannerStatus(),
    val drones: List<DroneDetection> = emptyList(),
    val lastAlert: DroneAlertEvent? = null,
)

object DronePrivacy {
    /**
     * Masks a full Remote ID serial number or operator ID so only the last 4 visible characters
     * are shown in UI lists, details, and notifications — never exposing full serials.
     */
    fun maskSerial(rawSerial: String?): String {
        val clean = rawSerial?.trim()?.filter { it.isLetterOrDigit() || it == '-' || it == '_' } ?: ""
        if (clean.isEmpty()) return "Sem ID"
        if (clean.length <= 4) return "••••"
        return "••••${clean.takeLast(4).uppercase()}"
    }
}
