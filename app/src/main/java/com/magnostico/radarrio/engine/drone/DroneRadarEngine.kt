package com.magnostico.radarrio.engine.drone

import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Drone Remote ID tracking engine (100% local, zero network, unit-testable).
 *
 * Responsibilities:
 * - Correlates incoming OpenDroneID frames (Basic ID, Location, System, Self-ID) per transmitter.
 * - Computes distance, compass bearing, relative altitude, and sky elevation angle relative to
 *   the user's current position (GPS or map-picked point — zero hardcoded cities).
 * - Maintains recent trajectory trail (up to 60 points).
 * - Enforces expiration rules: > 30 s = signalLost, > 120 s = removed.
 * - Evaluates proximity alerts with non-repeat while active and cooldown after disappearance.
 */
class DroneRadarEngine {

    companion object {
        const val SIGNAL_LOST_SEC = 30
        const val REMOVE_AFTER_SEC = 120
        const val ALERT_REARM_COOLDOWN_MS = 180_000L // 3 minutes after disappearing before alerting same drone again
        const val MAX_TRAIL_POINTS = 60
    }

    private data class MutableDroneRecord(
        val id: String,
        var maskedSerial: String = "Sem ID",
        var uaType: DroneUaType = DroneUaType.HELICOPTER_MULTIROTOR,
        var status: DroneFlightStatus = DroneFlightStatus.AIRBORNE,
        var selfIdText: String = "",
        var transport: DroneTransport = DroneTransport.BT4,
        var rssiDbm: Int = -99,
        var lat: Double? = null,
        var lon: Double? = null,
        var altitudeGeoM: Double? = null,
        var altitudeBaroM: Double? = null,
        var heightAglM: Double? = null,
        var speedMs: Double? = null,
        var verticalSpeedMs: Double? = null,
        var trackDeg: Double? = null,
        var pilotLat: Double? = null,
        var pilotLon: Double? = null,
        var pilotAltM: Double? = null,
        var pilotLocationType: Int = 0,
        val firstSeenMs: Long,
        var lastSeenMs: Long,
        val trail: ArrayDeque<Pair<Double, Double>> = ArrayDeque(),
    )

    private val records = LinkedHashMap<String, MutableDroneRecord>()
    // Tracks currently alerted drone IDs so we never repeat alerts while it remains detected
    private val activeAlertedIds = HashSet<String>()
    // Tracks timestamp when an alerted drone vanished (>120s silent), enforcing re-alert cooldown after absence
    private val disappearedAtMs = HashMap<String, Long>()

    @Synchronized
    fun onDecodedPacket(
        sourceKey: String,
        transport: DroneTransport,
        rssiDbm: Int,
        packet: OpenDroneIdDecoder.DecodedPacket,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val stableId = packet.basicId?.correlationHash?.takeIf { it.isNotBlank() }?.let { "odid_$it" }
            ?: "src_${sourceKey.hashCode().toUInt().toString(16)}"

        // Merge with existing record by sourceKey or stableId if BasicID arrived after Location
        val fallbackKey = "src_${sourceKey.hashCode().toUInt().toString(16)}"
        val existing = records[stableId] ?: if (stableId != fallbackKey) {
            records.remove(fallbackKey)?.copy(id = stableId)?.also { records[stableId] = it }
        } else null

        val rec = existing ?: MutableDroneRecord(
            id = stableId,
            transport = transport,
            rssiDbm = rssiDbm,
            firstSeenMs = nowMs,
            lastSeenMs = nowMs,
        ).also { records[stableId] = it }

        rec.transport = transport
        if (rssiDbm in -120..-1) rec.rssiDbm = rssiDbm
        rec.lastSeenMs = nowMs

        packet.basicId?.let { b ->
            if (b.maskedSerial != "Sem ID") rec.maskedSerial = b.maskedSerial
            if (b.uaType != DroneUaType.NONE) rec.uaType = b.uaType
        }

        packet.location?.let { loc ->
            rec.status = loc.status
            if (loc.trackDeg != null) rec.trackDeg = loc.trackDeg
            if (loc.speedHMs != null) rec.speedMs = loc.speedHMs
            if (loc.speedVMs != null) rec.verticalSpeedMs = loc.speedVMs
            if (loc.altitudeGeoM != null) rec.altitudeGeoM = loc.altitudeGeoM
            if (loc.altitudeBaroM != null) rec.altitudeBaroM = loc.altitudeBaroM
            if (loc.heightM != null) rec.heightAglM = loc.heightM
            if (loc.lat != null && loc.lon != null) {
                val prev = rec.trail.lastOrNull()
                if (prev == null || GeoMath.distMeters(prev.first, prev.second, loc.lat, loc.lon) >= 2.0) {
                    rec.trail.addLast(loc.lat to loc.lon)
                    while (rec.trail.size > MAX_TRAIL_POINTS) rec.trail.removeFirst()
                }
                rec.lat = loc.lat
                rec.lon = loc.lon
            }
        }

        packet.selfId?.let { s ->
            if (s.description.isNotBlank()) rec.selfIdText = s.description
        }

        packet.system?.let { sys ->
            rec.pilotLocationType = sys.operatorLocationType
            if (sys.operatorLat != null && sys.operatorLon != null) {
                rec.pilotLat = sys.operatorLat
                rec.pilotLon = sys.operatorLon
            }
            if (sys.operatorAltitudeGeoM != null) {
                rec.pilotAltM = sys.operatorAltitudeGeoM
            }
        }
    }

    /**
     * Evaluates active drones relative to [userLat]/[userLon], expires stale entries (> 2 min),
     * flags signalLost (> 30 s), and returns sorted drones + any NEW proximity alert events.
     */
    @Synchronized
    fun evaluate(
        userLat: Double,
        userLon: Double,
        userAltM: Double,
        config: DroneConfig,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<List<DroneDetection>, List<DroneAlertEvent>> {
        // 1) Remove drones silent for > 120 seconds and record disappearance time for re-alert cooldown
        val expiredIds = records.entries
            .filter { (_, rec) -> ((nowMs - rec.lastSeenMs) / 1000L) > REMOVE_AFTER_SEC }
            .map { it.key }
        for (id in expiredIds) {
            records.remove(id)
            if (activeAlertedIds.remove(id)) {
                disappearedAtMs[id] = nowMs
            }
        }

        val detections = mutableListOf<DroneDetection>()
        val newAlerts = mutableListOf<DroneAlertEvent>()

        for (rec in records.values) {
            val ageSec = ((nowMs - rec.lastSeenMs) / 1000L).toInt().coerceAtLeast(0)
            val trackedSec = ((nowMs - rec.firstSeenMs) / 1000L).toInt().coerceAtLeast(0)
            val signalLost = ageSec > SIGNAL_LOST_SEC

            val (distM, bearingDeg, dirSigla, dirNome) = if (rec.lat != null && rec.lon != null) {
                val d = GeoMath.distMeters(userLat, userLon, rec.lat!!, rec.lon!!)
                val brg = GeoMath.calcBearing(userLat, userLon, rec.lat!!, rec.lon!!)
                val (s, n) = GeoMath.compassDir(brg)
                QuadLoc(d, brg, s, n)
            } else {
                QuadLoc(null, null, "--", "--")
            }

            // Relative height for sky elevation calculation & display
            val relAltM: Double? = when {
                rec.heightAglM != null && rec.heightAglM!! > -500.0 -> rec.heightAglM
                rec.altitudeGeoM != null && rec.pilotAltM != null -> rec.altitudeGeoM!! - rec.pilotAltM!!
                rec.altitudeGeoM != null -> rec.altitudeGeoM!! - userAltM
                rec.altitudeBaroM != null -> rec.altitudeBaroM!! - userAltM
                else -> null
            }

            val displayAltM: Int? = relAltM?.roundToInt()
                ?: rec.altitudeGeoM?.roundToInt()
                ?: rec.altitudeBaroM?.roundToInt()

            val elevDeg: Int? = if (distM != null && relAltM != null) {
                Math.toDegrees(atan2(relAltM, max(1.0, distM))).roundToInt().coerceIn(-89, 90)
            } else null

            val pilotLabel = when (rec.pilotLocationType) {
                0 -> "Decolagem"
                1 -> "Piloto (GNSS ao vivo)"
                2 -> "Local fixo do operador"
                else -> "Piloto / Decolagem"
            }

            val inAlert = !signalLost && distM != null && distM <= config.alertRadiusM.toDouble()
            val shortLabel = if (rec.maskedSerial != "Sem ID") {
                "${rec.uaType.labelPt} ${rec.maskedSerial}"
            } else {
                rec.uaType.labelPt
            }

            detections.add(
                DroneDetection(
                    id = rec.id,
                    maskedSerial = rec.maskedSerial,
                    displayLabel = shortLabel,
                    uaType = rec.uaType,
                    status = rec.status,
                    selfIdText = rec.selfIdText,
                    transport = rec.transport,
                    rssiDbm = rec.rssiDbm,
                    lat = rec.lat,
                    lon = rec.lon,
                    altitudeGeoM = rec.altitudeGeoM,
                    altitudeBaroM = rec.altitudeBaroM,
                    heightAglM = rec.heightAglM,
                    displayAltitudeM = displayAltM,
                    speedMs = rec.speedMs,
                    verticalSpeedMs = rec.verticalSpeedMs,
                    trackDeg = rec.trackDeg,
                    pilotLat = rec.pilotLat,
                    pilotLon = rec.pilotLon,
                    pilotAltM = rec.pilotAltM,
                    pilotLocationTypeLabel = pilotLabel,
                    distM = distM,
                    bearingDeg = bearingDeg,
                    dirSigla = dirSigla,
                    dirNome = dirNome,
                    elevDeg = elevDeg,
                    firstSeenMs = rec.firstSeenMs,
                    lastSeenMs = rec.lastSeenMs,
                    ageSec = ageSec,
                    trackedSec = trackedSec,
                    signalLost = signalLost,
                    inAlertRadius = inAlert,
                    trail = rec.trail.toList(),
                )
            )

            // Proximity alert: fire once per newly detected drone inside alertRadiusM;
            // never repeat while continuously tracked; only re-alert if it vanished AND returned after cooldown!
            if (config.alertsEnabled && inAlert && rec.id !in activeAlertedIds) {
                val vanishedAt = disappearedAtMs[rec.id]
                val cooledDown = vanishedAt == null || (nowMs - vanishedAt) >= ALERT_REARM_COOLDOWN_MS
                if (cooledDown) {
                    activeAlertedIds.add(rec.id)
                    disappearedAtMs.remove(rec.id)
                    val distStr = GeoMath.formatDist(distM!!)
                    val altStr = displayAltM?.let { ", altitude ${it} m" } ?: ""
                    val msg = "Drone a $distStr, a ${dirNome.lowercase()}$altStr"
                    newAlerts.add(DroneAlertEvent(rec.id, msg, nowMs))
                } else {
                    // Reappeared too soon after vanishing: treat as same session without repeating alert
                    activeAlertedIds.add(rec.id)
                }
            }
        }

        // Order: active signals first, then closest distance first, then strongest RSSI
        detections.sortWith(
            compareBy<DroneDetection> { it.signalLost }
                .thenBy { it.distM ?: Double.MAX_VALUE }
                .thenByDescending { it.rssiDbm }
        )

        return detections to newAlerts
    }

    @Synchronized
    fun clear() {
        records.clear()
        activeAlertedIds.clear()
        disappearedAtMs.clear()
    }

    private data class QuadLoc(
        val distM: Double?,
        val bearingDeg: Double?,
        val sigla: String,
        val nome: String,
    )
}
