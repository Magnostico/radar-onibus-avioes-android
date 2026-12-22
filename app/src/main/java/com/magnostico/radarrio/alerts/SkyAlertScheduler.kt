package com.magnostico.radarrio.alerts

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.magnostico.radarrio.data.SkyConfig
import com.magnostico.radarrio.data.SkyEventItem
import com.magnostico.radarrio.data.SkyEventKind
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly WorkManager scheduler for Sky events.
 * Enforces anti-spam cap per night, prioritizes watched + highest-scoring clear-sky events,
 * and schedules each alert [SkyConfig.alertLeadMinutes] before the event.
 */
object SkyAlertScheduler {

    private const val TAG_SKY_ALERT = "sky_event_alert"

    /**
     * Pure selection function (unit-testable without Android Context) picking the top non-spam
     * upcoming alerts for the next 36 hours.
     */
    fun selectAlertsToSchedule(
        candidates: List<SkyEventItem>,
        cfg: SkyConfig,
        nowMs: Long,
    ): List<SkyEventItem> {
        val horizonEndMs = nowMs + 36L * 3600_000L
        val eligible = candidates.filter { ev ->
            ev.canRemind &&
                !ev.isInfoOnly &&
                ev.peakMs > nowMs + 2L * 60_000L &&
                ev.startMs <= horizonEndMs &&
                (ev.isWatched || (
                    cfg.alertsEnabled &&
                        ev.visibility != null &&
                        !ev.visibility.blockedByClouds &&
                        ev.visibility.score >= cfg.alertMinScore.toDouble()
                    ))
        }

        // Anti-spam: watched events + top-scored events, capped at maxAlertsPerNight
        return eligible
            .sortedWith(
                compareByDescending<SkyEventItem> { it.isWatched }
                    .thenByDescending { it.visibility?.score ?: 0.0 }
                    .thenBy { it.startMs }
            )
            .distinctBy { it.id }
            .take(cfg.maxAlertsPerNight.coerceIn(1, 8))
    }

    fun reschedule(
        context: Context,
        candidates: List<SkyEventItem>,
        cfg: SkyConfig,
        lat: Double,
        lon: Double,
    ): Int {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return 0
        wm.cancelAllWorkByTag(TAG_SKY_ALERT)

        val nowMs = System.currentTimeMillis()
        val selected = selectAlertsToSchedule(candidates, cfg, nowMs)
        val leadMs = cfg.alertLeadMinutes.coerceIn(5, 60) * 60_000L

        SkyAlertWorker.ensureChannels(context)

        var scheduled = 0
        for (ev in selected) {
            val fireAtMs = ev.startMs - leadMs
            val delayMs = (fireAtMs - nowMs).coerceAtLeast(10_000L)
            // Don't schedule if already firing after peak
            if (nowMs + delayMs > ev.peakMs) continue

            val data = Data.Builder()
                .putString(SkyAlertWorker.KEY_EVENT_ID, ev.id)
                .putString(SkyAlertWorker.KEY_TITLE, ev.title)
                .putLong(SkyAlertWorker.KEY_START_MS, ev.startMs)
                .putLong(SkyAlertWorker.KEY_PEAK_MS, ev.peakMs)
                .putDouble(SkyAlertWorker.KEY_AZ_DEG, ev.azimuthDeg ?: 0.0)
                .putDouble(SkyAlertWorker.KEY_ELEV_DEG, ev.elevationDeg ?: 30.0)
                .putBoolean(SkyAlertWorker.KEY_HAS_MAG, ev.magnitude != null)
                .putDouble(SkyAlertWorker.KEY_MAG, ev.magnitude ?: 0.0)
                .putBoolean(SkyAlertWorker.KEY_IS_WATCHED, ev.isWatched)
                .putBoolean(SkyAlertWorker.KEY_IS_MOON, ev.kind == SkyEventKind.MOON)
                .putBoolean(SkyAlertWorker.KEY_IS_METEOR, ev.kind == SkyEventKind.METEOR_SHOWER)
                .putDouble(SkyAlertWorker.KEY_LAT, lat)
                .putDouble(SkyAlertWorker.KEY_LON, lon)
                .build()

            val req = OneTimeWorkRequestBuilder<SkyAlertWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .addTag(TAG_SKY_ALERT)
                .build()

            wm.enqueueUniqueWork(
                "sky_alert_${ev.id}",
                ExistingWorkPolicy.REPLACE,
                req,
            )
            scheduled++
        }
        return scheduled
    }
}
