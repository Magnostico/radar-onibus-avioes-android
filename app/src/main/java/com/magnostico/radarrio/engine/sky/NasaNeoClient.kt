package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.NearEarthAsteroid
import com.magnostico.radarrio.data.RecommendedInstrument
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.math.log10
import kotlin.math.max

/**
 * NASA NeoWs public Near-Earth Object close-approach client using documented public DEMO_KEY
 * (zero private credentials in repo). Honestly classifies visual observability from H & distance.
 */
class NasaNeoClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
) {
    fun fetchRawFeed(startDate: LocalDate, days: Int = 7): String {
        val endDate = startDate.plusDays((days - 1).coerceIn(0, 6).toLong())
        val url = "https://api.nasa.gov/neo/rest/v1/feed?start_date=$startDate&end_date=$endDate&api_key=DEMO_KEY"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "RadarRioAndroid/2.0")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("NASA NeoWs HTTP ${resp.code}")
            return resp.body?.string() ?: throw IllegalStateException("Resposta vazia NeoWs")
        }
    }

    companion object {
        /**
         * Parses NeoWs feed JSON and estimates realistic apparent magnitude V from absolute mag H
         * and geocentric distance delta (AU) assuming r ~ 1.0 AU and typical 60-deg phase (+1.8 mag).
         * Honestly labels nearly all NEOs as INFO_ONLY unless genuinely bright enough for optics.
         */
        fun parseNeoWsJson(rawJson: String): List<NearEarthAsteroid> {
            val root = JSONObject(rawJson)
            val byDate = root.optJSONObject("near_earth_objects") ?: return emptyList()
            val out = mutableListOf<NearEarthAsteroid>()

            val keys = byDate.keys()
            while (keys.hasNext()) {
                val dateKey = keys.next()
                val arr = byDate.optJSONArray(dateKey) ?: continue
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "${dateKey}_$i")
                    val name = obj.optString("name", "Asteroide").trim()
                    val absH = obj.optDouble("absolute_magnitude_h", 25.0)
                    val pha = obj.optBoolean("is_potentially_hazardous_asteroid", false)

                    val diamMeters = obj.optJSONObject("estimated_diameter")?.optJSONObject("meters")
                    val dMin = diamMeters?.optDouble("estimated_diameter_min", 0.0) ?: 0.0
                    val dMax = diamMeters?.optDouble("estimated_diameter_max", 0.0) ?: 0.0

                    val cadArr = obj.optJSONArray("close_approach_data")
                    val cad = cadArr?.optJSONObject(0) ?: continue
                    val epochMs = cad.optLong("epoch_date_close_approach", 0L)
                    if (epochMs <= 0L) continue

                    val miss = cad.optJSONObject("miss_distance") ?: continue
                    val distKm = miss.optString("kilometers", "0").toDoubleOrNull() ?: 0.0
                    val distLd = miss.optString("lunar", "0").toDoubleOrNull() ?: 0.0
                    val distAu = miss.optString("astronomical", "0.1").toDoubleOrNull() ?: 0.1
                    val vel = cad.optJSONObject("relative_velocity")
                        ?.optString("kilometers_per_second", "0")?.toDoubleOrNull() ?: 0.0

                    // Honest apparent magnitude estimate: V ≈ H + 5*log10(r * delta) + phase (~1.8 mag)
                    val estMag = absH + 5.0 * log10(max(1e-5, 1.0 * distAu)) + 1.8
                    val (recInst, honestyNote) = classifyAsteroidHonesty(estMag)

                    out.add(
                        NearEarthAsteroid(
                            id = "neo_$id",
                            name = name,
                            closeApproachMs = epochMs,
                            diameterMinM = dMin,
                            diameterMaxM = dMax,
                            missDistanceKm = distKm,
                            missDistanceLunar = distLd,
                            missDistanceAu = distAu,
                            velocityKms = vel,
                            absoluteMagH = absH,
                            estimatedVisualMag = estMag,
                            potentiallyHazardous = pha,
                            recommendedInstrument = recInst,
                            honestyNotePt = honestyNote,
                        )
                    )
                }
            }

            return out.sortedBy { it.missDistanceLunar }
        }

        fun classifyAsteroidHonesty(estimatedVisualMag: Double): Pair<RecommendedInstrument, String> {
            val magStr = "%.1f".format(estimatedVisualMag)
            return when {
                estimatedVisualMag <= 5.8 ->
                    RecommendedInstrument.NAKED_EYE to "Evento raríssimo: brilho estimado mag $magStr (visível em céu escuro)"
                estimatedVisualMag <= 8.5 ->
                    RecommendedInstrument.BINOCULARS to "Não visível a olho nu — exige binóculo ou telescópio (mag ~$magStr)"
                estimatedVisualMag <= 11.8 ->
                    RecommendedInstrument.TELESCOPE to "Não visível a olho nu — exige telescópio sob céu escuro (mag ~$magStr)"
                else ->
                    RecommendedInstrument.INFO_ONLY to "Apenas informativo (mag ~$magStr — invisível a olho nu e telescópios amadores)"
            }
        }
    }
}
