package com.magnostico.radarrio

import com.magnostico.radarrio.data.DroneConfig
import com.magnostico.radarrio.data.DroneFlightStatus
import com.magnostico.radarrio.data.DroneTransport
import com.magnostico.radarrio.data.DroneUaType
import com.magnostico.radarrio.engine.drone.DroneRadarEngine
import com.magnostico.radarrio.engine.drone.OpenDroneIdDecoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos

class DroneStage4Test {

    private fun makePacket(serialHash: String, masked: String, lat: Double, lon: Double, heightM: Double): OpenDroneIdDecoder.DecodedPacket =
        OpenDroneIdDecoder.DecodedPacket(
            basicId = OpenDroneIdDecoder.DecodedBasicId(
                idType = 1,
                uaType = DroneUaType.HELICOPTER_MULTIROTOR,
                correlationHash = serialHash,
                maskedSerial = masked,
            ),
            location = OpenDroneIdDecoder.DecodedLocation(
                status = DroneFlightStatus.AIRBORNE,
                heightTypeAgl = true,
                trackDeg = 45.0,
                speedHMs = 9.0,
                speedVMs = 0.0,
                lat = lat,
                lon = lon,
                altitudeBaroM = heightM + 10.0,
                altitudeGeoM = heightM + 10.0,
                heightM = heightM,
                timestampTenths = 100,
            ),
        )

    @Test
    fun droneAlerts_respectRadiusNoRepeatAndCooldownAfterDisappearance() {
        val engine = DroneRadarEngine()
        val userLat = -22.5000
        val userLon = -41.9000
        val t0 = 1_800_000_000_000L

        // Helper: offset in meters North & East from user
        fun offset(northM: Double, eastM: Double): Pair<Double, Double> {
            val dLat = northM / 111_320.0
            val dLon = eastM / (111_320.0 * cos(Math.toRadians(userLat)))
            return (userLat + dLat) to (userLon + dLon)
        }

        // 1) Drone at ~700 m (outside default 500 m radius) -> NO alert
        val (farLat, farLon) = offset(700.0, 0.0)
        engine.onDecodedPacket("src1", DroneTransport.BT5_LR, -82, makePacket("hashA", "••••1111", farLat, farLon, 90.0), t0)
        val (_, alertsFar) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), t0 + 1_000L)
        assertTrue("Drone at 700m must NOT alert when radius is 500m", alertsFar.isEmpty())

        // 2) Drone moves inside 500 m (~280 m NE: 198m N, 198m E, alt 90 m) -> fires 1 alert!
        val (nearLat, nearLon) = offset(198.0, 198.0)
        engine.onDecodedPacket("src1", DroneTransport.BT5_LR, -64, makePacket("hashA", "••••1111", nearLat, nearLon, 90.0), t0 + 5_000L)
        val (_, alertsNear) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), t0 + 6_000L)
        assertEquals(1, alertsNear.size)
        assertTrue("Expected NE direction in alert: ${alertsNear[0].messagePt}", alertsNear[0].messagePt.contains("nordeste"))
        assertTrue("Expected altitude 90 m in alert: ${alertsNear[0].messagePt}", alertsNear[0].messagePt.contains("90 m"))

        // 3) Stays continuously detected for 5 minutes -> ZERO repeated alerts
        for (sec in 10..300 step 10) {
            engine.onDecodedPacket("src1", DroneTransport.BT5_LR, -64, makePacket("hashA", "••••1111", nearLat, nearLon, 90.0), t0 + sec * 1000L)
            val (_, rep) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), t0 + sec * 1000L + 500L)
            assertTrue("Must never repeat alert while continuously detected (t+${sec}s)", rep.isEmpty())
        }

        // 4) Drone disappears (> 120s silent after t0+300s -> expires at t0+425s)
        val expireTime = t0 + 425_000L
        val (dronesExp, _) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), expireTime)
        assertTrue(dronesExp.isEmpty())

        // 5) Brief reappearance only 30s after vanishing -> still within 3 min absence cooldown -> NO spam alert
        val tooSoon = expireTime + 30_000L
        engine.onDecodedPacket("src1", DroneTransport.BT5_LR, -65, makePacket("hashA", "••••1111", nearLat, nearLon, 90.0), tooSoon)
        val (_, alertsTooSoon) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), tooSoon + 1_000L)
        assertTrue("Reappearing < 3 min after vanishing should not spam alert", alertsTooSoon.isEmpty())

        // 6) Vanishes again and stays absent for 4 full minutes (>= 180s cooldown) -> DOES alert again!
        val expire2 = tooSoon + 125_000L
        engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), expire2)
        val longLater = expire2 + 240_000L
        engine.onDecodedPacket("src1", DroneTransport.BT5_LR, -62, makePacket("hashA", "••••1111", nearLat, nearLon, 80.0), longLater)
        val (_, alertsReturned) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = true, alertRadiusM = 500), longLater + 1_000L)
        assertEquals("Returning after extended absence should fire fresh alert", 1, alertsReturned.size)

        // 7) Disabled alerts toggle suppresses alerts cleanly
        val (near2Lat, near2Lon) = offset(150.0, 0.0)
        engine.onDecodedPacket("src2", DroneTransport.WIFI_BEACON, -60, makePacket("hashB", "••••2222", near2Lat, near2Lon, 60.0), longLater + 5_000L)
        val (_, alertsDisabled) = engine.evaluate(userLat, userLon, 10.0, DroneConfig(alertsEnabled = false, alertRadiusM = 500), longLater + 6_000L)
        assertTrue(alertsDisabled.isEmpty())
    }
}
