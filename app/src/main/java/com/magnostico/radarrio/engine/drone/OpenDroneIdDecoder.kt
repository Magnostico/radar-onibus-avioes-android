package com.magnostico.radarrio.engine.drone

import com.magnostico.radarrio.data.DroneFlightStatus
import com.magnostico.radarrio.data.DronePrivacy
import com.magnostico.radarrio.data.DroneUaType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Pure-Kotlin passive decoder for OpenDroneID / ASTM F3411-22a / ASD-STAN EN 4709-002 messages.
 * Reference specification: opendroneid/receiver-android (Apache-2.0).
 *
 * Supports:
 * - Bluetooth 4 Legacy & Bluetooth 5 Extended/Long Range Service Data (UUID 0xFFFA, app code 0x0D)
 * - Wi-Fi Beacon Vendor-Specific Information Element (ID 221, OUI FA:0B:BC, type 0x0D)
 * - Wi-Fi NAN (Neighbor Awareness Network, service "org.opendroneid.remoteid")
 * - Message types: Basic ID (0x0), Location/Vector (0x1), Self-ID (0x3), System (0x4),
 *   Operator ID (0x5), and Message Pack (0xF).
 *
 * Privacy: Full serial numbers are hashed internally for session correlation and immediately masked
 * to only the last 4 characters before leaving the decoder.
 */
object OpenDroneIdDecoder {

    const val ODID_MESSAGE_SIZE = 25
    const val ODID_APP_CODE: Byte = 0x0D
    const val ODID_WIFI_BEACON_EID = 221
    const val ODID_SERVICE_UUID_16 = 0xFFFA
    const val ODID_SERVICE_UUID_STR = "0000FFFA-0000-1000-8000-00805F9B34FB"
    const val ODID_NAN_SERVICE_NAME = "org.opendroneid.remoteid"

    // ASD-STAN / OpenDroneID Vendor OUI: FA:0B:BC
    val ODID_VENDOR_OUI = byteArrayOf(0xFA.toByte(), 0x0B.toByte(), 0xBC.toByte())

    const val MSG_TYPE_BASIC_ID = 0x0
    const val MSG_TYPE_LOCATION = 0x1
    const val MSG_TYPE_AUTH = 0x2
    const val MSG_TYPE_SELF_ID = 0x3
    const val MSG_TYPE_SYSTEM = 0x4
    const val MSG_TYPE_OPERATOR_ID = 0x5
    const val MSG_TYPE_PACK = 0xF

    data class DecodedBasicId(
        val idType: Int,
        val uaType: DroneUaType,
        val correlationHash: String,   // SHA-256 prefix for internal session correlation (never shown)
        val maskedSerial: String,      // Privacy-safe partial ID ("••••3F9A")
    )

    data class DecodedLocation(
        val status: DroneFlightStatus,
        val heightTypeAgl: Boolean,
        val trackDeg: Double?,         // 0..360 deg (null if unknown / 361)
        val speedHMs: Double?,         // horizontal ground speed m/s
        val speedVMs: Double?,         // vertical speed m/s
        val lat: Double?,              // WGS-84 degrees
        val lon: Double?,              // WGS-84 degrees
        val altitudeBaroM: Double?,    // pressure altitude (m)
        val altitudeGeoM: Double?,     // geodetic altitude (m)
        val heightM: Double?,          // height above takeoff or AGL (m)
        val timestampTenths: Int?,
    )

    data class DecodedSelfId(
        val descType: Int,
        val description: String,
    )

    data class DecodedSystem(
        val operatorLocationType: Int, // 0=Takeoff, 1=Live GNSS Pilot, 2=Fixed
        val operatorLat: Double?,
        val operatorLon: Double?,
        val operatorAltitudeGeoM: Double?,
    )

    data class DecodedOperatorId(
        val operatorIdType: Int,
        val maskedOperatorId: String,
    )

    data class DecodedPacket(
        val basicId: DecodedBasicId? = null,
        val location: DecodedLocation? = null,
        val selfId: DecodedSelfId? = null,
        val system: DecodedSystem? = null,
        val operatorId: DecodedOperatorId? = null,
    ) {
        val isEmpty: Boolean
            get() = basicId == null && location == null && selfId == null && system == null && operatorId == null
    }

    /**
     * Decodes Bluetooth 4 / Bluetooth 5 Service Data payload for UUID 0xFFFA.
     * Layout: [0]=0x0D (AppCode), [1]=MsgCounter, [2..end]=Raw OpenDroneID message or Message Pack.
     */
    fun decodeBluetoothServiceData(serviceData: ByteArray): DecodedPacket? {
        if (serviceData.size < 2 + ODID_MESSAGE_SIZE) return null
        if (serviceData[0] != ODID_APP_CODE) return null
        return decodeRawPayload(serviceData, offset = 2, length = serviceData.size - 2)
    }

    /**
     * Decodes Wi-Fi Beacon Vendor-Specific IE body (bytes after Element ID 221 & Length).
     * Layout: [0..2]=OUI (FA:0B:BC), [3]=0x0D (Vendor Type), [4]=MsgCounter, [5..end]=ODID payload.
     */
    fun decodeWifiBeaconVendorIe(ieBytes: ByteArray): DecodedPacket? {
        if (ieBytes.size < 5 + ODID_MESSAGE_SIZE) return null
        if (ieBytes[0] != ODID_VENDOR_OUI[0] ||
            ieBytes[1] != ODID_VENDOR_OUI[1] ||
            ieBytes[2] != ODID_VENDOR_OUI[2] ||
            ieBytes[3] != ODID_APP_CODE
        ) {
            return null
        }
        return decodeRawPayload(ieBytes, offset = 5, length = ieBytes.size - 5)
    }

    /**
     * Decodes Wi-Fi NAN (Neighbor Awareness Network) Service Specific Info payload.
     * Per ASTM F3411, NAN SSI begins directly with the OpenDroneID message / Message Pack
     * (or optionally [0x0D, counter, payload] on some transmitters).
     */
    fun decodeWifiNanServiceInfo(ssi: ByteArray): DecodedPacket? {
        if (ssi.size < ODID_MESSAGE_SIZE) return null
        // Check optional [0x0D, counter, ...] wrapper first
        if (ssi.size >= 2 + ODID_MESSAGE_SIZE && ssi[0] == ODID_APP_CODE) {
            val wrapped = decodeRawPayload(ssi, offset = 2, length = ssi.size - 2)
            if (wrapped != null && !wrapped.isEmpty) return wrapped
        }
        return decodeRawPayload(ssi, offset = 0, length = ssi.size)
    }

    /**
     * Decodes either a single 25-byte OpenDroneID message or a Message Pack (type 0xF).
     */
    fun decodeRawPayload(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): DecodedPacket? {
        if (offset < 0 || length < 3 || offset + length > data.size) return null
        val header = data[offset].toInt() and 0xFF
        val msgType = (header ushr 4) and 0x0F
        val protoVer = header and 0x0F
        if (protoVer > 3) return null

        var basicId: DecodedBasicId? = null
        var location: DecodedLocation? = null
        var selfId: DecodedSelfId? = null
        var system: DecodedSystem? = null
        var operatorId: DecodedOperatorId? = null

        fun applySingleMessage(off: Int) {
            if (off + ODID_MESSAGE_SIZE > data.size) return
            val h = data[off].toInt() and 0xFF
            when ((h ushr 4) and 0x0F) {
                MSG_TYPE_BASIC_ID -> decodeBasicId(data, off)?.let { if (basicId == null) basicId = it }
                MSG_TYPE_LOCATION -> decodeLocation(data, off)?.let { location = it }
                MSG_TYPE_SELF_ID -> decodeSelfId(data, off)?.let { selfId = it }
                MSG_TYPE_SYSTEM -> decodeSystem(data, off)?.let { system = it }
                MSG_TYPE_OPERATOR_ID -> decodeOperatorId(data, off)?.let { operatorId = it }
            }
        }

        if (msgType == MSG_TYPE_PACK) {
            val singleSize = data[offset + 1].toInt() and 0xFF
            val count = data[offset + 2].toInt() and 0xFF
            if (singleSize != ODID_MESSAGE_SIZE || count !in 1..10) return null
            val needed = 3 + count * ODID_MESSAGE_SIZE
            if (length < needed) {
                // Decode as many complete 25-byte messages as fit
                val avail = (length - 3) / ODID_MESSAGE_SIZE
                for (i in 0 until avail) {
                    applySingleMessage(offset + 3 + i * ODID_MESSAGE_SIZE)
                }
            } else {
                for (i in 0 until count) {
                    applySingleMessage(offset + 3 + i * ODID_MESSAGE_SIZE)
                }
            }
        } else {
            if (length < ODID_MESSAGE_SIZE) return null
            applySingleMessage(offset)
        }

        val packet = DecodedPacket(basicId, location, selfId, system, operatorId)
        return if (packet.isEmpty) null else packet
    }

    fun decodeBasicId(data: ByteArray, off: Int): DecodedBasicId? {
        if (off + ODID_MESSAGE_SIZE > data.size) return null
        val b1 = data[off + 1].toInt() and 0xFF
        val idType = (b1 ushr 4) and 0x0F
        val uaType = DroneUaType.fromCode(b1 and 0x0F)

        val rawId = if (idType == 3) {
            // UTM Assigned UUID (16 raw bytes -> hex string)
            val sb = StringBuilder()
            for (i in 0 until 16) {
                sb.append(String.format("%02X", data[off + 2 + i].toInt() and 0xFF))
            }
            sb.toString()
        } else {
            extractAscii(data, off + 2, 20)
        }

        val hash = if (rawId.isNotBlank()) sha256Prefix(rawId) else ""
        return DecodedBasicId(
            idType = idType,
            uaType = uaType,
            correlationHash = hash,
            maskedSerial = DronePrivacy.maskSerial(rawId),
        )
    }

    fun decodeLocation(data: ByteArray, off: Int): DecodedLocation? {
        if (off + ODID_MESSAGE_SIZE > data.size) return null
        val b1 = data[off + 1].toInt() and 0xFF
        val status = DroneFlightStatus.fromCode((b1 ushr 4) and 0x0F)
        val heightTypeAgl = ((b1 ushr 2) and 0x01) == 1
        val ewDir = ((b1 ushr 1) and 0x01) == 1
        val speedMult = (b1 and 0x01) == 1

        val dirRaw = data[off + 2].toInt() and 0xFF
        val trackDeg: Double? = if (dirRaw <= 180) {
            val d = dirRaw.toDouble() + if (ewDir) 180.0 else 0.0
            if (d <= 360.0) d % 360.0 else null
        } else {
            null
        }

        val speedHRaw = data[off + 3].toInt() and 0xFF
        val speedHMs: Double? = if (speedHRaw == 255) {
            null
        } else if (!speedMult) {
            speedHRaw * 0.25
        } else {
            speedHRaw * 0.75 + 255.0 * 0.25
        }

        val speedVRaw = data[off + 4].toInt() // signed int8 (-128..127)
        val speedVMs: Double? = if (speedVRaw == 63) null else speedVRaw * 0.5

        val latRaw = readInt32Le(data, off + 5)
        val lonRaw = readInt32Le(data, off + 9)
        val latCand = latRaw * 1e-7
        val lonCand = lonRaw * 1e-7
        val validCoords = (latRaw != 0 || lonRaw != 0) &&
            abs(latCand) <= 90.0 && abs(lonCand) <= 180.0

        val baroRaw = readUInt16Le(data, off + 13)
        val geoRaw = readUInt16Le(data, off + 15)
        val heightRaw = readUInt16Le(data, off + 17)

        val altBaro = if (baroRaw == 0) null else baroRaw * 0.5 - 1000.0
        val altGeo = if (geoRaw == 0) null else geoRaw * 0.5 - 1000.0
        val heightM = if (heightRaw == 0) null else heightRaw * 0.5 - 1000.0

        val tsRaw = readUInt16Le(data, off + 21)
        val tsTenths = if (tsRaw == 0xFFFF) null else tsRaw

        return DecodedLocation(
            status = status,
            heightTypeAgl = heightTypeAgl,
            trackDeg = trackDeg,
            speedHMs = speedHMs,
            speedVMs = speedVMs,
            lat = if (validCoords) latCand else null,
            lon = if (validCoords) lonCand else null,
            altitudeBaroM = altBaro,
            altitudeGeoM = altGeo,
            heightM = heightM,
            timestampTenths = tsTenths,
        )
    }

    fun decodeSelfId(data: ByteArray, off: Int): DecodedSelfId? {
        if (off + ODID_MESSAGE_SIZE > data.size) return null
        val descType = data[off + 1].toInt() and 0xFF
        val desc = extractAscii(data, off + 2, 23)
        return DecodedSelfId(descType = descType, description = desc)
    }

    fun decodeSystem(data: ByteArray, off: Int): DecodedSystem? {
        if (off + ODID_MESSAGE_SIZE > data.size) return null
        val flags = data[off + 1].toInt() and 0xFF
        val opLocType = flags and 0x03
        val opLatRaw = readInt32Le(data, off + 2)
        val opLonRaw = readInt32Le(data, off + 6)
        val latCand = opLatRaw * 1e-7
        val lonCand = opLonRaw * 1e-7
        val validCoords = (opLatRaw != 0 || opLonRaw != 0) &&
            abs(latCand) <= 90.0 && abs(lonCand) <= 180.0
        val opAltRaw = readUInt16Le(data, off + 18)
        val opAlt = if (opAltRaw == 0) null else opAltRaw * 0.5 - 1000.0
        return DecodedSystem(
            operatorLocationType = opLocType,
            operatorLat = if (validCoords) latCand else null,
            operatorLon = if (validCoords) lonCand else null,
            operatorAltitudeGeoM = opAlt,
        )
    }

    fun decodeOperatorId(data: ByteArray, off: Int): DecodedOperatorId? {
        if (off + ODID_MESSAGE_SIZE > data.size) return null
        val opType = data[off + 1].toInt() and 0xFF
        val raw = extractAscii(data, off + 2, 20)
        return DecodedOperatorId(
            operatorIdType = opType,
            maskedOperatorId = DronePrivacy.maskSerial(raw),
        )
    }

    private fun extractAscii(data: ByteArray, off: Int, maxLen: Int): String {
        val sb = StringBuilder()
        val end = minOf(data.size, off + maxLen)
        for (i in off until end) {
            val b = data[i].toInt() and 0xFF
            if (b == 0) break
            if (b in 32..126) sb.append(b.toChar())
        }
        return sb.toString().trim()
    }

    private fun readInt32Le(data: ByteArray, off: Int): Int =
        ByteBuffer.wrap(data, off, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun readUInt16Le(data: ByteArray, off: Int): Int =
        ((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8))

    private fun sha256Prefix(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(16) {
            for (i in 0 until 8) {
                append(String.format("%02x", digest[i].toInt() and 0xFF))
            }
        }
    }
}
