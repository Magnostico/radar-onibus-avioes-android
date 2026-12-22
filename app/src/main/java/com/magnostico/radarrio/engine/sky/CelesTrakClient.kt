package com.magnostico.radarrio.engine.sky

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fetches public, keyless TLE catalogs from CelesTrak:
 * - stations (ISS, Tiangong / CSS Tianhe)
 * - visual (Hubble + top bright satellites)
 * - starlink (recent launch groups representing visible Starlink trains)
 */
class CelesTrakClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    data class RawTleBundle(
        val fetchedAtMs: Long,
        val stationsTle: String,
        val visualTle: String,
        val starlinkTle: String,
    )

    fun fetchAll(): RawTleBundle {
        val stations = fetchGroup("stations")
        val visual = runCatching { fetchGroup("visual") }.getOrDefault("")
        val starlink = runCatching { fetchGroup("starlink") }.getOrDefault("")
        return RawTleBundle(
            fetchedAtMs = System.currentTimeMillis(),
            stationsTle = stations,
            visualTle = visual,
            starlinkTle = starlink,
        )
    }

    private fun fetchGroup(group: String): String {
        val url = "https://celestrak.org/NORAD/elements/gp.php?GROUP=$group&FORMAT=tle"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "RadarRioAndroid/2.0")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("CelesTrak $group HTTP ${resp.code}")
            return resp.body?.string() ?: ""
        }
    }

    companion object {
        private val PRIORITY_NORAD_IDS = setOf(
            25544, // ISS (ZARYA)
            48274, // CSS (TIANHE) / Tiangong
            20580, // Hubble Space Telescope
        )

        /**
         * Curates a lean, fast, high-value satellite list (~22 objects max) from the raw TLE feeds:
         * ISS, Tiangong, Hubble, up to 2 recent Starlink train leaders, and top bright visual satellites.
         */
        fun curateSatellites(
            stationsTle: String,
            visualTle: String,
            starlinkTle: String,
        ): List<Sgp4Propagator.TleRecord> {
            val byNorad = LinkedHashMap<Int, Sgp4Propagator.TleRecord>()

            // 1) Stations: keep ISS (25544) & Tiangong (48274) — skip docked module duplicates
            Sgp4Propagator.parseTles(stationsTle, "BRIGHT").forEach { sat ->
                if (sat.noradId == 25544 || sat.noradId == 48274) {
                    byNorad[sat.noradId] = sat
                }
            }

            // 2) Visual: always keep Hubble (20580), ISS/Tiangong fallback, plus top 14 brightest visual sats
            val visualParsed = Sgp4Propagator.parseTles(visualTle, "BRIGHT")
            visualParsed.filter { it.noradId in PRIORITY_NORAD_IDS }.forEach { sat ->
                byNorad.putIfAbsent(sat.noradId, sat)
            }
            var extraVisual = 0
            for (sat in visualParsed) {
                if (extraVisual >= 12) break
                if (sat.noradId in byNorad) continue
                // Prefer LEO bright bodies (mean motion 12..16 rev/day)
                if (sat.meanMotionRevPerDay in 12.0..16.2) {
                    byNorad[sat.noradId] = sat
                    extraVisual++
                }
            }

            // 3) Starlink trains: detect up to 2 newest launch batches still in low deployment orbit
            if (starlinkTle.isNotBlank()) {
                val starlinks = Sgp4Propagator.parseTles(starlinkTle, "STARLINK")
                // Group by launch ID (first 5 chars of international designator, e.g. "26215")
                val recentBatches = starlinks
                    .filter { it.intlDesignator.length >= 5 && it.meanMotionRevPerDay >= 15.15 }
                    .groupBy { it.intlDesignator.substring(0, 5) }
                    .filter { (_, group) -> group.size >= 8 }
                    .entries
                    .sortedByDescending { it.key }
                    .take(2)

                for ((launchCode, group) in recentBatches) {
                    val leader = group.first()
                    val trainSat = leader.copy(
                        displayName = "Trem Starlink (lanç. $launchCode • ${group.size} sats)",
                        category = "STARLINK",
                        stdMag = 2.0,
                    )
                    byNorad[trainSat.noradId] = trainSat
                }
            }

            return byNorad.values.toList()
        }
    }
}
