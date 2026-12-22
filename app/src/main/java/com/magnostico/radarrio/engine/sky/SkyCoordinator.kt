package com.magnostico.radarrio.engine.sky

import android.content.Context
import com.magnostico.radarrio.alerts.SkyAlertScheduler
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Coordinates all Astronomy ("Céu") calculations and public feeds for ANY observer location:
 * - Local ephemerides (Sun, twilights, Moon, planets) — 100% offline capable
 * - Open-Meteo 7-day hourly cloud cover & weather with local disk cache
 * - CelesTrak TLE (daily disk cache) + local SGP4 7-day visible satellite pass prediction
 * - Meteor shower annual catalog with local radiant + Moon interference
 * - NASA NeoWs 7-day close approaches (cached 12h, honest visibility classification)
 * - WorkManager smart alert scheduling with pre-event cloud re-evaluation
 */
class SkyCoordinator(
    private val context: Context,
    private val store: ConfigStore = ConfigStore(context),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val celesTrak = CelesTrakClient(http)
    private val nasaNeo = NasaNeoClient(http)

    private val _snapshot = MutableStateFlow(SkySnapshot(skyConfig = store.loadSkyConfig()))
    val snapshot: StateFlow<SkySnapshot> = _snapshot.asStateFlow()

    @Volatile private var currentLat: Double = 0.0
    @Volatile private var currentLon: Double = 0.0
    @Volatile private var currentLabel: String = ""
    @Volatile private var hasLocation: Boolean = false
    @Volatile private var skyConfig: SkyConfig = store.loadSkyConfig()
    @Volatile private var cachedWeather: SkyWeatherForecast = SkyWeatherForecast()
    @Volatile private var trackedSatellites: List<Sgp4Propagator.TleRecord> = emptyList()
    @Volatile private var tleUpdatedAtMs: Long = 0L
    @Volatile private var tleError: String = ""
    @Volatile private var cachedAsteroids: List<NearEarthAsteroid> = emptyList()
    @Volatile private var neoUpdatedAtMs: Long = 0L
    @Volatile private var neoError: String = ""

    private var computeJob: Job? = null
    private var weatherJob: Job? = null
    private var tleJob: Job? = null
    private var neoJob: Job? = null
    private var periodicJob: Job? = null

    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val dayFmt = DateTimeFormatter.ofPattern("EEE dd/MM", Locale("pt", "BR"))

    fun getTrackedSatellites(): List<Sgp4Propagator.TleRecord> = trackedSatellites

    fun start(initialLat: Double, initialLon: Double, initialLabel: String) {
        currentLat = initialLat
        currentLon = initialLon
        currentLabel = initialLabel
        hasLocation = true

        // Hydrate all offline disk caches first so UI is immediate even offline
        scope.launch(Dispatchers.IO) {
            loadWeatherFromDiskCache(initialLat, initialLon)
            loadTleFromDiskCache()
            loadNeoFromDiskCache()
            recomputeAll()
            refreshWeatherIfNeeded(force = false)
            refreshTlesIfNeeded(force = false)
            refreshNeoIfNeeded(force = false)
        }

        // Refresh ephemeris every 60s, weather every 30 min, TLE/Neo daily
        periodicJob?.cancel()
        periodicJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(60_000L)
                ticks++
                recomputeAll()
                if (ticks % 30 == 0) {
                    refreshWeatherIfNeeded(force = false)
                    refreshTlesIfNeeded(force = false)
                    refreshNeoIfNeeded(force = false)
                }
            }
        }
    }

    fun onObserverLocationChanged(lat: Double, lon: Double, label: String) {
        val movedSignificantly = !hasLocation ||
            GeoMath.distMeters(currentLat, currentLon, lat, lon) > 250.0 ||
            currentLabel != label
        currentLat = lat
        currentLon = lon
        currentLabel = label
        hasLocation = true
        if (movedSignificantly) {
            scope.launch(Dispatchers.IO) {
                loadWeatherFromDiskCache(lat, lon)
                recomputeAll()
                refreshWeatherIfNeeded(force = false)
            }
        }
    }

    fun updateSkyConfig(transform: (SkyConfig) -> SkyConfig) {
        val next = transform(skyConfig)
        skyConfig = next
        _snapshot.value = _snapshot.value.copy(skyConfig = next)
        scope.launch(Dispatchers.IO) {
            store.saveSkyConfig(next)
            recomputeAll()
        }
    }

    fun toggleWatchEvent(eventId: String) {
        updateSkyConfig { cfg ->
            val set = cfg.watchedEventIds.toMutableSet()
            if (!set.add(eventId)) set.remove(eventId)
            cfg.copy(watchedEventIds = set)
        }
    }

    fun forceRefresh() {
        scope.launch(Dispatchers.IO) {
            refreshWeatherIfNeeded(force = true)
            refreshTlesIfNeeded(force = true)
            refreshNeoIfNeeded(force = true)
            recomputeAll()
        }
    }

    private fun loadWeatherFromDiskCache(lat: Double, lon: Double) {
        val cached = store.loadSkyWeatherRaw() ?: return
        if (GeoMath.distMeters(cached.lat, cached.lon, lat, lon) <= 25_000.0) {
            runCatching {
                cachedWeather = OpenMeteoClient.parseOpenMeteoJson(
                    rawJson = cached.rawJson,
                    lat = cached.lat,
                    lon = cached.lon,
                    fetchedAtMs = cached.fetchedAtMs,
                    fromCache = true,
                )
            }
        }
    }

    private fun loadTleFromDiskCache() {
        val cached = store.loadSkyTleCache() ?: return
        val curated = CelesTrakClient.curateSatellites(
            stationsTle = cached.stationsTle,
            visualTle = cached.visualTle,
            starlinkTle = cached.starlinkTle,
        )
        if (curated.isNotEmpty()) {
            trackedSatellites = curated
            tleUpdatedAtMs = cached.fetchedAtMs
        }
    }

    private fun loadNeoFromDiskCache() {
        val cached = store.loadSkyNeoCache() ?: return
        runCatching {
            val parsed = NasaNeoClient.parseNeoWsJson(cached.rawJson)
            if (parsed.isNotEmpty()) {
                cachedAsteroids = parsed
                neoUpdatedAtMs = cached.fetchedAtMs
            }
        }
    }

    private fun refreshWeatherIfNeeded(force: Boolean) {
        if (!hasLocation) return
        val lat = currentLat
        val lon = currentLon
        val now = System.currentTimeMillis()
        val stale = !cachedWeather.isAvailable ||
            (now - cachedWeather.fetchedAtMs) > 30L * 60_000L ||
            GeoMath.distMeters(cachedWeather.lat, cachedWeather.lon, lat, lon) > 5_000.0
        if (!force && !stale) return

        weatherJob?.cancel()
        weatherJob = scope.launch(Dispatchers.IO) {
            try {
                val latR = round(lat * 100.0) / 100.0
                val lonR = round(lon * 100.0) / 100.0
                val url = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f" +
                        "&hourly=cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high," +
                        "relative_humidity_2m,wind_speed_10m,precipitation_probability" +
                        "&timeformat=unixtime&timezone=auto&forecast_days=7",
                    latR,
                    lonR,
                )
                val req = Request.Builder().url(url).header("User-Agent", "RadarRioAndroid/2.0").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val raw = resp.body?.string() ?: throw IllegalStateException("Vazio")
                    val parsed = OpenMeteoClient.parseOpenMeteoJson(raw, latR, lonR, System.currentTimeMillis(), fromCache = false)
                    cachedWeather = parsed
                    store.saveSkyWeatherRaw(latR, lonR, parsed.fetchedAtMs, raw)
                }
            } catch (e: Exception) {
                cachedWeather = cachedWeather.copy(
                    error = if (cachedWeather.isAvailable) "Offline (usando cache)" else "Sem previsão de nuvens (${e.message ?: "offline"})",
                    fromCache = cachedWeather.isAvailable,
                )
            }
            recomputeAll()
        }
    }

    private fun refreshTlesIfNeeded(force: Boolean) {
        val now = System.currentTimeMillis()
        val stale = trackedSatellites.isEmpty() || (now - tleUpdatedAtMs) > 20L * 3600_000L
        if (!force && !stale) return

        tleJob?.cancel()
        tleJob = scope.launch(Dispatchers.IO) {
            try {
                val bundle = celesTrak.fetchAll()
                val curated = CelesTrakClient.curateSatellites(
                    stationsTle = bundle.stationsTle,
                    visualTle = bundle.visualTle,
                    starlinkTle = bundle.starlinkTle,
                )
                if (curated.isNotEmpty()) {
                    trackedSatellites = curated
                    tleUpdatedAtMs = bundle.fetchedAtMs
                    tleError = ""
                    store.saveSkyTleCache(
                        fetchedAtMs = bundle.fetchedAtMs,
                        stationsTle = bundle.stationsTle,
                        visualTle = bundle.visualTle,
                        starlinkTle = bundle.starlinkTle,
                    )
                }
            } catch (e: Exception) {
                tleError = if (trackedSatellites.isNotEmpty()) {
                    "TLE em cache offline"
                } else {
                    "Falha CelesTrak (${e.message ?: "offline"})"
                }
            }
            recomputeAll()
        }
    }

    private fun refreshNeoIfNeeded(force: Boolean) {
        val now = System.currentTimeMillis()
        val stale = cachedAsteroids.isEmpty() || (now - neoUpdatedAtMs) > 12L * 3600_000L
        if (!force && !stale) return

        neoJob?.cancel()
        neoJob = scope.launch(Dispatchers.IO) {
            try {
                val today = LocalDate.now(ZoneId.systemDefault())
                val raw = nasaNeo.fetchRawFeed(today, days = 7)
                val parsed = NasaNeoClient.parseNeoWsJson(raw)
                if (parsed.isNotEmpty()) {
                    cachedAsteroids = parsed
                    neoUpdatedAtMs = System.currentTimeMillis()
                    neoError = ""
                    store.saveSkyNeoCache(neoUpdatedAtMs, today.toString(), raw)
                }
            } catch (e: Exception) {
                neoError = if (cachedAsteroids.isNotEmpty()) {
                    "NeoWs em cache offline"
                } else {
                    "NASA NeoWs indisponível (${e.message ?: "offline"})"
                }
            }
            recomputeAll()
        }
    }

    private fun recomputeAll() {
        if (!hasLocation) return
        computeJob?.cancel()
        computeJob = scope.launch(Dispatchers.Default) {
            val nowMs = System.currentTimeMillis()
            val lat = currentLat
            val lon = currentLon
            val label = currentLabel
            val cfg = skyConfig
            val weather = cachedWeather
            val zoneId = ZoneId.systemDefault()

            val sun = SkyEphemeris.computeSunTwilightForNight(nowMs, lat, lon, zoneId)
            val moon = SkyEphemeris.computeMoonForNight(nowMs, lat, lon, sun, weather, cfg.instrument, zoneId)
            val planets = SkyEphemeris.computePlanetsForNight(nowMs, lat, lon, sun, weather, cfg.instrument, zoneId)

            val satPasses = if (trackedSatellites.isNotEmpty()) {
                Sgp4Propagator.predictVisiblePasses(
                    satellites = trackedSatellites,
                    startMs = nowMs - 10L * 60_000L,
                    daysAhead = 7,
                    latDeg = lat,
                    lonDeg = lon,
                    weather = weather,
                    instrument = cfg.instrument,
                    zoneId = zoneId,
                )
            } else {
                emptyList()
            }

            val meteorShowers = MeteorShowerCatalog.evaluateActiveAndUpcoming(
                nowMs = nowMs,
                daysAhead = 7,
                latDeg = lat,
                lonDeg = lon,
                weather = weather,
                instrument = cfg.instrument,
                zoneId = zoneId,
            )

            val asteroids = cachedAsteroids.take(15)

            val tonight = buildTonightTimeline(
                nowMs = nowMs,
                zoneId = zoneId,
                sun = sun,
                moon = moon,
                planets = planets,
                satPasses = satPasses,
                meteorShowers = meteorShowers,
                weather = weather,
                cfg = cfg,
            )

            val agendaDays = buildSevenDayAgenda(
                nowMs = nowMs,
                lat = lat,
                lon = lon,
                zoneId = zoneId,
                planets = planets,
                satPasses = satPasses,
                meteorShowers = meteorShowers,
                asteroids = asteroids,
                weather = weather,
                cfg = cfg,
            )

            val alertCandidates = buildList {
                addAll(tonight)
                agendaDays.take(2).forEach { day ->
                    day.events.forEach { ev ->
                        if (none { it.id == ev.id }) add(ev)
                    }
                }
            }
            val scheduledCount = SkyAlertScheduler.reschedule(
                context = context,
                candidates = alertCandidates,
                cfg = cfg,
                lat = lat,
                lon = lon,
            )

            _snapshot.value = _snapshot.value.copy(
                updatedAtMs = nowMs,
                observerLat = lat,
                observerLon = lon,
                observerLabel = label,
                skyConfig = cfg,
                weather = weather,
                sun = sun,
                moon = moon,
                planets = planets,
                satellitePasses = satPasses,
                tleUpdatedAtMs = tleUpdatedAtMs,
                tleCount = trackedSatellites.size,
                tleError = tleError,
                meteorShowers = meteorShowers,
                asteroids = asteroids,
                neoUpdatedAtMs = neoUpdatedAtMs,
                neoError = neoError,
                comets = emptyList(), // Clean structure ready — never fabricates bright comets
                tonightEvents = tonight,
                agendaDays = agendaDays,
                scheduledAlertCount = scheduledCount,
                isLoading = false,
            )
        }
    }

    internal fun satellitePassToEvent(
        pass: SatellitePass,
        zoneId: ZoneId,
        cfg: SkyConfig,
    ): SkyEventItem {
        fun fmt(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zoneId).format(hmFmt)
        val (aosSigla, aosDir) = GeoMath.compassDir(pass.aosAzDeg)
        val (maxSigla, maxDir) = GeoMath.compassDir(pass.maxElevAzDeg)
        val (losSigla, losDir) = GeoMath.compassDir(pass.losAzDeg)
        val durMin = pass.durationSec / 60
        val durRem = pass.durationSec % 60
        val durStr = if (durMin > 0) "${durMin}m ${durRem}s" else "${durRem}s"
        val icon = when (pass.category) {
            "ISS", "TIANGONG" -> "🛰 "
            "HUBBLE" -> "🔭 "
            "STARLINK" -> "✨ "
            else -> "📡 "
        }

        return SkyEventItem(
            id = pass.id,
            kind = SkyEventKind.SATELLITE,
            title = "$icon${pass.displayName}",
            subtitle = pass.visibility.summaryPt,
            startMs = pass.aosMs,
            peakMs = pass.tcaMs,
            endMs = pass.losMs,
            azimuthDeg = pass.maxElevAzDeg,
            endAzimuthDeg = pass.losAzDeg,
            elevationDeg = pass.maxElevDeg,
            magnitude = pass.estimatedMag,
            recommendedInstrument = pass.recommendedInstrument,
            visibility = pass.visibility,
            trajectory = pass.trajectory,
            details = listOf(
                "Início (aparece em)" to "${fmt(pass.aosMs)} • $aosSigla ($aosDir)",
                "Pico (elevação máx.)" to "${fmt(pass.tcaMs)} • $maxSigla ($maxDir) • ${pass.maxElevDeg.roundToInt()}°",
                "Fim (desaparece em)" to "${fmt(pass.losMs)} • $losSigla ($losDir)",
                "Duração visível" to durStr,
                "Brilho estimado" to "mag ${"%.1f".format(pass.estimatedMag)} (iluminado ${pass.sunlitPct}%)",
                "NORAD ID" to "${pass.noradId}",
                "Instrumento recomendado" to pass.recommendedInstrument.label,
                "Critério da nota" to pass.visibility.breakdownPt,
            ),
            canRemind = true,
            isWatched = pass.id in cfg.watchedEventIds,
        )
    }

    internal fun meteorShowerToEvent(
        m: MeteorShowerEvent,
        zoneId: ZoneId,
        cfg: SkyConfig,
    ): SkyEventItem {
        fun fmt(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zoneId).format(hmFmt)
        val (sigla, dirName) = GeoMath.compassDir(m.radiantAzDeg)
        val peakTag = if (m.isPeakSoon) " (Pico!)" else ""
        return SkyEventItem(
            id = m.id,
            kind = SkyEventKind.METEOR_SHOWER,
            title = "☄ ${m.namePt}$peakTag",
            subtitle = "${m.visibility.summaryPt} • ~${m.effectiveRatePerHour}/h estimados",
            startMs = m.bestMs - 60L * 60_000L,
            peakMs = m.bestMs,
            endMs = m.bestMs + 2L * 3600_000L,
            azimuthDeg = m.radiantAzDeg,
            elevationDeg = m.radiantAltDeg,
            magnitude = 2.0,
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            visibility = m.visibility,
            trajectory = m.trajectory,
            details = listOf(
                "Janela ativa" to m.activeWindowLabel,
                "Taxa ideal (ZHR)" to "${m.zhr} meteoros/hora",
                "Taxa estimada local" to "~${m.effectiveRatePerHour} meteoros/hora",
                "Melhor horário" to "${fmt(m.bestMs)} • Radiante em $sigla ($dirName), ${m.radiantAltDeg.roundToInt()}°",
                "Interferência da Lua" to m.moonInterferenceLabel,
                "Instrumento" to "Olho nu (melhor campo amplo — sem telescópio!)",
                "Critério da nota" to m.visibility.breakdownPt,
            ),
            canRemind = true,
            isWatched = m.id in cfg.watchedEventIds,
        )
    }

    internal fun asteroidToEvent(
        neo: NearEarthAsteroid,
        zoneId: ZoneId,
    ): SkyEventItem {
        val dtStr = Instant.ofEpochMilli(neo.closeApproachMs).atZone(zoneId)
            .format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
        val diamStr = "${neo.diameterMinM.roundToInt()}–${neo.diameterMaxM.roundToInt()} m"
        val distStr = "${"%.1f".format(neo.missDistanceLunar)} dist. lunares (${"%,.0f".format(neo.missDistanceKm)} km)"
        return SkyEventItem(
            id = neo.id,
            kind = SkyEventKind.ASTEROID,
            title = "🪨 ${neo.name}",
            subtitle = "${neo.honestyNotePt} • $distStr",
            startMs = neo.closeApproachMs,
            peakMs = neo.closeApproachMs,
            endMs = neo.closeApproachMs,
            magnitude = neo.estimatedVisualMag,
            recommendedInstrument = neo.recommendedInstrument,
            visibility = null,
            details = listOf(
                "Maior aproximação" to dtStr,
                "Distância da Terra" to distStr,
                "Tamanho estimado" to diamStr,
                "Velocidade relativa" to "${"%.1f".format(neo.velocityKms)} km/s",
                "Magnitude absoluta (H)" to "${"%.1f".format(neo.absoluteMagH)}",
                "Brilho estimado" to "mag ~${"%.1f".format(neo.estimatedVisualMag)}",
                "Observação honesta" to neo.honestyNotePt,
                "Fonte" to "NASA NeoWs (pública)",
            ),
            canRemind = false,
            isWatched = false,
            isInfoOnly = neo.recommendedInstrument == RecommendedInstrument.INFO_ONLY,
        )
    }

    private fun buildTonightTimeline(
        nowMs: Long,
        zoneId: ZoneId,
        sun: SunTwilightInfo,
        moon: MoonInfo,
        planets: List<PlanetInfo>,
        satPasses: List<SatellitePass>,
        meteorShowers: List<MeteorShowerEvent>,
        weather: SkyWeatherForecast,
        cfg: SkyConfig,
    ): List<SkyEventItem> {
        val list = mutableListOf<SkyEventItem>()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val dayKey = today.toString()
        val nightEndMs = (sun.nextSunriseMs ?: (nowMs + 16L * 3600_000L)) + 60L * 60_000L

        fun fmtTime(ms: Long?): String =
            if (ms == null) "--:--" else Instant.ofEpochMilli(ms).atZone(zoneId).format(hmFmt)

        // 1) Sunset & Golden/Blue Hour
        sun.sunsetMs?.let { ss ->
            val w = weather.atEpochMs(ss)
            val cloudStr = w?.let { "${it.cloudCoverPct}% nuvens" } ?: "nuvens indisponíveis"
            list.add(
                SkyEventItem(
                    id = "sunset_$dayKey",
                    kind = SkyEventKind.SUNSET,
                    title = "Pôr do Sol",
                    subtitle = "Hora dourada ${fmtTime(sun.goldenHourStartMs)}–${fmtTime(ss)} • $cloudStr",
                    startMs = sun.goldenHourStartMs ?: ss,
                    peakMs = ss,
                    endMs = sun.civilDuskMs ?: (ss + 25L * 60_000L),
                    azimuthDeg = SkyEphemeris.sunHorizontal(ss, currentLat, currentLon).azimuthDeg,
                    elevationDeg = 0.0,
                    recommendedInstrument = RecommendedInstrument.NAKED_EYE,
                    visibility = null,
                    details = listOf(
                        "Pôr do Sol" to fmtTime(ss),
                        "Hora Dourada" to "${fmtTime(sun.goldenHourStartMs)} – ${fmtTime(sun.goldenHourEndMs)}",
                        "Hora Azul" to "${fmtTime(sun.blueHourStartMs)} – ${fmtTime(sun.blueHourEndMs)}",
                        "Crepúsculo Civil" to fmtTime(sun.civilDuskMs),
                        "Crepúsculo Náutico" to fmtTime(sun.nauticalDuskMs),
                        "Noite Astronômica" to "${fmtTime(sun.astroDuskMs)} – ${fmtTime(sun.astroDawnMs)}",
                        "Nascer do Sol (amanhã)" to fmtTime(sun.nextSunriseMs),
                        "Nuvens no pôr do sol" to cloudStr,
                    ),
                    canRemind = false,
                )
            )
        }

        // 2) Astronomical night start
        sun.astroDuskMs?.let { ad ->
            val w = weather.atEpochMs(ad)
            val cloudStr = w?.let { "${it.cloudCoverPct}% nuvens" } ?: "sem dados de nuvens"
            list.add(
                SkyEventItem(
                    id = "astro_dusk_$dayKey",
                    kind = SkyEventKind.TWILIGHT,
                    title = "Início da Noite Astronômica",
                    subtitle = "Céu totalmente escuro (Sol -18°) • $cloudStr",
                    startMs = sun.nauticalDuskMs ?: ad,
                    peakMs = ad,
                    endMs = sun.astroDawnMs ?: (ad + 6L * 3600_000L),
                    recommendedInstrument = RecommendedInstrument.NAKED_EYE,
                    details = listOf(
                        "Crepúsculo Civil (-6°)" to fmtTime(sun.civilDuskMs),
                        "Crepúsculo Náutico (-12°)" to fmtTime(sun.nauticalDuskMs),
                        "Crepúsculo Astronômico (-18°)" to fmtTime(ad),
                        "Fim da Noite Escura" to fmtTime(sun.astroDawnMs),
                        "Nuvens previstas" to cloudStr,
                    ),
                    canRemind = false,
                )
            )
        }

        // 3) Moon tonight
        val moonEventId = "moon_$dayKey"
        val moonPeak = moon.bestMs ?: moon.riseMs ?: nowMs
        val moonTitle = if (moon.isSupermoon) "${moon.phaseNamePt} (Superlua!)" else moon.phaseNamePt
        list.add(
            SkyEventItem(
                id = moonEventId,
                kind = SkyEventKind.MOON,
                title = "$moonTitle (${moon.illuminationPct}%)",
                subtitle = moon.visibility?.summaryPt ?: "Iluminação ${moon.illuminationPct}%",
                startMs = moon.riseMs ?: moonPeak,
                peakMs = moonPeak,
                endMs = moon.setMs ?: (moonPeak + 3600_000L),
                azimuthDeg = moon.azimuthDeg,
                elevationDeg = moon.maxAltDeg,
                recommendedInstrument = RecommendedInstrument.NAKED_EYE,
                visibility = moon.visibility,
                trajectory = moon.trajectory,
                details = listOf(
                    "Fase" to "${moon.phaseNamePt} (${moon.illuminationPct}%)",
                    "Idade lunar" to "${"%.1f".format(moon.ageDays)} dias",
                    "Distância" to "${"%,.0f".format(moon.distanceKm)} km" + if (moon.isSupermoon) " (Perigeu/Superlua)" else "",
                    "Agora no céu" to "${moon.compassSigla} (${moon.compassName}) • ${moon.altitudeDeg.roundToInt()}°",
                    "Nascer / Pôr" to "${fmtTime(moon.riseMs)} / ${fmtTime(moon.setMs)}",
                    "Altura máxima" to "${moon.maxAltDeg.roundToInt()}° às ${fmtTime(moon.bestMs)}",
                    "Instrumento" to "Olho nu (excelente com binóculo para crateras)",
                ),
                canRemind = true,
                isWatched = moonEventId in cfg.watchedEventIds,
            )
        )

        // 4) Active meteor showers tonight
        meteorShowers
            .filter { Instant.ofEpochMilli(it.bestMs).atZone(zoneId).toLocalDate() == today || it.isPeakSoon }
            .take(2)
            .forEach { m ->
                list.add(meteorShowerToEvent(m, zoneId, cfg))
            }

        // 5) Tonight's visible satellite & ISS passes
        satPasses
            .filter { it.losMs >= nowMs && it.aosMs <= nightEndMs }
            .filter { it.recommendedInstrument.isSatisfiedBy(cfg.instrument) || it.category in setOf("ISS", "TIANGONG", "HUBBLE", "STARLINK") }
            .take(10)
            .forEach { pass ->
                list.add(satellitePassToEvent(pass, zoneId, cfg))
            }

        // 6) Planets ordered by visibility score
        planets.forEach { p ->
            val showPlanet = p.recommendedInstrument.isSatisfiedBy(cfg.instrument) || p.visibility.score >= 3.0
            if (!showPlanet) return@forEach

            val eventId = "planet_${p.id}_$dayKey"
            val peak = p.bestPeakMs ?: nowMs
            val windowStr = if (p.bestWindowStartMs != null && p.bestWindowEndMs != null) {
                "${fmtTime(p.bestWindowStartMs)}–${fmtTime(p.bestWindowEndMs)}"
            } else {
                "Sem janela favorável hoje"
            }
            val (peakSigla, peakDir) = GeoMath.compassDir(p.bestPeakAzDeg)

            list.add(
                SkyEventItem(
                    id = eventId,
                    kind = SkyEventKind.PLANET,
                    title = "${p.symbol} ${p.namePt}",
                    subtitle = p.visibility.summaryPt,
                    startMs = p.bestWindowStartMs ?: peak,
                    peakMs = peak,
                    endMs = p.bestWindowEndMs ?: (peak + 3600_000L),
                    azimuthDeg = p.bestPeakAzDeg,
                    elevationDeg = p.bestPeakAltDeg,
                    magnitude = p.magnitude,
                    recommendedInstrument = p.recommendedInstrument,
                    visibility = p.visibility,
                    trajectory = p.trajectory,
                    details = listOf(
                        "Melhor janela" to windowStr,
                        "Pico" to "${fmtTime(peak)} • $peakSigla ($peakDir) • ${p.bestPeakAltDeg.roundToInt()}°",
                        "Agora" to "${p.compassSigla} (${p.compassName}) • ${p.currentAltDeg.roundToInt()}°",
                        "Brilho (magnitude)" to "${"%.1f".format(p.magnitude)}",
                        "Distância da Terra" to "${"%.2f".format(p.distanceAu)} UA",
                        "Elongação solar" to "${p.elongationDeg.roundToInt()}°",
                        "Nascer / Pôr" to "${fmtTime(p.riseMs)} / ${fmtTime(p.setMs)}",
                        "Instrumento recomendado" to p.recommendedInstrument.label,
                        "Critério da nota" to p.visibility.breakdownPt,
                    ),
                    canRemind = p.bestPeakMs != null && p.visibility.score >= 2.0,
                    isWatched = eventId in cfg.watchedEventIds,
                )
            )
        }

        val milestones = list.filter { it.kind == SkyEventKind.SUNSET || it.kind == SkyEventKind.TWILIGHT }
            .sortedBy { it.peakMs }
        val observable = list.filter { it.kind != SkyEventKind.SUNSET && it.kind != SkyEventKind.TWILIGHT }
            .sortedWith(
                compareByDescending<SkyEventItem> { it.visibility?.score ?: -1.0 }
                    .thenBy { it.peakMs }
            )
        return milestones + observable
    }

    private fun buildSevenDayAgenda(
        nowMs: Long,
        lat: Double,
        lon: Double,
        zoneId: ZoneId,
        planets: List<PlanetInfo>,
        satPasses: List<SatellitePass>,
        meteorShowers: List<MeteorShowerEvent>,
        asteroids: List<NearEarthAsteroid>,
        weather: SkyWeatherForecast,
        cfg: SkyConfig,
    ): List<SkyDayAgenda> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val days = mutableListOf<SkyDayAgenda>()

        for (offset in 0 until 7) {
            val date = today.plusDays(offset.toLong())
            val dateKey = date.toString()
            val eveningMs = date.atTime(21, 0).atZone(zoneId).toInstant().toEpochMilli()
            val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val dayEndMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val dayTitle = when (offset) {
                0 -> "Hoje • ${date.format(dayFmt).replaceFirstChar { it.uppercase() }}"
                1 -> "Amanhã • ${date.format(dayFmt).replaceFirstChar { it.uppercase() }}"
                else -> date.format(dayFmt).replaceFirstChar { it.uppercase() }
            }

            val (mEph, mHor) = SkyEphemeris.moonHorizontal(eveningMs, lat, lon)
            val eveningCloud = weather.atEpochMs(eveningMs)?.cloudCoverPct
            val dayEvents = mutableListOf<SkyEventItem>()

            // Notable Moon milestone (Supermoon, Full Moon, New Moon)
            if (mEph.isSupermoon || mEph.phaseNamePt == "Lua Cheia" || mEph.phaseNamePt == "Lua Nova") {
                val id = "agenda_moon_$dateKey"
                val title = when {
                    mEph.isSupermoon -> "🌕 Superlua (${mEph.illuminationPct}%)"
                    mEph.phaseNamePt == "Lua Cheia" -> "🌕 Lua Cheia (${mEph.illuminationPct}%)"
                    else -> "🌑 Lua Nova — melhor céu escuro!"
                }
                val vis = if (mEph.phaseNamePt != "Lua Nova") {
                    VisibilityScorer.score(
                        objectName = title,
                        eventMs = eveningMs,
                        zoneId = zoneId,
                        sunAltDeg = -18.0,
                        objectAltDeg = max(25.0, mHor.altitudeDeg),
                        objectAzDeg = mHor.azimuthDeg,
                        magnitude = -12.5,
                        instrument = cfg.instrument,
                        moonIllumPct = mEph.illuminationPct,
                        moonAltDeg = mHor.altitudeDeg,
                        moonAngularSepDeg = 0.0,
                        cloudCoverPct = eveningCloud,
                        isMoonSelf = true,
                    )
                } else null
                dayEvents.add(
                    SkyEventItem(
                        id = id,
                        kind = SkyEventKind.MOON,
                        title = title,
                        subtitle = if (mEph.phaseNamePt == "Lua Nova") {
                            "Sem luar atrapalhando — ideal para meteoros, estrelas e planetas"
                        } else {
                            vis?.summaryPt ?: "Distância ${"%,.0f".format(mEph.distanceKm)} km"
                        },
                        startMs = eveningMs,
                        peakMs = eveningMs,
                        endMs = eveningMs + 3600_000L,
                        azimuthDeg = mHor.azimuthDeg,
                        elevationDeg = max(15.0, mHor.altitudeDeg),
                        recommendedInstrument = RecommendedInstrument.NAKED_EYE,
                        visibility = vis,
                        details = listOf(
                            "Fase" to "${mEph.phaseNamePt} (${mEph.illuminationPct}%)",
                            "Distância" to "${"%,.0f".format(mEph.distanceKm)} km",
                            "Nuvens previstas (21h)" to (eveningCloud?.let { "$it%" } ?: "sem previsão"),
                        ),
                        canRemind = true,
                        isWatched = id in cfg.watchedEventIds,
                    )
                )
            }

            // Best satellite passes for this day (prioritize ISS, Tiangong, Hubble, Starlink, high score)
            satPasses
                .filter { it.tcaMs in dayStartMs until dayEndMs }
                .sortedWith(
                    compareByDescending<SatellitePass> { it.category in setOf("ISS", "TIANGONG", "HUBBLE", "STARLINK") }
                        .thenByDescending { it.visibility.score }
                )
                .take(4)
                .forEach { pass ->
                    dayEvents.add(satellitePassToEvent(pass, zoneId, cfg))
                }

            // Meteor showers peaking or best on this day
            meteorShowers
                .filter { Instant.ofEpochMilli(it.bestMs).atZone(zoneId).toLocalDate() == date }
                .forEach { m -> dayEvents.add(meteorShowerToEvent(m, zoneId, cfg)) }

            // Best planet highlight for that evening (re-scored with that day's forecasted clouds!)
            val topPlanet = planets.firstOrNull {
                it.recommendedInstrument.isSatisfiedBy(cfg.instrument) && it.bestPeakAltDeg >= 15.0
            }
            if (topPlanet != null) {
                val pVis = VisibilityScorer.score(
                    objectName = topPlanet.namePt,
                    eventMs = eveningMs,
                    zoneId = zoneId,
                    sunAltDeg = -18.0,
                    objectAltDeg = topPlanet.bestPeakAltDeg,
                    objectAzDeg = topPlanet.bestPeakAzDeg,
                    magnitude = topPlanet.magnitude,
                    instrument = cfg.instrument,
                    moonIllumPct = mEph.illuminationPct,
                    moonAltDeg = mHor.altitudeDeg,
                    moonAngularSepDeg = 60.0,
                    cloudCoverPct = eveningCloud,
                    precipProbPct = weather.atEpochMs(eveningMs)?.precipProbPct,
                )
                val pid = "agenda_planet_${topPlanet.id}_$dateKey"
                dayEvents.add(
                    SkyEventItem(
                        id = pid,
                        kind = SkyEventKind.PLANET,
                        title = "${topPlanet.symbol} Destaque: ${topPlanet.namePt}",
                        subtitle = pVis.summaryPt,
                        startMs = eveningMs,
                        peakMs = eveningMs,
                        endMs = eveningMs + 2L * 3600_000L,
                        azimuthDeg = topPlanet.bestPeakAzDeg,
                        elevationDeg = topPlanet.bestPeakAltDeg,
                        magnitude = topPlanet.magnitude,
                        recommendedInstrument = topPlanet.recommendedInstrument,
                        visibility = pVis,
                        trajectory = if (offset == 0) topPlanet.trajectory else emptyList(),
                        details = listOf(
                            "Brilho" to "mag ${"%.1f".format(topPlanet.magnitude)}",
                            "Altura esperada" to "${topPlanet.bestPeakAltDeg.roundToInt()}°",
                            "Nuvens previstas (21h)" to (eveningCloud?.let { "$it%" } ?: "sem dados"),
                        ),
                        canRemind = true,
                        isWatched = pid in cfg.watchedEventIds,
                    )
                )
            }

            // Close-approach asteroids on this day (top 2 closest, honestly marked!)
            asteroids
                .filter { Instant.ofEpochMilli(it.closeApproachMs).atZone(zoneId).toLocalDate() == date }
                .take(2)
                .forEach { neo ->
                    dayEvents.add(asteroidToEvent(neo, zoneId))
                }

            days.add(
                SkyDayAgenda(
                    dateKey = dateKey,
                    dayTitlePt = dayTitle,
                    moonPhasePt = mEph.phaseNamePt,
                    moonIllumPct = mEph.illuminationPct,
                    eveningCloudPct = eveningCloud,
                    events = dayEvents.sortedWith(
                        compareBy<SkyEventItem> { it.isInfoOnly }
                            .thenByDescending { it.visibility?.score ?: -1.0 }
                            .thenBy { it.peakMs }
                    ),
                )
            )
        }

        return days
    }

    fun stop() {
        periodicJob?.cancel()
        weatherJob?.cancel()
        tleJob?.cancel()
        neoJob?.cancel()
        computeJob?.cancel()
        scope.cancel()
    }
}
