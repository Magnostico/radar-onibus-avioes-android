package com.magnostico.radarrio

import com.magnostico.radarrio.engine.CorridorMap
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.engine.GtfsRtDecoder
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RadarCoreTest {

    @Test
    fun geoMath_distanceBearingAndCompass() {
        // Del Castilho to Galeao (~6-8 km NE)
        val d = GeoMath.distMeters(-22.881, -43.272, -22.810, -43.250)
        assertTrue("Expected ~8.2km, got $d", d in 7500.0..9000.0)
        val brg = GeoMath.calcBearing(-22.881, -43.272, -22.810, -43.250)
        val (sigla, _) = GeoMath.compassDir(brg)
        assertEquals("N", sigla)
        assertEquals("600 m", GeoMath.formatDist(600.0))
        assertEquals("1.85 km", GeoMath.formatDist(1850.0))
    }

    @Test
    fun corridorMap_loadsRotas371AndProjectsHome() {
        val file = File("src/main/assets/rotas_371.json")
        assertTrue("rotas_371.json must exist", file.exists())
        val map = CorridorMap()
        map.loadFromJson(file.readText(Charsets.UTF_8))
        assertTrue("CorridorMap should load both directions", map.loaded)
        map.setHome(-22.881, -43.272)
        assertTrue("dir 0 home should project onto Av. Dom Helder Camara", map.hasHomeOnCorridor(0))
        assertTrue("dir 1 home should project onto Av. Dom Helder Camara", map.hasHomeOnCorridor(1))
        val exported = map.exportForMap()
        assertTrue(exported.dir0Track.size > 10)
        assertTrue(exported.dir1Track.size > 10)
        assertTrue(exported.dir0Milestones.isNotEmpty())
    }

    @Test
    fun gtfsDecoder_decodesSyntheticVehiclePosition() {
        fun varint(v: Long): ByteArray {
            val out = ByteArrayOutputStream()
            var n = v
            while (true) {
                if ((n and 0x7FL.inv()) == 0L) {
                    out.write(n.toInt())
                    break
                }
                out.write(((n and 0x7FL) or 0x80L).toInt())
                n = n ushr 7
            }
            return out.toByteArray()
        }
        fun fieldBytes(fn: Int, payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(varint(((fn shl 3) or 2).toLong()))
            out.write(varint(payload.size.toLong()))
            out.write(payload)
            return out.toByteArray()
        }
        fun fieldVarint(fn: Int, v: Long): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(varint((fn shl 3).toLong()))
            out.write(varint(v))
            return out.toByteArray()
        }
        fun fieldFloat(fn: Int, f: Float): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(varint(((fn shl 3) or 5).toLong()))
            val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(f).array()
            out.write(bb)
            return out.toByteArray()
        }

        val header = fieldVarint(3, 1797898805L)
        val trip = fieldBytes(5, "O0371AAA0A".toByteArray()) + fieldVarint(6, 0L)
        val pos = fieldFloat(1, -22.881f) + fieldFloat(2, -43.272f) + fieldFloat(3, 92.5f) + fieldFloat(5, 11.1f)
        val vehDesc = fieldBytes(1, "B12345".toByteArray()) + fieldBytes(2, "371-01".toByteArray())
        val vp = fieldBytes(1, trip) + fieldBytes(2, pos) + fieldVarint(5, 1797898790L) + fieldBytes(8, vehDesc)
        val entity = fieldBytes(1, "e1".toByteArray()) + fieldBytes(4, vp)
        val msg = fieldBytes(1, header) + fieldBytes(2, entity)

        val decoded = GtfsRtDecoder.decode(msg)
        assertEquals(1797898805L, decoded.headerTimestamp)
        assertEquals(1, decoded.vehicles.size)
        val v = decoded.vehicles[0]
        assertEquals("O0371AAA0A", v.routeId)
        assertEquals(0, v.directionId)
        assertEquals("B12345", v.vehicleId)
        assertEquals("371-01", v.vehicleLabel)
        assertEquals(-22.881, v.latitude, 0.0005)
        assertEquals(-43.272, v.longitude, 0.0005)
        assertEquals(11.1, v.speedMs, 0.05)
    }

    @Test
    fun configDefaults_matchExpandedAirspaceSpec() {
        val cfg = com.magnostico.radarrio.data.RadarConfig()
        assertEquals(10000, cfg.alertaAviaoM)
        assertEquals(12000, cfg.altMaxAlertaM)
        assertEquals(com.magnostico.radarrio.data.OledMode.MISTO, cfg.modoOled)
        assertEquals(com.magnostico.radarrio.data.OledMode.SO_AVIOES, com.magnostico.radarrio.data.OledMode.fromCode("SO_AVIOES"))
        assertEquals(com.magnostico.radarrio.data.OledMode.SO_ONIBUS, com.magnostico.radarrio.data.OledMode.fromCode("SO_ONIBUS"))
    }
}
