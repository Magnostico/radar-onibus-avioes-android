package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.*

/**
 * Embedded catalog of major annual meteor showers with dynamic local radiant elevation,
 * Moon interference evaluation, and VisibilityScorer integration for ANY observer location.
 */
object MeteorShowerCatalog {

    data class ShowerSpec(
        val code: String,
        val namePt: String,
        val startMonth: Int,
        val startDay: Int,
        val peakMonth: Int,
        val peakDay: Int,
        val endMonth: Int,
        val endDay: Int,
        val zhr: Int,
        val radiantRaHours: Double,
        val radiantDecDeg: Double,
        val windowLabel: String,
    )

    val SHOWERS: List<ShowerSpec> = listOf(
        ShowerSpec("QUA", "Quadrântidas", 1, 1, 1, 3, 1, 6, 120, 15.3, 49.0, "1–6 Jan"),
        ShowerSpec("LYR", "Líridas", 4, 16, 4, 22, 4, 25, 18, 18.1, 34.0, "16–25 Abr"),
        ShowerSpec("ETA", "Eta Aquáridas", 4, 19, 5, 6, 5, 28, 50, 22.5, -1.0, "19 Abr–28 Mai"),
        ShowerSpec("SDA", "Delta Aquáridas do Sul", 7, 12, 7, 30, 8, 23, 25, 22.7, -16.0, "12 Jul–23 Ago"),
        ShowerSpec("PER", "Perseidas", 7, 17, 8, 12, 8, 24, 100, 3.2, 58.0, "17 Jul–24 Ago"),
        ShowerSpec("DRA", "Dracônidas", 10, 6, 10, 8, 10, 10, 10, 17.5, 54.0, "6–10 Out"),
        ShowerSpec("ORI", "Orionídeas", 10, 2, 10, 21, 11, 7, 20, 6.3, 16.0, "2 Out–7 Nov"),
        ShowerSpec("STA", "Táuridas do Sul", 10, 10, 11, 5, 11, 20, 10, 3.5, 14.0, "10 Out–20 Nov"),
        ShowerSpec("LEO", "Leônidas", 11, 6, 11, 17, 11, 30, 15, 10.1, 22.0, "6–30 Nov"),
        ShowerSpec("GEM", "Gemínidas", 12, 4, 12, 14, 12, 20, 150, 7.5, 33.0, "4–20 Dez"),
        ShowerSpec("URS", "Úrsidas", 12, 17, 12, 22, 12, 26, 10, 14.5, 76.0, "17–26 Dez"),
    )

    /**
     * Evaluates meteor showers active during the [daysAhead]-day window starting at [nowMs]
     * (plus includes the next upcoming major peak if within 21 days so the user can plan ahead).
     */
    fun evaluateActiveAndUpcoming(
        nowMs: Long,
        daysAhead: Int,
        latDeg: Double,
        lonDeg: Double,
        weather: SkyWeatherForecast,
        instrument: SkyInstrument,
        zoneId: ZoneId,
    ): List<MeteorShowerEvent> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val windowEnd = today.plusDays(daysAhead.toLong())
        val results = mutableListOf<MeteorShowerEvent>()

        for (spec in SHOWERS) {
            // Check current year and adjacent year (handles Dec -> Jan Quadrantids cleanly)
            val candidateYears = listOf(today.year, today.year + 1)
            for (yr in candidateYears) {
                val peakDate = LocalDate.of(yr, spec.peakMonth, spec.peakDay)
                val startDate = LocalDate.of(yr, spec.startMonth, spec.startDay)
                val endDate = LocalDate.of(yr, spec.endMonth, spec.endDay)

                val overlapsWindow = !endDate.isBefore(today) && !startDate.isAfter(windowEnd)
                val daysToPeak = ChronoUnit.DAYS.between(today, peakDate)
                val peakSoon = daysToPeak in -1..14

                if (!overlapsWindow && !peakSoon) continue

                // Pick evaluation night: peakDate if within window, else today if currently active
                val evalDate = when {
                    !peakDate.isBefore(today) && !peakDate.isAfter(windowEnd) -> peakDate
                    !today.isBefore(startDate) && !today.isAfter(endDate) -> today
                    else -> peakDate
                }

                val event = evaluateShowerOnNight(
                    spec = spec,
                    evalDate = evalDate,
                    peakDate = peakDate,
                    isPeakSoon = abs(ChronoUnit.DAYS.between(evalDate, peakDate)) <= 2,
                    latDeg = latDeg,
                    lonDeg = lonDeg,
                    weather = weather,
                    instrument = instrument,
                    zoneId = zoneId,
                )
                if (results.none { it.code == event.code }) {
                    results.add(event)
                }
                break
            }
        }

        return results.sortedWith(
            compareByDescending<MeteorShowerEvent> { it.isPeakSoon }
                .thenByDescending { it.visibility.score }
                .thenBy { it.peakDateMs }
        )
    }

    private fun evaluateShowerOnNight(
        spec: ShowerSpec,
        evalDate: LocalDate,
        peakDate: LocalDate,
        isPeakSoon: Boolean,
        latDeg: Double,
        lonDeg: Double,
        weather: SkyWeatherForecast,
        instrument: SkyInstrument,
        zoneId: ZoneId,
    ): MeteorShowerEvent {
        val anchorNoon = evalDate.atTime(12, 0).atZone(zoneId).toInstant().toEpochMilli()
        val sun = SkyEphemeris.computeSunTwilightForNight(anchorNoon + 4L * 3600_000L, latDeg, lonDeg, zoneId)
        val nightStart = sun.sunsetMs ?: evalDate.atTime(19, 0).atZone(zoneId).toInstant().toEpochMilli()
        val nightEnd = sun.nextSunriseMs ?: (nightStart + 11L * 3600_000L)

        val raDeg = spec.radiantRaHours * 15.0
        val decDeg = spec.radiantDecDeg
        val stepMs = 30L * 60_000L

        val trajectory = mutableListOf<SkyTrackPoint>()
        var bestMs = (nightStart + nightEnd) / 2L
        var bestAlt = -90.0
        var bestAz = 0.0
        var bestScore: VisibilityScore? = null
        var bestMoonIllum = 0

        var t = nightStart
        while (t <= nightEnd) {
            val jd = SkyEphemeris.epochMsToJd(t)
            val radH = SkyEphemeris.equatorialToHorizontal(raDeg, decDeg, jd, latDeg, lonDeg)
            val sAlt = SkyEphemeris.sunHorizontal(t, latDeg, lonDeg).geometricAltDeg
            val (mEph, mHor) = SkyEphemeris.moonHorizontal(t, latDeg, lonDeg)
            val wh = weather.atEpochMs(t)
            trajectory.add(SkyTrackPoint(t, radH.altitudeDeg, radH.azimuthDeg, sAlt, wh?.cloudCoverPct))

            if (sAlt <= -10.0) {
                val moonSep = SkyEphemeris.angularSeparationDeg(radH.altitudeDeg, radH.azimuthDeg, mHor.altitudeDeg, mHor.azimuthDeg)
                val sc = VisibilityScorer.score(
                    objectName = "Chuva ${spec.namePt}",
                    eventMs = t,
                    zoneId = zoneId,
                    sunAltDeg = sAlt,
                    objectAltDeg = radH.altitudeDeg,
                    objectAzDeg = radH.azimuthDeg,
                    magnitude = 2.0, // typical visible meteors
                    instrument = instrument,
                    moonIllumPct = mEph.illuminationPct,
                    moonAltDeg = mHor.altitudeDeg,
                    moonAngularSepDeg = moonSep,
                    cloudCoverPct = wh?.cloudCoverPct,
                    precipProbPct = wh?.precipProbPct,
                    isMeteorShower = true,
                )
                if (bestScore == null || sc.score > bestScore.score ||
                    (sc.score == bestScore.score && radH.altitudeDeg > bestAlt)
                ) {
                    bestScore = sc
                    bestMs = t
                    bestAlt = radH.altitudeDeg
                    bestAz = radH.azimuthDeg
                    bestMoonIllum = mEph.illuminationPct
                }
            }
            t += stepMs
        }

        val finalScore = bestScore ?: run {
            val jd = SkyEphemeris.epochMsToJd(bestMs)
            val radH = SkyEphemeris.equatorialToHorizontal(raDeg, decDeg, jd, latDeg, lonDeg)
            val (mEph, mHor) = SkyEphemeris.moonHorizontal(bestMs, latDeg, lonDeg)
            bestAlt = radH.altitudeDeg
            bestAz = radH.azimuthDeg
            bestMoonIllum = mEph.illuminationPct
            VisibilityScorer.score(
                objectName = "Chuva ${spec.namePt}",
                eventMs = bestMs,
                zoneId = zoneId,
                sunAltDeg = -18.0,
                objectAltDeg = radH.altitudeDeg,
                objectAzDeg = radH.azimuthDeg,
                magnitude = 2.0,
                instrument = instrument,
                moonIllumPct = mEph.illuminationPct,
                moonAltDeg = mHor.altitudeDeg,
                moonAngularSepDeg = 90.0,
                cloudCoverPct = weather.atEpochMs(bestMs)?.cloudCoverPct,
                precipProbPct = weather.atEpochMs(bestMs)?.precipProbPct,
                isMeteorShower = true,
            )
        }

        // Effective visible rate scales with sin(radiantAlt), distance from peak, and lunar glare
        val daysFromPeak = abs(ChronoUnit.DAYS.between(evalDate, peakDate)).toDouble()
        val peakDecay = exp(-daysFromPeak / 3.5)
        val altFactor = if (bestAlt > 0.0) sin(Math.toRadians(bestAlt)) else 0.0
        val moonReduction = 1.0 - (bestMoonIllum / 100.0) * 0.6
        val effectiveRate = (spec.zhr * peakDecay * altFactor * moonReduction).roundToInt().coerceAtLeast(0)

        val moonLabel = when {
            bestMoonIllum <= 20 -> "Lua fraca ($bestMoonIllum%) — céu favorável"
            bestMoonIllum <= 55 -> "Lua parcial ($bestMoonIllum%) — interferência moderada"
            else -> "Lua brilhante ($bestMoonIllum%) — ofusca meteoros fracos"
        }

        val peakMs = peakDate.atTime(2, 0).atZone(zoneId).toInstant().toEpochMilli()
        return MeteorShowerEvent(
            id = "meteor_${spec.code}_${evalDate}",
            namePt = spec.namePt,
            code = spec.code,
            peakDateMs = peakMs,
            activeWindowLabel = spec.windowLabel,
            zhr = spec.zhr,
            effectiveRatePerHour = effectiveRate,
            radiantRaHours = spec.radiantRaHours,
            radiantDecDeg = spec.radiantDecDeg,
            bestMs = bestMs,
            radiantAltDeg = bestAlt,
            radiantAzDeg = bestAz,
            moonIlluminationPct = bestMoonIllum,
            moonInterferenceLabel = moonLabel,
            isPeakSoon = isPeakSoon,
            visibility = finalScore,
            trajectory = trajectory,
        )
    }
}
