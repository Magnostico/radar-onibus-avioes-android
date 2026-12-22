package com.magnostico.radarrio

import com.magnostico.radarrio.alerts.SkyAlertScheduler
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.sky.CelesTrakClient
import com.magnostico.radarrio.engine.sky.Sgp4Propagator
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class SkyStage2Test {

    // Real ISS (ZARYA) TLE epoch 2026-12-22 from CelesTrak
    private val sampleIssTle = """
        ISS (ZARYA)
        1 25544U 98067A   26356.54333064  .00006623  00000+0  12407-3 0  9993
        2 25544  51.6323  87.8343 0006760 155.6488 204.4821 15.49957443600953
    """.trimIndent()

    private val sampleTiangongTle = """
        CSS (TIANHE)
        1 48274U 21035A   26356.20789211  .00007771  00000+0  99664-4 0  9997
        2 48274  41.4697 259.3456 0005314 101.8702 258.2732 15.59379828322535
    """.trimIndent()

    private val sampleHubbleTle = """
        HST
        1 20580U 90037B   26356.37521585  .00002491  00000+0  69517-4 0  9999
        2 20580  28.4718 232.5010 0002356  76.5778 283.5081 15.32672203817459
    """.trimIndent()

    @Test
    fun sgp4_parsesIssTleAndPropagatesRealisticLeoOrbit() {
        val list = Sgp4Propagator.parseTles(sampleIssTle, "BRIGHT")
        assertEquals(1, list.size)
        val iss = list[0]
        assertEquals(25544, iss.noradId)
        assertEquals("ISS", iss.category)
        assertEquals(15.49957443, iss.meanMotionRevPerDay, 1e-5)

        // Propagate at epoch and +45 min (half orbit): ISS altitude must stay ~380..450 km
        val obs0 = Sgp4Propagator.observeAt(iss, iss.epochMs, -22.90, -43.20)
        val obs45 = Sgp4Propagator.observeAt(iss, iss.epochMs + 45L * 60_000L, -22.90, -43.20)
        assertNotNull(obs0)
        assertNotNull(obs45)
        assertTrue("ISS altitude should be LEO ~380..450 km, got ${obs0!!.altitudeKm}", obs0.altitudeKm in 380.0..455.0)
        assertTrue("ISS altitude +45m should be LEO ~380..450 km, got ${obs45!!.altitudeKm}", obs45.altitudeKm in 380.0..455.0)
        assertTrue(obs0.azimuthDeg in 0.0..360.0)
        assertTrue(obs0.elevationDeg in -90.0..90.0)
    }

    @Test
    fun sgp4_predictsVisibleIssPassesOver7DaysWithRealisticGeometry() {
        val sats = Sgp4Propagator.parseTles("$sampleIssTle\n$sampleTiangongTle\n$sampleHubbleTle", "BRIGHT")
        val startMs = Instant.parse("2026-12-22T15:00:00Z").toEpochMilli()

        // Synthetic clear forecast across 7 days
        val hours = (0 until 7 * 24).map { h ->
            SkyWeatherHour(
                epochSec = (startMs / 1000L) + h * 3600L,
                cloudCoverPct = 10,
                cloudLowPct = 5,
                cloudMidPct = 5,
                cloudHighPct = 0,
                humidityPct = 55,
                windKmh = 8.0,
                precipProbPct = 0,
            )
        }
        val clearWeather = SkyWeatherForecast(fetchedAtMs = startMs, lat = -22.90, lon = -43.20, hours = hours)

        val passes = Sgp4Propagator.predictVisiblePasses(
            satellites = sats,
            startMs = startMs,
            daysAhead = 7,
            latDeg = -22.90,
            lonDeg = -43.20,
            weather = clearWeather,
            instrument = SkyInstrument.NAKED_EYE,
            zoneId = ZoneOffset.ofHours(-3),
        )
        assertTrue("Expected at least 1 visible ISS/Tiangong/Hubble pass over 7 days, got ${passes.size}", passes.isNotEmpty())
        for (p in passes) {
            assertTrue("AOS <= TCA <= LOS", p.aosMs <= p.tcaMs && p.tcaMs <= p.losMs)
            assertTrue("Max elevation >= 12 deg, got ${p.maxElevDeg}", p.maxElevDeg >= 12.0)
            assertTrue("Duration >= 35s, got ${p.durationSec}", p.durationSec >= 35)
            assertTrue("Trajectory should have multiple points", p.trajectory.size >= 3)
            assertTrue("Visible pass should have positive visibility score under clear sky", p.visibility.score > 0.0)
        }
    }

    @Test
    fun celestrakCuration_identifiesStationsHubbleAndStarlinkTrain() {
        // Synthesize 10 satellites from a recent Starlink launch batch "26299"
        val starlinkBatch = (1..10).joinToString("\n") { idx ->
            val norad = 62000 + idx
            val ma = String.format(java.util.Locale.US, "%8.4f", 100.0 + idx * 0.8)
            """
            STARLINK-990$idx
            1 ${norad}U 26299A   26356.50000000  .00010000  00000+0  10000-3 0  9990
            2 $norad  53.1600 120.0000 0002000  90.0000 $ma 15.55000000000100
            """.trimIndent()
        }
        val curated = CelesTrakClient.curateSatellites(
            stationsTle = "$sampleIssTle\n$sampleTiangongTle",
            visualTle = sampleHubbleTle,
            starlinkTle = starlinkBatch,
        )
        assertTrue(curated.any { it.noradId == 25544 })
        assertTrue(curated.any { it.noradId == 48274 })
        assertTrue(curated.any { it.noradId == 20580 })
        val train = curated.firstOrNull { it.category == "STARLINK" }
        assertNotNull("Expected curated Starlink train leader", train)
        assertTrue(train!!.displayName.contains("Trem Starlink"))
    }

    @Test
    fun alertScheduler_filtersOvercastLowScoreAndCapsSpam() {
        val now = 1_800_000_000_000L
        fun mkEvent(id: String, score: Double, overcast: Boolean, watched: Boolean, offsetMin: Long) = SkyEventItem(
            id = id,
            kind = SkyEventKind.SATELLITE,
            title = id,
            subtitle = "",
            startMs = now + offsetMin * 60_000L,
            peakMs = now + (offsetMin + 3) * 60_000L,
            endMs = now + (offsetMin + 6) * 60_000L,
            visibility = VisibilityScore(
                score = if (overcast) 0.0 else score,
                scoreInt = if (overcast) 0 else score.toInt(),
                tier = if (score >= 7 && !overcast) VisibilityTier.GOOD else VisibilityTier.POOR,
                summaryPt = "",
                cloudCoverPct = if (overcast) 95 else 10,
                sunAltDeg = -18.0,
                objectAltDeg = 50.0,
                moonPenalty = 0.0,
                blockedByClouds = overcast,
                breakdownPt = "",
            ),
            canRemind = true,
            isWatched = watched,
        )

        val candidates = listOf(
            mkEvent("overcast_iss", 9.5, overcast = true, watched = false, offsetMin = 60),
            mkEvent("low_score", 5.0, overcast = false, watched = false, offsetMin = 80),
            mkEvent("good_1", 9.2, overcast = false, watched = false, offsetMin = 90),
            mkEvent("good_2", 8.5, overcast = false, watched = false, offsetMin = 120),
            mkEvent("good_3", 7.8, overcast = false, watched = false, offsetMin = 150),
            mkEvent("good_4", 7.2, overcast = false, watched = false, offsetMin = 180),
            mkEvent("watched_low", 6.0, overcast = false, watched = true, offsetMin = 200),
        )
        val cfg = SkyConfig(alertsEnabled = true, alertMinScore = 7, maxAlertsPerNight = 3)
        val selected = SkyAlertScheduler.selectAlertsToSchedule(candidates, cfg, now)

        assertEquals(3, selected.size) // anti-spam cap respected!
        assertFalse(selected.any { it.id == "overcast_iss" })
        assertFalse(selected.any { it.id == "low_score" })
        assertEquals("watched_low", selected[0].id) // manually watched prioritized
        assertEquals("good_1", selected[1].id) // then highest visibility score
        assertEquals("good_2", selected[2].id)
    }
}
