package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.SkyInstrument
import com.magnostico.radarrio.data.VisibilityScore
import com.magnostico.radarrio.data.VisibilityTier
import com.magnostico.radarrio.engine.GeoMath
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Computes a transparent 0..10 visibility score combining:
 * 1. Sky darkness (Sun elevation below horizon)
 * 2. Object elevation (below 10 deg rarely worth it; above 30 deg is great)
 * 3. Brightness (magnitude) relative to the user's selected instrument
 * 4. Lunar interference (illumination + angular distance)
 * 5. Hourly cloud cover / rain forecast (hard overcast veto -> 0.0)
 */
object VisibilityScorer {

    private val HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH'h'mm")

    fun score(
        objectName: String,
        eventMs: Long,
        zoneId: ZoneId,
        sunAltDeg: Double,
        objectAltDeg: Double,
        objectAzDeg: Double,
        magnitude: Double?,
        instrument: SkyInstrument,
        moonIllumPct: Int,
        moonAltDeg: Double,
        moonAngularSepDeg: Double,
        cloudCoverPct: Int?,
        precipProbPct: Int? = null,
        isMoonSelf: Boolean = false,
        isMeteorShower: Boolean = false,
    ): VisibilityScore {
        val timeStr = Instant.ofEpochMilli(eventMs).atZone(zoneId).format(HM_FMT)
        val (_, dirNome) = GeoMath.compassDir(objectAzDeg)
        val dirLower = dirNome.lowercase()

        // 0) Below horizon -> cannot observe
        if (objectAltDeg <= 0.5) {
            return VisibilityScore(
                score = 0.0,
                scoreInt = 0,
                tier = VisibilityTier.POOR,
                summaryPt = "$objectName abaixo do horizonte às $timeStr",
                cloudCoverPct = cloudCoverPct,
                sunAltDeg = sunAltDeg,
                objectAltDeg = objectAltDeg,
                moonPenalty = 0.0,
                blockedByClouds = false,
                breakdownPt = "Objeto abaixo do horizonte (${objectAltDeg.roundToInt()}°).",
            )
        }

        // 1) Hard cloud/rain veto: never promise visibility under overcast sky
        val overcast = (cloudCoverPct != null && cloudCoverPct >= 85) ||
            (precipProbPct != null && precipProbPct >= 75)
        if (overcast) {
            val cloudText = cloudCoverPct?.let { "$it% nublado" } ?: "chuva prevista"
            return VisibilityScore(
                score = 0.0,
                scoreInt = 0,
                tier = VisibilityTier.POOR,
                summaryPt = "$objectName às $timeStr — céu encoberto ($cloudText), não vale tentar",
                cloudCoverPct = cloudCoverPct,
                sunAltDeg = sunAltDeg,
                objectAltDeg = objectAltDeg,
                moonPenalty = 0.0,
                blockedByClouds = true,
                breakdownPt = "Bloqueado por nuvens ($cloudText).",
            )
        }

        // 2) Sky darkness factor (0..1)
        val darknessFactor = when {
            isMoonSelf -> when {
                sunAltDeg <= -6.0 -> 1.0
                sunAltDeg <= 0.0 -> 0.85
                sunAltDeg <= 15.0 -> 0.55
                else -> 0.35
            }
            sunAltDeg >= 0.0 -> 0.0
            sunAltDeg > -6.0 -> {
                // Civil twilight: only ultra-bright objects (Venus, Jupiter, bright ISS) are visible
                if (magnitude != null && magnitude <= -1.5) 0.48 else 0.12
            }
            sunAltDeg > -12.0 -> {
                // Nautical twilight: great for ISS & bright planets
                if (magnitude != null && magnitude <= 1.5) 0.85 else 0.55
            }
            sunAltDeg > -18.0 -> 0.94
            else -> 1.0
        }

        if (darknessFactor <= 0.01) {
            return VisibilityScore(
                score = 0.0,
                scoreInt = 0,
                tier = VisibilityTier.POOR,
                summaryPt = "$objectName às $timeStr — ainda está de dia (Sol acima do horizonte)",
                cloudCoverPct = cloudCoverPct,
                sunAltDeg = sunAltDeg,
                objectAltDeg = objectAltDeg,
                moonPenalty = 0.0,
                blockedByClouds = false,
                breakdownPt = "Dia claro (Sol a ${sunAltDeg.roundToInt()}°).",
            )
        }

        // 3) Elevation factor (0..1): <10 deg rarely worth it, >=30 deg is great
        val elevFactor = when {
            objectAltDeg < 5.0 -> 0.12
            objectAltDeg < 10.0 -> 0.12 + (objectAltDeg - 5.0) * (0.23 / 5.0) // 0.12..0.35
            objectAltDeg < 20.0 -> 0.35 + (objectAltDeg - 10.0) * (0.35 / 10.0) // 0.35..0.70
            objectAltDeg < 30.0 -> 0.70 + (objectAltDeg - 20.0) * (0.18 / 10.0) // 0.70..0.88
            objectAltDeg < 50.0 -> 0.88 + (objectAltDeg - 30.0) * (0.12 / 20.0) // 0.88..1.00
            else -> 1.0
        }

        // 4) Magnitude vs User Instrument factor (0..1)
        val twilightPenaltyMag = when {
            sunAltDeg > -6.0 -> 3.0
            sunAltDeg > -12.0 -> 1.5
            else -> 0.0
        }
        val effectiveLimit = instrument.limitingMag - twilightPenaltyMag
        val magFactor = if (magnitude == null) {
            0.85
        } else {
            val margin = effectiveLimit - magnitude
            when {
                margin < -0.5 -> 0.08
                margin < 0.3 -> 0.35 + (margin + 0.5) * 0.45
                margin < 1.5 -> 0.71 + (margin - 0.3) * (0.19 / 1.2)
                margin < 3.5 -> 0.90 + (margin - 1.5) * (0.10 / 2.0)
                else -> 1.0
            }
        }

        // 5) Lunar interference penalty (0..3.5 points subtracted)
        var moonPenalty = 0.0
        if (!isMoonSelf && moonAltDeg > 0.0 && moonIllumPct >= 20) {
            val illumFactor = (moonIllumPct / 100.0) * (moonIllumPct / 100.0)
            val proximityBoost = when {
                moonAngularSepDeg < 10.0 -> 1.8
                moonAngularSepDeg < 25.0 -> 1.3
                moonAngularSepDeg < 45.0 -> 1.0
                else -> 0.7
            }
            moonPenalty = when {
                isMeteorShower -> 3.6 * illumFactor
                magnitude != null && magnitude <= -1.0 -> 0.35 * illumFactor * proximityBoost
                magnitude != null && magnitude <= 1.5 -> 0.85 * illumFactor * proximityBoost
                magnitude != null && magnitude <= 4.0 -> 1.6 * illumFactor * proximityBoost
                else -> 2.4 * illumFactor * proximityBoost
            }
            moonPenalty = min(3.8, moonPenalty)
        }

        // 6) Cloud cover factor (strong weight)
        val cloudFactor = when {
            cloudCoverPct == null -> 0.85 // offline / no weather data -> cautious
            cloudCoverPct <= 15 -> 1.0
            cloudCoverPct <= 30 -> 1.0 - (cloudCoverPct - 15) * (0.15 / 15.0) // 1.00..0.85
            cloudCoverPct <= 55 -> 0.85 - (cloudCoverPct - 30) * (0.37 / 25.0) // 0.85..0.48
            else -> 0.48 - (cloudCoverPct - 55) * (0.36 / 30.0) // 0.48..0.12
        }.coerceIn(0.0, 1.0)

        val rainPenalty = if (precipProbPct != null && precipProbPct >= 40) {
            (precipProbPct - 40) * 0.04
        } else 0.0

        val baseAstro = 10.0 * darknessFactor * elevFactor * magFactor
        val afterMoon = max(0.0, baseAstro - moonPenalty)
        var finalScore = (afterMoon * cloudFactor - rainPenalty).coerceIn(0.0, 10.0)

        // Cap score if clouds are heavy (>= 55%) or elevation is very low (< 10 deg)
        if (cloudCoverPct != null && cloudCoverPct >= 55) {
            finalScore = min(finalScore, 4.9)
        }
        if (objectAltDeg < 10.0) {
            finalScore = min(finalScore, 4.5)
        }
        if (magnitude != null && (effectiveLimit - magnitude) < -0.5 && !isMoonSelf) {
            finalScore = min(finalScore, 2.0)
        }

        val rounded1 = (finalScore * 10.0).roundToInt() / 10.0
        val scoreInt = finalScore.roundToInt().coerceIn(0, 10)
        val tier = when {
            rounded1 >= 7.0 -> VisibilityTier.GOOD
            rounded1 >= 4.0 -> VisibilityTier.MODERATE
            else -> VisibilityTier.POOR
        }

        val heightPhrase = when {
            objectAltDeg >= 55.0 -> "bem alto (${objectAltDeg.roundToInt()}°)"
            objectAltDeg >= 30.0 -> "alto (${objectAltDeg.roundToInt()}°)"
            objectAltDeg >= 15.0 -> "altura média (${objectAltDeg.roundToInt()}°)"
            else -> "bem baixo no horizonte (${objectAltDeg.roundToInt()}°)"
        }
        val cloudPhrase = when {
            cloudCoverPct == null -> "nuvens sem dados"
            cloudCoverPct <= 15 -> "céu limpo ($cloudCoverPct% nuvens)"
            cloudCoverPct <= 40 -> "céu $cloudCoverPct% nublado"
            else -> "muitas nuvens ($cloudCoverPct%)"
        }

        val summary = when {
            magnitude != null && (effectiveLimit - magnitude) < -0.5 && !isMoonSelf ->
                "$objectName às $timeStr: muito fraco para ${instrument.shortLabel.lowercase()} (mag ${"%.1f".format(magnitude)})"
            else ->
                "$objectName às $timeStr, $cloudPhrase, olhe para $dirLower, $heightPhrase"
        }

        val breakdown = buildString {
            append("Sol ${sunAltDeg.roundToInt()}° • Altura ${objectAltDeg.roundToInt()}°")
            if (magnitude != null) append(" • Mag ${"%.1f".format(magnitude)}")
            if (cloudCoverPct != null) append(" • Nuvens $cloudCoverPct%")
            if (moonPenalty >= 0.6) append(" • Lua -${"%.1f".format(moonPenalty)}")
        }

        return VisibilityScore(
            score = rounded1,
            scoreInt = scoreInt,
            tier = tier,
            summaryPt = summary,
            cloudCoverPct = cloudCoverPct,
            sunAltDeg = sunAltDeg,
            objectAltDeg = objectAltDeg,
            moonPenalty = (moonPenalty * 10.0).roundToInt() / 10.0,
            blockedByClouds = false,
            breakdownPt = breakdown,
        )
    }
}
