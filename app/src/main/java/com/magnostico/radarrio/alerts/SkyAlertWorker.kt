package com.magnostico.radarrio.alerts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.magnostico.radarrio.MainActivity
import com.magnostico.radarrio.R
import com.magnostico.radarrio.data.ConfigStore
import com.magnostico.radarrio.data.SkyInstrument
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.engine.sky.OpenMeteoClient
import com.magnostico.radarrio.engine.sky.SkyEphemeris
import com.magnostico.radarrio.engine.sky.VisibilityScorer
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * WorkManager worker executed ~15 minutes (configurable) before a scheduled Sky event.
 * Re-checks live Open-Meteo cloud cover right before notifying:
 * - If sky turned overcast -> cancels auto-alert (never sends the user out to look at clouds!).
 * - Respects silent-night mode, Android 13+ POST_NOTIFICATIONS, and reuses RadarAlertManager feedback.
 */
class SkyAlertWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val eventId = inputData.getString(KEY_EVENT_ID) ?: return Result.success()
        val title = inputData.getString(KEY_TITLE) ?: return Result.success()
        val startMs = inputData.getLong(KEY_START_MS, 0L)
        val peakMs = inputData.getLong(KEY_PEAK_MS, startMs)
        val azDeg = inputData.getDouble(KEY_AZ_DEG, 0.0)
        val elevDeg = inputData.getDouble(KEY_ELEV_DEG, 30.0)
        val hasMag = inputData.getBoolean(KEY_HAS_MAG, false)
        val mag = if (hasMag) inputData.getDouble(KEY_MAG, 0.0) else null
        val isWatched = inputData.getBoolean(KEY_IS_WATCHED, false)
        val isMoon = inputData.getBoolean(KEY_IS_MOON, false)
        val isMeteor = inputData.getBoolean(KEY_IS_METEOR, false)
        val lat = inputData.getDouble(KEY_LAT, 0.0)
        val lon = inputData.getDouble(KEY_LON, 0.0)

        val nowMs = System.currentTimeMillis()
        // If event already passed while device was asleep, silently skip
        if (peakMs < nowMs - 5L * 60_000L) return Result.success()

        val store = ConfigStore(applicationContext)
        val skyCfg = store.loadSkyConfig()
        val radarCfg = store.loadConfig()
        if (!isWatched && !skyCfg.alertsEnabled) return Result.success()

        // Re-evaluate live cloud cover for the exact observer coordinates (with cache fallback if offline)
        val weather = try {
            val client = OpenMeteoClient(
                OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(6, TimeUnit.SECONDS)
                    .build()
            )
            client.fetchForecast(lat, lon, days = 2)
        } catch (_: Exception) {
            store.loadSkyWeatherRaw()?.let { cached ->
                runCatching {
                    OpenMeteoClient.parseOpenMeteoJson(cached.rawJson, cached.lat, cached.lon, cached.fetchedAtMs, fromCache = true)
                }.getOrNull()
            }
        }

        val wh = weather?.atEpochMs(peakMs)
        val sunAlt = SkyEphemeris.sunHorizontal(peakMs, lat, lon).geometricAltDeg
        val (moonEph, moonHor) = SkyEphemeris.moonHorizontal(peakMs, lat, lon)
        val moonSep = SkyEphemeris.angularSeparationDeg(elevDeg, azDeg, moonHor.altitudeDeg, moonHor.azimuthDeg)
        val zoneId = ZoneId.systemDefault()

        val freshScore = VisibilityScorer.score(
            objectName = title,
            eventMs = peakMs,
            zoneId = zoneId,
            sunAltDeg = sunAlt,
            objectAltDeg = elevDeg,
            objectAzDeg = azDeg,
            magnitude = mag,
            instrument = skyCfg.instrument,
            moonIllumPct = moonEph.illuminationPct,
            moonAltDeg = moonHor.altitudeDeg,
            moonAngularSepDeg = moonSep,
            cloudCoverPct = wh?.cloudCoverPct,
            precipProbPct = wh?.precipProbPct,
            isMoonSelf = isMoon,
            isMeteorShower = isMeteor,
        )

        // Cancel if sky clouded over! Never send user outside to stare at clouds.
        if (freshScore.blockedByClouds || (!isWatched && freshScore.score < skyCfg.alertMinScore.toDouble())) {
            if (isWatched && freshScore.blockedByClouds) {
                val cloudTxt = freshScore.cloudCoverPct?.let { "$it% nuvens" } ?: "céu encoberto"
                postNotification(
                    notifId = eventId.hashCode(),
                    title = "☁ Alerta cancelado por nuvens: $title",
                    body = "Previsão atualizada indicou $cloudTxt no horário do evento.",
                    silent = true,
                )
            }
            return Result.success()
        }

        val minsLeft = ((startMs - nowMs) / 60_000L).coerceAtLeast(1L)
        val hm = Instant.ofEpochMilli(peakMs).atZone(zoneId).format(DateTimeFormatter.ofPattern("HH'h'mm"))
        val (sigla, dirName) = GeoMath.compassDir(azDeg)
        val cloudPart = wh?.let { " • Céu ${it.cloudCoverPct}% nublado" } ?: ""
        val notifTitle = "✨ $title em ~${minsLeft} min (Nota ${"%.1f".format(freshScore.score)}/10)"
        val notifBody = "Pico às $hm • Olhe para $dirName ($sigla), ${elevDeg.roundToInt()}° de altura$cloudPart"

        postNotification(
            notifId = eventId.hashCode(),
            title = notifTitle,
            body = notifBody,
            silent = skyCfg.silentNightAlerts || radarCfg.silenciarAlertas,
        )

        // Gentle optional audio/haptic reuse from RadarAlertManager when not muted/silent-night
        if (!skyCfg.silentNightAlerts && !radarCfg.silenciarAlertas) {
            val am = RadarAlertManager(applicationContext)
            am.onSkyAlert(silentNight = false, vibrateEnabled = radarCfg.vibrarAlertas)
            am.release()
        }

        return Result.success()
    }

    private fun postNotification(notifId: Int, title: String, body: String, silent: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannels(applicationContext)
        val channelId = if (silent) CHANNEL_SILENT else CHANNEL_AUDIBLE

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SKY_TAB, true)
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setSilent(silent)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(applicationContext).notify(notifId, notif)
        }
    }

    companion object {
        const val CHANNEL_AUDIBLE = "radar_sky_alerts"
        const val CHANNEL_SILENT = "radar_sky_alerts_silent"
        const val EXTRA_OPEN_SKY_TAB = "open_sky_tab"

        const val KEY_EVENT_ID = "event_id"
        const val KEY_TITLE = "title"
        const val KEY_START_MS = "start_ms"
        const val KEY_PEAK_MS = "peak_ms"
        const val KEY_AZ_DEG = "az_deg"
        const val KEY_ELEV_DEG = "elev_deg"
        const val KEY_HAS_MAG = "has_mag"
        const val KEY_MAG = "mag"
        const val KEY_IS_WATCHED = "is_watched"
        const val KEY_IS_MOON = "is_moon"
        const val KEY_IS_METEOR = "is_meteor"
        const val KEY_LAT = "lat"
        const val KEY_LON = "lon"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val audible = NotificationChannel(
                CHANNEL_AUDIBLE,
                "Alertas do Céu (Astronomia)",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Avisos antes de passagens da ISS, planetas e eventos astronômicos com céu limpo."
            }
            val silent = NotificationChannel(
                CHANNEL_SILENT,
                "Alertas do Céu (Silencioso à Noite)",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Avisos visuais silenciosos de astronomia sem som ou vibração à noite."
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(audible)
            nm.createNotificationChannel(silent)
        }
    }
}
