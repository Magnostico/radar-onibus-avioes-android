package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.SkyWeatherForecast
import com.magnostico.radarrio.data.SkyWeatherHour
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.round

/**
 * Public, keyless Open-Meteo hourly cloud/weather client.
 * Rounds coordinates to 2 decimal places (~1 km) to protect privacy while matching weather grid precision.
 */
class OpenMeteoClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
) {
    fun fetchForecast(lat: Double, lon: Double, days: Int = 7): SkyWeatherForecast {
        val latR = round(lat * 100.0) / 100.0
        val lonR = round(lon * 100.0) / 100.0
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f" +
                "&hourly=cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high," +
                "relative_humidity_2m,wind_speed_10m,precipitation_probability" +
                "&timeformat=unixtime&timezone=auto&forecast_days=%d",
            latR,
            lonR,
            days.coerceIn(1, 7),
        )
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "RadarRioAndroid/2.0")
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Open-Meteo HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw IllegalStateException("Resposta vazia Open-Meteo")
            return parseOpenMeteoJson(body, latR, lonR, System.currentTimeMillis(), fromCache = false)
        }
    }

    companion object {
        fun parseOpenMeteoJson(
            rawJson: String,
            lat: Double,
            lon: Double,
            fetchedAtMs: Long,
            fromCache: Boolean,
        ): SkyWeatherForecast {
            val root = JSONObject(rawJson)
            val tz = root.optString("timezone", "")
            val hourly = root.optJSONObject("hourly")
                ?: return SkyWeatherForecast(fetchedAtMs = fetchedAtMs, lat = lat, lon = lon, timezone = tz, error = "Sem dados horários")

            val times = hourly.optJSONArray("time")
            val total = hourly.optJSONArray("cloud_cover")
            val low = hourly.optJSONArray("cloud_cover_low")
            val mid = hourly.optJSONArray("cloud_cover_mid")
            val high = hourly.optJSONArray("cloud_cover_high")
            val hum = hourly.optJSONArray("relative_humidity_2m")
            val wind = hourly.optJSONArray("wind_speed_10m")
            val precip = hourly.optJSONArray("precipitation_probability")

            val n = minOf(times?.length() ?: 0, total?.length() ?: 0)
            val list = ArrayList<SkyWeatherHour>(n)
            for (i in 0 until n) {
                val sec = times?.optLong(i, 0L) ?: 0L
                if (sec <= 0L) continue
                list.add(
                    SkyWeatherHour(
                        epochSec = sec,
                        cloudCoverPct = total?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                        cloudLowPct = low?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                        cloudMidPct = mid?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                        cloudHighPct = high?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                        humidityPct = hum?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                        windKmh = wind?.optDouble(i, 0.0) ?: 0.0,
                        precipProbPct = precip?.optInt(i, 0)?.coerceIn(0, 100) ?: 0,
                    )
                )
            }
            return SkyWeatherForecast(
                fetchedAtMs = fetchedAtMs,
                lat = lat,
                lon = lon,
                timezone = tz,
                hours = list,
                error = "",
                fromCache = fromCache,
            )
        }
    }
}
