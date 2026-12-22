package com.magnostico.radarrio

import com.magnostico.radarrio.engine.sky.StarCatalog
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class SkyStage4Test {

    @Test
    fun starCatalog_constellationsReferenceValidStarsAndWorkInBothHemispheres() {
        val starIds = StarCatalog.STARS.map { it.id }.toSet()
        assertTrue("Expected >= 45 bright stars", starIds.size >= 45)
        for (c in StarCatalog.CONSTELLATIONS) {
            assertTrue("Constellation ${c.namePt} must have edges", c.edges.isNotEmpty())
            for ((a, b) in c.edges) {
                assertTrue("Unknown star $a in ${c.namePt}", a in starIds)
                assertTrue("Unknown star $b in ${c.namePt}", b in starIds)
            }
        }

        val now = Instant.parse("2026-12-22T23:00:00Z").toEpochMilli()

        // Southern Hemisphere (-35 deg lat): Acrux (Dec -63 deg) is circumpolar (always above horizon), Polaris is always below!
        val southDome = StarCatalog.computeSkyDome(now, -35.0, -58.0)
        val acruxSouth = southDome.targets.first { it.id == "star_acrux" }
        val polarisSouth = southDome.targets.first { it.id == "star_polaris" }
        assertTrue("Acrux must be above horizon at -35S, got ${acruxSouth.altitudeDeg}", acruxSouth.altitudeDeg > 5.0)
        assertTrue("Polaris must be below horizon at -35S, got ${polarisSouth.altitudeDeg}", polarisSouth.altitudeDeg < -25.0)

        // Northern Hemisphere (+45 deg lat): Polaris stays ~45 deg altitude, Acrux stays well below horizon!
        val northDome = StarCatalog.computeSkyDome(now, 45.0, 2.0)
        val acruxNorth = northDome.targets.first { it.id == "star_acrux" }
        val polarisNorth = northDome.targets.first { it.id == "star_polaris" }
        assertTrue("Polaris must be near +45 deg at +45N, got ${polarisNorth.altitudeDeg}", polarisNorth.altitudeDeg in 42.0..48.0)
        assertTrue("Acrux must be below horizon at +45N, got ${acruxNorth.altitudeDeg}", acruxNorth.altitudeDeg < -10.0)
    }

    @Test
    fun guidanceMath_wrapsAroundNorthAndLocksOnTarget() {
        // Looking at 355° (NNW), target at 10° (NNE) -> shortest turn is +15° right!
        val wrap = StarCatalog.computeGuidance(lookAzDeg = 355.0, lookAltDeg = 20.0, targetAzDeg = 10.0, targetAltDeg = 35.0)
        assertEquals(15.0, wrap.deltaAzDeg, 0.01)
        assertEquals(15.0, wrap.deltaAltDeg, 0.01)
        assertFalse(wrap.onTarget)
        assertTrue(wrap.instructionPt.contains("direita", ignoreCase = true))
        assertTrue(wrap.instructionPt.contains("Suba", ignoreCase = true))

        // On target lock within 6.5 deg
        val locked = StarCatalog.computeGuidance(lookAzDeg = 120.0, lookAltDeg = 42.0, targetAzDeg = 122.0, targetAltDeg = 43.0)
        assertTrue(locked.onTarget)
        assertTrue(locked.instructionPt.contains("mira", ignoreCase = true))

        // Target below horizon must warn honestly
        val below = StarCatalog.computeGuidance(lookAzDeg = 120.0, lookAltDeg = 30.0, targetAzDeg = 120.0, targetAltDeg = -15.0)
        assertFalse(below.onTarget)
        assertTrue(below.instructionPt.contains("abaixo do horizonte", ignoreCase = true))
    }
}
