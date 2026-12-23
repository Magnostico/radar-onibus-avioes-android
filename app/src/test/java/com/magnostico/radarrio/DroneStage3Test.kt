package com.magnostico.radarrio

import com.magnostico.radarrio.data.DroneDetection
import com.magnostico.radarrio.data.DroneTransport
import com.magnostico.radarrio.data.FlightItem
import com.magnostico.radarrio.engine.sky.StarCatalog
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DroneStage3Test {

    @Test
    fun unifiedSkyDome_containsMoonPlanetsAirplanesAndDronesWithDistinctKindsAndColors() {
        val userLat = -23.5505
        val userLon = -46.6333
        val nowMs = Instant.parse("2026-12-23T01:00:00Z").toEpochMilli()

        val sampleFlight = FlightItem(
            icao24 = "e48c12",
            callsign = "AZU2963",
            airline = "Azul",
            icaoType = "E195",
            modelo = "Embraer E195-E2",
            reg = "PR-PJN",
            rotaCurta = "SDU-CGH",
            rotaLonga = "Rio -> Sao Paulo",
            lat = userLat + 0.03,
            lon = userLon + 0.02,
            altM = 2100,
            altFt = 6890,
            velKmh = 480,
            track = 220.0,
            vrMs = -5.0,
            vTrend = "DESCENDO",
            distM = 3900.0,
            dist3dM = 4429.0,
            dirSigla = "NE",
            dirNome = "Nordeste",
            elevDeg = 28,
            idadeS = 2,
            fonte = "adsb.lol",
            emAlerta = false,
            trail = emptyList(),
        )

        val sampleDrone = DroneDetection(
            id = "odid_deadbeef",
            maskedSerial = "••••3F9A",
            displayLabel = "Multirrotor ••••3F9A",
            transport = DroneTransport.BT5_LR,
            rssiDbm = -64,
            lat = userLat - 0.002,
            lon = userLon - 0.002,
            displayAltitudeM = 85,
            speedMs = 12.0,
            trackDeg = 135.0,
            distM = 305.0,
            bearingDeg = 223.0,
            dirSigla = "SO",
            dirNome = "Sudoeste",
            elevDeg = 16,
            signalLost = false,
            inAlertRadius = true,
        )

        val dome = StarCatalog.computeSkyDome(
            epochMs = nowMs,
            latDeg = userLat,
            lonDeg = userLon,
            satellites = emptyList(),
            flights = listOf(sampleFlight),
            drones = listOf(sampleDrone),
        )

        val moon = dome.targets.firstOrNull { it.kind == StarCatalog.SkyPointKind.MOON }
        val planet = dome.targets.firstOrNull { it.kind == StarCatalog.SkyPointKind.PLANET }
        val aircraft = dome.targets.firstOrNull { it.kind == StarCatalog.SkyPointKind.AIRCRAFT }
        val drone = dome.targets.firstOrNull { it.kind == StarCatalog.SkyPointKind.DRONE }

        assertNotNull(moon)
        assertNotNull(planet)
        assertNotNull(aircraft)
        assertNotNull(drone)

        // Distinct colors so Drone, Aircraft, and Moon are never confused
        assertNotEquals(aircraft!!.colorHex, drone!!.colorHex)
        assertNotEquals(moon!!.colorHex, drone.colorHex)
        assertEquals("drone_odid_deadbeef", drone.id)
        assertEquals(223.0, drone.azimuthDeg, 0.1)
        assertEquals(16.0, drone.altitudeDeg, 0.1)
        assertTrue(drone.compactTag.contains("305 m"))
        assertTrue(drone.compactTag.contains("alt 85 m"))

        // Out-of-FOV guidance: looking North (0 deg), drone is SW (223 deg) -> turn left 137 deg!
        val g = StarCatalog.computeGuidance(lookAzDeg = 0.0, lookAltDeg = 15.0, targetAzDeg = drone.azimuthDeg, targetAltDeg = drone.altitudeDeg)
        assertFalse(g.onTarget)
        assertTrue("Expected left turn toward 223 deg from 0 deg, got ${g.deltaAzDeg}", g.deltaAzDeg < -100.0)
        assertTrue(g.instructionPt.contains("esquerda", ignoreCase = true))
    }
}
