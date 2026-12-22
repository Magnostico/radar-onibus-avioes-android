package com.magnostico.radarrio

import com.magnostico.radarrio.data.SkyInstrument
import com.magnostico.radarrio.data.SkyWeatherForecast
import com.magnostico.radarrio.data.SkyWeatherHour
import com.magnostico.radarrio.data.VisibilityTier
import com.magnostico.radarrio.engine.sky.OpenMeteoClient
import com.magnostico.radarrio.engine.sky.SkyEphemeris
import com.magnostico.radarrio.engine.sky.VisibilityScorer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class SkyStage1Test {

    @Test
    fun visibilityScorer_overcastAlwaysZerosScoreAndBlocksAlert() {
        val t = Instant.parse("2026-12-22T23:35:00Z").toEpochMilli()
        val sc = VisibilityScorer.score(
            objectName = "ISS",
            eventMs = t,
            zoneId = ZoneOffset.ofHours(-3),
            sunAltDeg = -20.0,
            objectAltDeg = 68.0,
            objectAzDeg = 225.0,
            magnitude = -3.2,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 10,
            moonAltDeg = -15.0,
            moonAngularSepDeg = 120.0,
            cloudCoverPct = 92,
            precipProbPct = 10,
        )
        assertEquals(0.0, sc.score, 0.001)
        assertEquals(0, sc.scoreInt)
        assertEquals(VisibilityTier.POOR, sc.tier)
        assertTrue("Overcast must set blockedByClouds=true", sc.blockedByClouds)
        assertTrue(sc.summaryPt.contains("encoberto", ignoreCase = true))
    }

    @Test
    fun visibilityScorer_clearDarkHighPassScoresHighWithReadablePhrase() {
        val t = Instant.parse("2026-12-22T23:35:00Z").toEpochMilli() // 20h35 BRT (-03:00)
        val sc = VisibilityScorer.score(
            objectName = "ISS",
            eventMs = t,
            zoneId = ZoneOffset.ofHours(-3),
            sunAltDeg = -14.0,
            objectAltDeg = 64.0,
            objectAzDeg = 225.0, // Sudoeste
            magnitude = -2.8,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 5,
            moonAltDeg = -20.0,
            moonAngularSepDeg = 90.0,
            cloudCoverPct = 10,
            precipProbPct = 0,
        )
        assertTrue("Expected high score >= 8.0, got ${sc.score}", sc.score >= 8.0)
        assertEquals(VisibilityTier.GOOD, sc.tier)
        assertFalse(sc.blockedByClouds)
        assertTrue("Summary should mention 20h35: ${sc.summaryPt}", sc.summaryPt.contains("20h35"))
        assertTrue("Summary should mention sudoeste: ${sc.summaryPt}", sc.summaryPt.contains("sudoeste", ignoreCase = true))
        assertTrue("Summary should mention clouds: ${sc.summaryPt}", sc.summaryPt.contains("10%"))
    }

    @Test
    fun visibilityScorer_lowElevationAndInstrumentLimitsWorkProperly() {
        val t = Instant.parse("2026-12-23T01:00:00Z").toEpochMilli()
        val lowElev = VisibilityScorer.score(
            objectName = "Saturno",
            eventMs = t,
            zoneId = ZoneOffset.UTC,
            sunAltDeg = -25.0,
            objectAltDeg = 7.0,
            objectAzDeg = 270.0,
            magnitude = 0.6,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 0,
            moonAltDeg = -30.0,
            moonAngularSepDeg = 100.0,
            cloudCoverPct = 5,
        )
        assertTrue("Below 10 deg should score low (<=4.5), got ${lowElev.score}", lowElev.score <= 4.5)

        // Neptune (mag ~7.8) should be near-invisible naked eye, but great with telescope
        val neptuneNaked = VisibilityScorer.score(
            objectName = "Netuno",
            eventMs = t,
            zoneId = ZoneOffset.UTC,
            sunAltDeg = -25.0,
            objectAltDeg = 48.0,
            objectAzDeg = 180.0,
            magnitude = 7.8,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 5,
            moonAltDeg = -20.0,
            moonAngularSepDeg = 100.0,
            cloudCoverPct = 5,
        )
        val neptuneScope = VisibilityScorer.score(
            objectName = "Netuno",
            eventMs = t,
            zoneId = ZoneOffset.UTC,
            sunAltDeg = -25.0,
            objectAltDeg = 48.0,
            objectAzDeg = 180.0,
            magnitude = 7.8,
            instrument = SkyInstrument.TELESCOPE,
            moonIllumPct = 5,
            moonAltDeg = -20.0,
            moonAngularSepDeg = 100.0,
            cloudCoverPct = 5,
        )
        assertTrue("Neptune naked eye must score <= 2.0, got ${neptuneNaked.score}", neptuneNaked.score <= 2.0)
        assertTrue("Neptune telescope must score >= 8.0, got ${neptuneScope.score}", neptuneScope.score >= 8.0)
    }

    @Test
    fun visibilityScorer_brightNearbyMoonReducesMeteorShowerScore() {
        val t = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val darkMoon = VisibilityScorer.score(
            objectName = "Gemínidas",
            eventMs = t,
            zoneId = ZoneOffset.UTC,
            sunAltDeg = -30.0,
            objectAltDeg = 55.0,
            objectAzDeg = 350.0,
            magnitude = 2.0,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 5,
            moonAltDeg = -20.0,
            moonAngularSepDeg = 100.0,
            cloudCoverPct = 5,
            isMeteorShower = true,
        )
        val fullMoon = VisibilityScorer.score(
            objectName = "Gemínidas",
            eventMs = t,
            zoneId = ZoneOffset.UTC,
            sunAltDeg = -30.0,
            objectAltDeg = 55.0,
            objectAzDeg = 350.0,
            magnitude = 2.0,
            instrument = SkyInstrument.NAKED_EYE,
            moonIllumPct = 98,
            moonAltDeg = 50.0,
            moonAngularSepDeg = 18.0,
            cloudCoverPct = 5,
            isMeteorShower = true,
        )
        assertTrue("Full moon must cut meteor shower score significantly (${darkMoon.score} vs ${fullMoon.score})",
            darkMoon.score - fullMoon.score >= 2.5)
    }

    @Test
    fun moonPhase_matchesKnownAstronomicalDates() {
        // 2024-04-08 18:20 UTC = Total Solar Eclipse (exact New Moon, 0% illumination)
        val newMoonJd = SkyEphemeris.epochMsToJd(Instant.parse("2024-04-08T18:20:00Z").toEpochMilli())
        val newMoon = SkyEphemeris.moonEphemeris(newMoonJd)
        assertTrue("Expected New Moon <= 2%, got ${newMoon.illuminationPct}%", newMoon.illuminationPct <= 2)
        assertEquals("Lua Nova", newMoon.phaseNamePt)

        // 2024-03-25 07:00 UTC = Full Moon (~100% illumination)
        val fullMoonJd = SkyEphemeris.epochMsToJd(Instant.parse("2024-03-25T07:00:00Z").toEpochMilli())
        val fullMoon = SkyEphemeris.moonEphemeris(fullMoonJd)
        assertTrue("Expected Full Moon >= 98%, got ${fullMoon.illuminationPct}%", fullMoon.illuminationPct >= 98)
        assertEquals("Lua Cheia", fullMoon.phaseNamePt)

        // 2024-03-17 04:11 UTC = First Quarter (~50% illumination)
        val q1Jd = SkyEphemeris.epochMsToJd(Instant.parse("2024-03-17T04:11:00Z").toEpochMilli())
        val q1 = SkyEphemeris.moonEphemeris(q1Jd)
        assertTrue("Expected First Quarter 45..55%, got ${q1.illuminationPct}%", q1.illuminationPct in 45..55)
        assertEquals("Quarto Crescente", q1.phaseNamePt)

        // Distance sanity check (always between 356,000 and 407,000 km)
        assertTrue(newMoon.distanceKm in 354_000.0..407_500.0)
    }

    @Test
    fun sunAndPlanets_workGenericallyAtDistinctGlobalLocations() {
        // Test on December solstice (2026-12-21): Southern summer (long days in Rio/Cabo Frio), Northern winter (short days in Lisbon)
        val nowRio = Instant.parse("2026-12-21T20:00:00Z").toEpochMilli()
        val sunRio = SkyEphemeris.computeSunTwilightForNight(nowRio, -22.88, -42.02, ZoneOffset.ofHours(-3)) // Cabo Frio
        val sunLisbon = SkyEphemeris.computeSunTwilightForNight(nowRio, 38.72, -9.14, ZoneOffset.UTC) // Lisboa

        assertNotNull("Sunset should exist in Cabo Frio", sunRio.sunsetMs)
        assertNotNull("Astro dusk should exist in Cabo Frio", sunRio.astroDuskMs)
        assertNotNull("Sunset should exist in Lisbon", sunLisbon.sunsetMs)
        assertNotNull("Astro dusk should exist in Lisbon", sunLisbon.astroDuskMs)
        assertTrue("Golden hour must start before sunset", (sunRio.goldenHourStartMs ?: 0L) < (sunRio.sunsetMs ?: 0L))
        assertTrue("Sunset must be before civil dusk", (sunRio.sunsetMs ?: 0L) < (sunRio.civilDuskMs ?: 0L))
        assertTrue("Civil dusk must be before astronomical dusk", (sunRio.civilDuskMs ?: 0L) < (sunRio.astroDuskMs ?: 0L))

        // Clear sky synthetic forecast for planet windows
        val clearHours = (-2..24).map { h ->
            SkyWeatherHour(
                epochSec = (nowRio / 1000L) + h * 3600L,
                cloudCoverPct = 8,
                cloudLowPct = 4,
                cloudMidPct = 4,
                cloudHighPct = 0,
                humidityPct = 60,
                windKmh = 10.0,
                precipProbPct = 0,
            )
        }
        val clearForecast = SkyWeatherForecast(fetchedAtMs = nowRio, lat = -22.88, lon = -42.02, hours = clearHours)
        val planets = SkyEphemeris.computePlanetsForNight(
            nowMs = nowRio,
            latDeg = -22.88,
            lonDeg = -42.02,
            sun = sunRio,
            weather = clearForecast,
            instrument = SkyInstrument.NAKED_EYE,
            zoneId = ZoneOffset.ofHours(-3),
        )
        assertEquals(7, planets.size)
        val jupiter = planets.first { it.id == "jupiter" }
        assertTrue("Jupiter magnitude should be bright (< -1.5), got ${jupiter.magnitude}", jupiter.magnitude < -1.5)
        assertTrue("Jupiter trajectory must have samples", jupiter.trajectory.size >= 15)
        // Planets must be sorted by descending visibility score
        for (i in 0 until planets.lastIndex) {
            assertTrue(planets[i].visibility.score >= planets[i + 1].visibility.score)
        }
    }

    @Test
    fun openMeteoParser_extractsHourlyCloudsAndLayers() {
        val sample = """
            {
              "timezone": "America/Sao_Paulo",
              "hourly": {
                "time": [1797897600, 1797901200],
                "cloud_cover": [12, 88],
                "cloud_cover_low": [5, 70],
                "cloud_cover_mid": [7, 45],
                "cloud_cover_high": [0, 30],
                "relative_humidity_2m": [62, 85],
                "wind_speed_10m": [11.4, 18.2],
                "precipitation_probability": [0, 65]
              }
            }
        """.trimIndent()
        val fc = OpenMeteoClient.parseOpenMeteoJson(sample, -22.90, -43.20, 1797897600_000L, fromCache = false)
        assertEquals(2, fc.hours.size)
        assertEquals(12, fc.atEpochMs(1797897600_000L)?.cloudCoverPct)
        assertEquals(88, fc.atEpochMs(1797901200_000L)?.cloudCoverPct)
        assertEquals(65, fc.atEpochMs(1797901200_000L)?.precipProbPct)
    }
}
