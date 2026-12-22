package com.magnostico.radarrio

import com.magnostico.radarrio.data.RecommendedInstrument
import com.magnostico.radarrio.data.SkyInstrument
import com.magnostico.radarrio.data.SkyWeatherForecast
import com.magnostico.radarrio.data.SkyWeatherHour
import com.magnostico.radarrio.engine.sky.MeteorShowerCatalog
import com.magnostico.radarrio.engine.sky.NasaNeoClient
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class SkyStage3Test {

    @Test
    fun meteorShowers_detectsGeminidsAndEtaAquaridsAndScoresSouthernHemisphere() {
        // Eta Aquarids peak ~May 6: radiant Dec -1 deg -> rises high in Southern Hemisphere!
        val may5 = Instant.parse("2026-05-05T20:00:00Z").toEpochMilli()
        val clearHours = (-4..48).map { h ->
            SkyWeatherHour(
                epochSec = (may5 / 1000L) + h * 3600L,
                cloudCoverPct = 8,
                cloudLowPct = 4,
                cloudMidPct = 4,
                cloudHighPct = 0,
                humidityPct = 55,
                windKmh = 10.0,
                precipProbPct = 0,
            )
        }
        val fc = SkyWeatherForecast(fetchedAtMs = may5, lat = -22.9, lon = -43.2, hours = clearHours)
        val showers = MeteorShowerCatalog.evaluateActiveAndUpcoming(
            nowMs = may5,
            daysAhead = 7,
            latDeg = -22.9,
            lonDeg = -43.2,
            weather = fc,
            instrument = SkyInstrument.NAKED_EYE,
            zoneId = ZoneOffset.ofHours(-3),
        )
        val eta = showers.firstOrNull { it.code == "ETA" }
        assertNotNull("Eta Aquarids must be active around May 5-6", eta)
        assertEquals(50, eta!!.zhr)
        assertTrue("Eta Aquarids radiant should rise well above 30 deg in Southern Hemisphere, got ${eta.radiantAltDeg}",
            eta.radiantAltDeg >= 30.0)

        // December 13: Geminids peak!
        val dec13 = Instant.parse("2026-12-13T18:00:00Z").toEpochMilli()
        val decShowers = MeteorShowerCatalog.evaluateActiveAndUpcoming(
            nowMs = dec13,
            daysAhead = 7,
            latDeg = -22.9,
            lonDeg = -43.2,
            weather = SkyWeatherForecast(),
            instrument = SkyInstrument.NAKED_EYE,
            zoneId = ZoneOffset.ofHours(-3),
        )
        assertTrue("Geminids must appear around Dec 13-14", decShowers.any { it.code == "GEM" })
    }

    @Test
    fun nasaNeoParser_parsesFieldsAndHonestlyLabelsFaintVsBrightAsteroids() {
        val sampleJson = """
            {
              "near_earth_objects": {
                "2026-12-22": [
                  {
                    "id": "3036140",
                    "name": "(2000 FX13)",
                    "absolute_magnitude_h": 20.08,
                    "is_potentially_hazardous_asteroid": false,
                    "estimated_diameter": {
                      "meters": {
                        "estimated_diameter_min": 256.2,
                        "estimated_diameter_max": 572.8
                      }
                    },
                    "close_approach_data": [
                      {
                        "epoch_date_close_approach": 1797980940000,
                        "relative_velocity": {
                          "kilometers_per_second": "4.703"
                        },
                        "miss_distance": {
                          "astronomical": "0.4389",
                          "lunar": "170.76",
                          "kilometers": "65671710.19"
                        }
                      }
                    ]
                  },
                  {
                    "id": "9999999",
                    "name": "(2026 CLOSE)",
                    "absolute_magnitude_h": 18.0,
                    "is_potentially_hazardous_asteroid": true,
                    "estimated_diameter": {
                      "meters": {
                        "estimated_diameter_min": 500.0,
                        "estimated_diameter_max": 1100.0
                      }
                    },
                    "close_approach_data": [
                      {
                        "epoch_date_close_approach": 1797990940000,
                        "relative_velocity": {
                          "kilometers_per_second": "18.5"
                        },
                        "miss_distance": {
                          "astronomical": "0.01",
                          "lunar": "3.89",
                          "kilometers": "1495978.0"
                        }
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val list = NasaNeoClient.parseNeoWsJson(sampleJson)
        assertEquals(2, list.size)
        // Sorted by closest lunar distance first
        assertEquals("(2026 CLOSE)", list[0].name)
        assertEquals(3.89, list[0].missDistanceLunar, 0.01)
        assertEquals(RecommendedInstrument.TELESCOPE, list[0].recommendedInstrument)
        assertTrue(list[0].honestyNotePt.contains("telescópio", ignoreCase = true))

        assertEquals("(2000 FX13)", list[1].name)
        assertEquals(170.76, list[1].missDistanceLunar, 0.01)
        assertEquals(RecommendedInstrument.INFO_ONLY, list[1].recommendedInstrument)
        assertTrue(list[1].honestyNotePt.contains("informativo", ignoreCase = true))
    }
}
