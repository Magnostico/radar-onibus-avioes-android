package com.magnostico.radarrio.data

enum class SkyInstrument(
    val code: String,
    val label: String,
    val shortLabel: String,
    val limitingMag: Double,
) {
    NAKED_EYE("NAKED_EYE", "Olho nu", "Olho nu", 5.5),
    BINOCULARS("BINOCULARS", "Binóculo", "Binóculo", 9.5),
    TELESCOPE("TELESCOPE", "Telescópio", "Telescópio", 12.5),
    ;

    companion object {
        fun fromCode(code: String): SkyInstrument =
            entries.firstOrNull { it.code == code } ?: NAKED_EYE
    }
}

enum class RecommendedInstrument(
    val code: String,
    val label: String,
    val badge: String,
) {
    NAKED_EYE("NAKED_EYE", "Olho nu", "👁 Olho nu"),
    BINOCULARS("BINOCULARS", "Binóculo", "🔭 Binóculo"),
    TELESCOPE("TELESCOPE", "Telescópio", "🪐 Telescópio"),
    INFO_ONLY("INFO_ONLY", "Só informação", "ℹ Só informação"),
    ;

    fun isSatisfiedBy(userInstrument: SkyInstrument): Boolean = when (this) {
        NAKED_EYE -> true
        BINOCULARS -> userInstrument == SkyInstrument.BINOCULARS || userInstrument == SkyInstrument.TELESCOPE
        TELESCOPE -> userInstrument == SkyInstrument.TELESCOPE
        INFO_ONLY -> false
    }
}

enum class VisibilityTier {
    GOOD,      // >= 7.0 (verde)
    MODERATE,  // 4.0..6.9 (amarelo)
    POOR,      // < 4.0 (vermelho)
}

enum class SkyEventKind(val label: String) {
    SUNSET("Pôr do Sol"),
    TWILIGHT("Crepúsculo"),
    GOLDEN_BLUE_HOUR("Hora Dourada / Azul"),
    MOON("Lua"),
    PLANET("Planeta"),
    SATELLITE("Satélite / ISS"),
    METEOR_SHOWER("Chuva de Meteoros"),
    ASTEROID("Asteroide Próximo"),
    COMET("Cometa"),
}

data class SkyConfig(
    val instrument: SkyInstrument = SkyInstrument.NAKED_EYE,
    val alertsEnabled: Boolean = true,
    val alertLeadMinutes: Int = 15,
    val alertMinScore: Int = 7,
    val silentNightAlerts: Boolean = false,
    val maxAlertsPerNight: Int = 4,
    val watchedEventIds: Set<String> = emptySet(),
)

data class SkyWeatherHour(
    val epochSec: Long,
    val cloudCoverPct: Int,
    val cloudLowPct: Int,
    val cloudMidPct: Int,
    val cloudHighPct: Int,
    val humidityPct: Int,
    val windKmh: Double,
    val precipProbPct: Int,
)

data class SkyWeatherForecast(
    val fetchedAtMs: Long = 0L,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val timezone: String = "",
    val hours: List<SkyWeatherHour> = emptyList(),
    val error: String = "",
    val fromCache: Boolean = false,
) {
    val isAvailable: Boolean get() = hours.isNotEmpty()

    fun atEpochMs(epochMs: Long): SkyWeatherHour? {
        if (hours.isEmpty()) return null
        val targetSec = epochMs / 1000L
        var best: SkyWeatherHour? = null
        var bestDiff = Long.MAX_VALUE
        for (h in hours) {
            val diff = kotlin.math.abs(h.epochSec - targetSec)
            if (diff < bestDiff) {
                bestDiff = diff
                best = h
            }
        }
        return if (bestDiff <= 7200L) best else null
    }

    fun ageLabel(nowMs: Long): String {
        if (fetchedAtMs <= 0L) return "sem previsão"
        val mins = ((nowMs - fetchedAtMs) / 60_000L).coerceAtLeast(0L)
        return when {
            mins < 2L -> "agora"
            mins < 60L -> "há ${mins}min"
            mins < 24 * 60L -> "há ${mins / 60}h"
            else -> "há ${mins / (24 * 60)}d"
        }
    }
}

data class VisibilityScore(
    val score: Double,
    val scoreInt: Int,
    val tier: VisibilityTier,
    val summaryPt: String,
    val cloudCoverPct: Int?,
    val sunAltDeg: Double,
    val objectAltDeg: Double,
    val moonPenalty: Double,
    val blockedByClouds: Boolean,
    val breakdownPt: String,
)

data class SkyTrackPoint(
    val epochMs: Long,
    val altitudeDeg: Double,
    val azimuthDeg: Double,
    val sunAltDeg: Double,
    val cloudCoverPct: Int? = null,
)

data class SunTwilightInfo(
    val sunriseMs: Long? = null,
    val sunsetMs: Long? = null,
    val goldenHourStartMs: Long? = null,
    val goldenHourEndMs: Long? = null,
    val blueHourStartMs: Long? = null,
    val blueHourEndMs: Long? = null,
    val civilDuskMs: Long? = null,
    val nauticalDuskMs: Long? = null,
    val astroDuskMs: Long? = null,
    val astroDawnMs: Long? = null,
    val nauticalDawnMs: Long? = null,
    val civilDawnMs: Long? = null,
    val nextSunriseMs: Long? = null,
    val currentSunAltDeg: Double = 0.0,
    val currentSunAzDeg: Double = 0.0,
    val skyDarknessLabel: String = "Calculando...",
)

data class MoonInfo(
    val phaseAngleDeg: Double = 0.0,
    val phaseFraction: Double = 0.0,
    val illuminationPct: Int = 0,
    val ageDays: Double = 0.0,
    val phaseNamePt: String = "Lua",
    val isSupermoon: Boolean = false,
    val distanceKm: Double = 384400.0,
    val altitudeDeg: Double = 0.0,
    val azimuthDeg: Double = 0.0,
    val compassSigla: String = "N",
    val compassName: String = "Norte",
    val riseMs: Long? = null,
    val setMs: Long? = null,
    val bestMs: Long? = null,
    val maxAltDeg: Double = 0.0,
    val visibility: VisibilityScore? = null,
    val trajectory: List<SkyTrackPoint> = emptyList(),
)

data class PlanetInfo(
    val id: String,
    val namePt: String,
    val symbol: String,
    val currentAltDeg: Double,
    val currentAzDeg: Double,
    val compassSigla: String,
    val compassName: String,
    val magnitude: Double,
    val distanceAu: Double,
    val elongationDeg: Double,
    val riseMs: Long?,
    val setMs: Long?,
    val bestWindowStartMs: Long?,
    val bestWindowEndMs: Long?,
    val bestPeakMs: Long?,
    val bestPeakAltDeg: Double,
    val bestPeakAzDeg: Double,
    val recommendedInstrument: RecommendedInstrument,
    val visibility: VisibilityScore,
    val trajectory: List<SkyTrackPoint>,
)

data class SatellitePass(
    val id: String,
    val noradId: Int,
    val name: String,
    val displayName: String,
    val category: String, // ISS | TIANGONG | HUBBLE | STARLINK | BRIGHT
    val aosMs: Long,
    val tcaMs: Long,
    val losMs: Long,
    val durationSec: Int,
    val aosAzDeg: Double,
    val maxElevDeg: Double,
    val maxElevAzDeg: Double,
    val losAzDeg: Double,
    val estimatedMag: Double,
    val sunlitPct: Int,
    val recommendedInstrument: RecommendedInstrument,
    val visibility: VisibilityScore,
    val trajectory: List<SkyTrackPoint>,
)

data class MeteorShowerEvent(
    val id: String,
    val namePt: String,
    val code: String,
    val peakDateMs: Long,
    val activeWindowLabel: String,
    val zhr: Int,
    val effectiveRatePerHour: Int,
    val radiantRaHours: Double,
    val radiantDecDeg: Double,
    val bestMs: Long,
    val radiantAltDeg: Double,
    val radiantAzDeg: Double,
    val moonIlluminationPct: Int,
    val moonInterferenceLabel: String,
    val isPeakSoon: Boolean,
    val visibility: VisibilityScore,
    val trajectory: List<SkyTrackPoint>,
)

data class NearEarthAsteroid(
    val id: String,
    val name: String,
    val closeApproachMs: Long,
    val diameterMinM: Double,
    val diameterMaxM: Double,
    val missDistanceKm: Double,
    val missDistanceLunar: Double,
    val missDistanceAu: Double,
    val velocityKms: Double,
    val absoluteMagH: Double,
    val estimatedVisualMag: Double,
    val potentiallyHazardous: Boolean,
    val recommendedInstrument: RecommendedInstrument,
    val honestyNotePt: String,
)

data class SkyComet(
    val id: String,
    val name: String,
    val magnitude: Double,
    val recommendedInstrument: RecommendedInstrument,
    val notePt: String,
)

data class SkyEventItem(
    val id: String,
    val kind: SkyEventKind,
    val title: String,
    val subtitle: String,
    val startMs: Long,
    val peakMs: Long,
    val endMs: Long,
    val azimuthDeg: Double? = null,
    val endAzimuthDeg: Double? = null,
    val elevationDeg: Double? = null,
    val magnitude: Double? = null,
    val recommendedInstrument: RecommendedInstrument = RecommendedInstrument.NAKED_EYE,
    val visibility: VisibilityScore? = null,
    val trajectory: List<SkyTrackPoint> = emptyList(),
    val details: List<Pair<String, String>> = emptyList(),
    val canRemind: Boolean = true,
    val isWatched: Boolean = false,
    val isInfoOnly: Boolean = false,
)

data class SkyDayAgenda(
    val dateKey: String,
    val dayTitlePt: String,
    val moonPhasePt: String,
    val moonIllumPct: Int,
    val eveningCloudPct: Int?,
    val events: List<SkyEventItem>,
)

data class SkySnapshot(
    val updatedAtMs: Long = 0L,
    val observerLat: Double = 0.0,
    val observerLon: Double = 0.0,
    val observerLabel: String = "",
    val skyConfig: SkyConfig = SkyConfig(),
    val weather: SkyWeatherForecast = SkyWeatherForecast(),
    val sun: SunTwilightInfo = SunTwilightInfo(),
    val moon: MoonInfo = MoonInfo(),
    val planets: List<PlanetInfo> = emptyList(),
    val satellitePasses: List<SatellitePass> = emptyList(),
    val tleUpdatedAtMs: Long = 0L,
    val tleCount: Int = 0,
    val tleError: String = "",
    val meteorShowers: List<MeteorShowerEvent> = emptyList(),
    val asteroids: List<NearEarthAsteroid> = emptyList(),
    val neoUpdatedAtMs: Long = 0L,
    val neoError: String = "",
    val comets: List<SkyComet> = emptyList(),
    val tonightEvents: List<SkyEventItem> = emptyList(),
    val agendaDays: List<SkyDayAgenda> = emptyList(),
    val scheduledAlertCount: Int = 0,
    val isLoading: Boolean = true,
)
