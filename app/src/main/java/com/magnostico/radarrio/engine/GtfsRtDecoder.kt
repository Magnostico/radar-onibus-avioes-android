package com.magnostico.radarrio.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GtfsRawVehicle(
    val entityId: String,
    val routeId: String,
    val directionId: Int?,
    val vehicleId: String,
    val vehicleLabel: String,
    val latitude: Double,
    val longitude: Double,
    val bearing: Double?,
    val speedMs: Double,
    val timestamp: Long,
)

data class GtfsFeedResult(
    val headerTimestamp: Long,
    val vehicles: List<GtfsRawVehicle>,
)

/**
 * Zero-dependency Protobuf wire-format decoder for GTFS-RT v2.0 VehiclePositions feeds.
 * Verified against Prefeitura do Rio de Janeiro GTFS-RT feed (dados.mobilidade.rio).
 */
object GtfsRtDecoder {

    private class Reader(
        private val data: ByteArray,
        private var pos: Int,
        private val end: Int,
    ) {
        fun hasMore(): Boolean = pos < end

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < end && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readFloat(): Float {
            if (pos + 4 > end) {
                pos = end
                return 0f
            }
            val bits = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return Float.fromBits(bits)
        }

        fun readBytesBounds(): Pair<Int, Int> {
            val len = readVarint().toInt().coerceAtLeast(0)
            val start = pos
            val nextEnd = (start + len).coerceAtMost(end)
            pos = nextEnd
            return start to nextEnd
        }

        fun readString(): String {
            val (s, e) = readBytesBounds()
            return if (e > s) String(data, s, e - s, Charsets.UTF_8) else ""
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(end)
                2 -> readBytesBounds()
                5 -> pos = (pos + 4).coerceAtMost(end)
                else -> pos = end
            }
        }
    }

    fun decode(bytes: ByteArray): GtfsFeedResult {
        val reader = Reader(bytes, 0, bytes.size)
        var headerTs = 0L
        val vehicles = ArrayList<GtfsRawVehicle>(512)

        while (reader.hasMore()) {
            val tag = reader.readVarint()
            if (tag == 0L) break
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()

            when {
                fieldNum == 1 && wireType == 2 -> {
                    val (s, e) = reader.readBytesBounds()
                    headerTs = parseHeader(bytes, s, e)
                }
                fieldNum == 2 && wireType == 2 -> {
                    val (s, e) = reader.readBytesBounds()
                    parseEntity(bytes, s, e)?.let { vehicles.add(it) }
                }
                else -> reader.skip(wireType)
            }
        }
        return GtfsFeedResult(headerTs, vehicles)
    }

    private fun parseHeader(bytes: ByteArray, start: Int, end: Int): Long {
        val r = Reader(bytes, start, end)
        var ts = 0L
        while (r.hasMore()) {
            val tag = r.readVarint()
            if (tag == 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x07L).toInt()
            if (fn == 3 && wt == 0) {
                ts = r.readVarint()
            } else {
                r.skip(wt)
            }
        }
        return ts
    }

    private fun parseEntity(bytes: ByteArray, start: Int, end: Int): GtfsRawVehicle? {
        val r = Reader(bytes, start, end)
        var entityId = ""
        var vpStart = -1
        var vpEnd = -1

        while (r.hasMore()) {
            val tag = r.readVarint()
            if (tag == 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x07L).toInt()
            when {
                fn == 1 && wt == 2 -> entityId = r.readString()
                fn == 4 && wt == 2 -> {
                    val (s, e) = r.readBytesBounds()
                    vpStart = s
                    vpEnd = e
                }
                else -> r.skip(wt)
            }
        }
        if (vpStart < 0) return null
        return parseVehiclePosition(bytes, vpStart, vpEnd, entityId)
    }

    private fun parseVehiclePosition(
        bytes: ByteArray,
        start: Int,
        end: Int,
        entityId: String,
    ): GtfsRawVehicle? {
        val r = Reader(bytes, start, end)
        var routeId = ""
        var directionId: Int? = null
        var lat = Double.NaN
        var lon = Double.NaN
        var bearing: Double? = null
        var speedMs = 0.0
        var timestamp = 0L
        var vehId = ""
        var vehLabel = ""

        while (r.hasMore()) {
            val tag = r.readVarint()
            if (tag == 0L) break
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x07L).toInt()
            when {
                fn == 1 && wt == 2 -> {
                    val (s, e) = r.readBytesBounds()
                    val tripR = Reader(bytes, s, e)
                    while (tripR.hasMore()) {
                        val t = tripR.readVarint()
                        if (t == 0L) break
                        val tfn = (t ushr 3).toInt()
                        val twt = (t and 0x07L).toInt()
                        when {
                            tfn == 5 && twt == 2 -> routeId = tripR.readString()
                            tfn == 6 && twt == 0 -> directionId = tripR.readVarint().toInt()
                            else -> tripR.skip(twt)
                        }
                    }
                }
                fn == 2 && wt == 2 -> {
                    val (s, e) = r.readBytesBounds()
                    val posR = Reader(bytes, s, e)
                    while (posR.hasMore()) {
                        val t = posR.readVarint()
                        if (t == 0L) break
                        val pfn = (t ushr 3).toInt()
                        val pwt = (t and 0x07L).toInt()
                        when {
                            pfn == 1 && pwt == 5 -> lat = posR.readFloat().toDouble()
                            pfn == 2 && pwt == 5 -> lon = posR.readFloat().toDouble()
                            pfn == 3 && pwt == 5 -> {
                                val b = posR.readFloat().toDouble()
                                if (b > 0.0) bearing = b
                            }
                            pfn == 5 && pwt == 5 -> {
                                val sp = posR.readFloat().toDouble()
                                if (sp > 0.0) speedMs = sp
                            }
                            else -> posR.skip(pwt)
                        }
                    }
                }
                fn == 5 && wt == 0 -> timestamp = r.readVarint()
                fn == 8 && wt == 2 -> {
                    val (s, e) = r.readBytesBounds()
                    val vehR = Reader(bytes, s, e)
                    while (vehR.hasMore()) {
                        val t = vehR.readVarint()
                        if (t == 0L) break
                        val vfn = (t ushr 3).toInt()
                        val vwt = (t and 0x07L).toInt()
                        when {
                            vfn == 1 && vwt == 2 -> vehId = vehR.readString()
                            vfn == 2 && vwt == 2 -> vehLabel = vehR.readString()
                            else -> vehR.skip(vwt)
                        }
                    }
                }
                else -> r.skip(wt)
            }
        }

        if (lat.isNaN() || lon.isNaN()) return null
        return GtfsRawVehicle(
            entityId = entityId,
            routeId = routeId,
            directionId = directionId,
            vehicleId = vehId,
            vehicleLabel = vehLabel,
            latitude = lat,
            longitude = lon,
            bearing = bearing,
            speedMs = speedMs,
            timestamp = timestamp,
        )
    }
}
