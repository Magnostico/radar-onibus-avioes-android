package com.magnostico.radarrio

import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.drone.DroneRadarEngine
import com.magnostico.radarrio.engine.drone.OpenDroneIdDecoder
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DroneStage1Test {

    // ASTM F3411-22a binary message encoders for deterministic byte-level test vectors
    private fun encodeBasicId(serial: String, uaType: Int = 2, idType: Int = 1): ByteArray {
        val b = ByteArray(25)
        b[0] = ((OpenDroneIdDecoder.MSG_TYPE_BASIC_ID shl 4) or 2).toByte()
        b[1] = ((idType shl 4) or (uaType and 0x0F)).toByte()
        val bytes = serial.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, b, 2, minOf(20, bytes.size))
        return b
    }

    private fun encodeLocation(
        lat: Double,
        lon: Double,
        altGeoM: Double,
        heightM: Double,
        speedHMs: Double,
        speedVMs: Double,
        trackDeg: Double,
        status: Int = 2,
    ): ByteArray {
        val b = ByteArray(25)
        b[0] = ((OpenDroneIdDecoder.MSG_TYPE_LOCATION shl 4) or 2).toByte()
        val ewFlag = if (trackDeg >= 180.0) 1 else 0
        val dirByte = (if (ewFlag == 1) trackDeg - 180.0 else trackDeg).toInt().coerceIn(0, 180)
        val speedMult = if (speedHMs > 254 * 0.25) 1 else 0
        val speedByte = if (speedMult == 0) (speedHMs / 0.25).toInt() else ((speedHMs - 63.75) / 0.75).toInt()
        b[1] = (((status and 0x0F) shl 4) or (1 shl 2) or (ewFlag shl 1) or speedMult).toByte()
        b[2] = dirByte.toByte()
        b[3] = speedByte.toByte()
        b[4] = (speedVMs / 0.5).toInt().toByte()

        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(5, (lat * 1e7).toInt())
        bb.putInt(9, (lon * 1e7).toInt())
        bb.putShort(13, ((altGeoM + 1000.0) / 0.5).toInt().toShort())
        bb.putShort(15, ((altGeoM + 1000.0) / 0.5).toInt().toShort())
        bb.putShort(17, ((heightM + 1000.0) / 0.5).toInt().toShort())
        return b
    }

    private fun encodeSystem(opLat: Double, opLon: Double, opAltM: Double, locType: Int = 1): ByteArray {
        val b = ByteArray(25)
        b[0] = ((OpenDroneIdDecoder.MSG_TYPE_SYSTEM shl 4) or 2).toByte()
        b[1] = (locType and 0x03).toByte()
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(2, (opLat * 1e7).toInt())
        bb.putInt(6, (opLon * 1e7).toInt())
        bb.putShort(18, ((opAltM + 1000.0) / 0.5).toInt().toShort())
        return b
    }

    private fun encodeSelfId(text: String): ByteArray {
        val b = ByteArray(25)
        b[0] = ((OpenDroneIdDecoder.MSG_TYPE_SELF_ID shl 4) or 2).toByte()
        b[1] = 0
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, b, 2, minOf(23, bytes.size))
        return b
    }

    private fun encodeMessagePack(vararg msgs: ByteArray): ByteArray {
        val out = ByteArray(3 + msgs.size * 25)
        out[0] = ((OpenDroneIdDecoder.MSG_TYPE_PACK shl 4) or 2).toByte()
        out[1] = 25
        out[2] = msgs.size.toByte()
        msgs.forEachIndexed { idx, m ->
            System.arraycopy(m, 0, out, 3 + idx * 25, 25)
        }
        return out
    }

    @Test
    fun openDroneIdDecoder_decodesBluetoothWifiBeaconAndNanMessagePacks() {
        val fullSerial = "1581F45TB230400A7K2P"
        val basic = encodeBasicId(fullSerial, uaType = 2, idType = 1)
        val loc = encodeLocation(
            lat = -22.8780,
            lon = -42.0180,
            altGeoM = 115.0,
            heightM = 85.0,
            speedHMs = 12.0,
            speedVMs = 1.5,
            trackDeg = 235.0, // tests EW +180 flag!
        )
        val sys = encodeSystem(opLat = -22.8800, opLon = -42.0200, opAltM = 30.0, locType = 1)
        val self = encodeSelfId("Filmagem Praia")
        val pack = encodeMessagePack(basic, loc, sys, self)

        // 1) Bluetooth Service Data (AppCode 0x0D + counter + pack)
        val btPayload = byteArrayOf(0x0D, 0x01) + pack
        val decBt = OpenDroneIdDecoder.decodeBluetoothServiceData(btPayload)
        assertNotNull(decBt)
        assertEquals("••••7K2P", decBt!!.basicId?.maskedSerial)
        assertFalse("Full serial must NEVER leak", decBt.basicId!!.maskedSerial.contains("1581F45TB"))
        assertEquals(DroneUaType.HELICOPTER_MULTIROTOR, decBt.basicId?.uaType)
        assertEquals(-22.8780, decBt.location!!.lat!!, 1e-5)
        assertEquals(-42.0180, decBt.location!!.lon!!, 1e-5)
        assertEquals(85.0, decBt.location!!.heightM!!, 0.5)
        assertEquals(12.0, decBt.location!!.speedHMs!!, 0.25)
        assertEquals(1.5, decBt.location!!.speedVMs!!, 0.25)
        assertEquals(235.0, decBt.location!!.trackDeg!!, 0.5)
        assertEquals(-22.8800, decBt.system!!.operatorLat!!, 1e-5)
        assertEquals("Filmagem Praia", decBt.selfId?.description)

        // 2) Wi-Fi Beacon Vendor IE (OUI FA:0B:BC + 0x0D + counter + pack)
        val wifiIe = byteArrayOf(0xFA.toByte(), 0x0B, 0xBC.toByte(), 0x0D, 0x02) + pack
        val decWifi = OpenDroneIdDecoder.decodeWifiBeaconVendorIe(wifiIe)
        assertNotNull(decWifi)
        assertEquals("••••7K2P", decWifi!!.basicId?.maskedSerial)
        assertEquals(85.0, decWifi.location!!.heightM!!, 0.5)

        // 3) Wi-Fi NAN Service Specific Info (raw pack directly)
        val decNan = OpenDroneIdDecoder.decodeWifiNanServiceInfo(pack)
        assertNotNull(decNan)
        assertEquals("••••7K2P", decNan!!.basicId?.maskedSerial)
    }

    @Test
    fun droneEngine_computesDistanceAzimuthElevationAndSignalExpiration() {
        val engine = DroneRadarEngine()
        val cfg = DroneConfig(alertsEnabled = true, alertRadiusM = 500)
        // Generic test location (Cabo Frio / arbitrary coordinate — zero hardcoded city dependency)
        val userLat = -22.8800
        val userLon = -42.0200
        val t0 = 1_800_000_000_000L

        // Drone ~300 m North-East (~212 m N, ~212 m E), height 100 m -> elevation ~ atan2(100, 300) ≈ 18°
        val droneLat = userLat + (212.0 / 111_320.0)
        val droneLon = userLon + (212.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(userLat))))

        val pack = encodeMessagePack(
            encodeBasicId("1581F45TB230400A99X1"),
            encodeLocation(droneLat, droneLon, altGeoM = 120.0, heightM = 100.0, speedHMs = 8.5, speedVMs = 0.0, trackDeg = 90.0),
            encodeSystem(userLat, userLon, opAltM = 20.0),
        )
        val decoded = OpenDroneIdDecoder.decodeRawPayload(pack)!!
        engine.onDecodedPacket("ble_AA:BB:CC", DroneTransport.BT5_LR, -68, decoded, nowMs = t0)

        // At t0 + 5s: active, inside 500m radius, NE, ~300m, ~18 deg elevation, fires 1 alert
        val (drones5, alerts5) = engine.evaluate(userLat, userLon, 20.0, cfg, nowMs = t0 + 5_000L)
        assertEquals(1, drones5.size)
        val d = drones5[0]
        assertEquals("••••99X1", d.maskedSerial)
        assertFalse(d.id.contains("1581F45TB"))
        assertFalse(d.displayLabel.contains("1581F45TB"))
        assertFalse(d.signalLost)
        assertEquals("NE", d.dirSigla)
        assertTrue("Expected ~300m dist, got ${d.distM}", d.distM!! in 280.0..320.0)
        assertTrue("Expected ~18 deg elevation, got ${d.elevDeg}", d.elevDeg!! in 16..21)
        assertEquals(1, alerts5.size)
        assertTrue(alerts5[0].messagePt.contains("nordeste", ignoreCase = true))

        // At t0 + 20s: still active -> MUST NOT repeat alert!
        val (drones20, alerts20) = engine.evaluate(userLat, userLon, 20.0, cfg, nowMs = t0 + 20_000L)
        assertEquals(1, drones20.size)
        assertFalse(drones20[0].signalLost)
        assertTrue("Alert must not repeat while drone stays detected", alerts20.isEmpty())

        // At t0 + 35s (> 30s): marked as signalLost, still kept on map/list until 120s
        val (drones35, _) = engine.evaluate(userLat, userLon, 20.0, cfg, nowMs = t0 + 35_000L)
        assertEquals(1, drones35.size)
        assertTrue("Drone silent > 30s must be marked signalLost", drones35[0].signalLost)

        // At t0 + 125s (> 120s / 2 min): removed completely!
        val (drones125, _) = engine.evaluate(userLat, userLon, 20.0, cfg, nowMs = t0 + 125_000L)
        assertTrue("Drone silent > 2 min must be removed", drones125.isEmpty())
    }
}
