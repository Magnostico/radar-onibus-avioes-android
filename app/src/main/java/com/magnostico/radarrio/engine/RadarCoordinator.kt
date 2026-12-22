package com.magnostico.radarrio.engine

import android.content.Context
import com.magnostico.radarrio.alerts.RadarAlertManager
import com.magnostico.radarrio.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class RadarCoordinator(context: Context) {
    private val appContext = context.applicationContext
    private val store = ConfigStore(appContext)
    private val alertManager = RadarAlertManager(appContext)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val corridor = CorridorMap()

    @Volatile private var currentConfig: RadarConfig = store.loadConfig()
    @Volatile private var cachedCorridorData: CorridorMapData = CorridorMapData()
    @Volatile private var testBusUntilMs: Long = 0L
    @Volatile private var testFlightUntilMs: Long = 0L
    @Volatile private var forceBusPoll = false
    @Volatile private var forceFlightPoll = false

    private val busEngine = BusRadarEngine(httpClient, store, corridor) { currentConfig }
    private val flightEngine = FlightRadarEngine(httpClient, store) { currentConfig }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running = false

    // Single conflated recompute signal so recomputeAndEmit NEVER runs on Main thread or concurrently
    private val recomputeSignal = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val configSaveSignal = MutableSharedFlow<RadarConfig>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val _snapshot = MutableStateFlow(RadarSnapshot(config = currentConfig))
    val snapshot: StateFlow<RadarSnapshot> = _snapshot.asStateFlow()

    fun start() {
        if (running) return
        running = true

        val corridorReady = CompletableDeferred<Unit>()

        // 0) Load corridor asset off the main thread
        scope.launch(Dispatchers.IO) {
            try {
                val json = appContext.assets.open("rotas_371.json").bufferedReader().use { it.readText() }
                corridor.loadFromJson(json)
                val cfg = currentConfig
                corridor.setHome(cfg.homeLat, cfg.homeLon)
                cachedCorridorData = corridor.exportForMap()
                requestRecompute()
            } catch (_: Exception) {
            } finally {
                corridorReady.complete(Unit)
            }
        }

        // 0b) Debounced background persistence for config changes (never blocks UI thread)
        scope.launch(Dispatchers.IO) {
            configSaveSignal.collect { cfgToSave ->
                store.saveConfig(cfgToSave)
            }
        }

        // 0c) Single serialized recompute consumer (eliminates all lock contention & out-of-order emissions)
        scope.launch(Dispatchers.Default) {
            recomputeSignal.collect {
                recomputeAndEmit()
            }
        }

        // 1) Bus GTFS-RT poll loop (ETag every ~3s)
        scope.launch(Dispatchers.IO) {
            corridorReady.await()
            busEngine.fetchOnce(force = true)
            requestRecompute()
            while (isActive) {
                val intervalMs = (currentConfig.intervaloPollS.coerceAtLeast(2) * 1000L)
                var slept = 0L
                while (slept < intervalMs && !forceBusPoll && isActive) {
                    delay(250L)
                    slept += 250L
                }
                val force = forceBusPoll
                forceBusPoll = false
                busEngine.fetchOnce(force = force)
                requestRecompute()
            }
        }

        // 2) ADS-B flight poll loop (adsb.lol 3.5s + OpenSky adaptive)
        scope.launch(Dispatchers.IO) {
            flightEngine.pollIfDue(force = true)
            requestRecompute()
            while (isActive) {
                var slept = 0L
                while (slept < 1500L && !forceFlightPoll && isActive) {
                    delay(250L)
                    slept += 250L
                }
                val force = forceFlightPoll
                forceFlightPoll = false
                flightEngine.pollIfDue(force = force)
                requestRecompute()
            }
        }

        // 3) Async aircraft & route enrichment loop (adsbdb.com)
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                flightEngine.processOneEnrichStep()
                delay(300L)
            }
        }

        // 4) High-precision 1 Hz prediction + OLED HUD + alert loop
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(1000L)
                requestRecompute()
            }
        }
    }

    fun stop() {
        running = false
        scope.cancel()
        alertManager.release()
    }

    private fun requestRecompute() {
        recomputeSignal.tryEmit(Unit)
    }

    fun forceRefresh() {
        forceBusPoll = true
        forceFlightPoll = true
    }

    /**
     * 100% non-blocking on Main Thread:
     * Immediately updates UI config state so tab/mode switches and sliders react in 0 ms,
     * and dispatches persistence, corridor projection, and engine recomputation asynchronously.
     */
    fun updateConfig(transform: (RadarConfig) -> RadarConfig) {
        val old = currentConfig
        val updatedRaw = transform(old)
        val clampedAlert = updatedRaw.alertaMetros.coerceIn(100, 2000)
        val updated = updatedRaw.copy(
            alertaMetros = clampedAlert,
            urgenteMetros = (clampedAlert * 0.42).roundToInt().coerceIn(60, 300),
            passagemMetros = clampedAlert.coerceIn(100, 280),
            compensacaoLag = updatedRaw.compensacaoLag.coerceIn(0, 130),
            alertaAviaoM = updatedRaw.alertaAviaoM.coerceIn(1000, 50000),
            altMaxAlertaM = updatedRaw.altMaxAlertaM.coerceIn(500, 15000),
        )
        currentConfig = updated

        // Instant zero-lock UI update
        _snapshot.update { it.copy(config = updated) }
        configSaveSignal.tryEmit(updated)

        val homeChanged = kotlin.math.abs(old.homeLat - updated.homeLat) > 1e-6 ||
            kotlin.math.abs(old.homeLon - updated.homeLon) > 1e-6
        val filterChanged = old.modal != updated.modal || old.filtroLinha != updated.filtroLinha

        if (homeChanged || filterChanged) {
            scope.launch(Dispatchers.Default) {
                if (homeChanged) {
                    corridor.setHome(updated.homeLat, updated.homeLon)
                    cachedCorridorData = corridor.exportForMap()
                }
                busEngine.resetMemory()
                forceBusPoll = true
                forceFlightPoll = true
                requestRecompute()
            }
        } else {
            requestRecompute()
        }
    }

    fun triggerTestBusAlert(seconds: Int = 5) {
        testFlightUntilMs = 0L
        testBusUntilMs = System.currentTimeMillis() + seconds * 1000L
        requestRecompute()
    }

    fun triggerTestFlightAlert(seconds: Int = 5) {
        testBusUntilMs = 0L
        testFlightUntilMs = System.currentTimeMillis() + seconds * 1000L
        requestRecompute()
    }

    fun resetBusCounter() {
        scope.launch(Dispatchers.IO) {
            busEngine.resetCounter()
            requestRecompute()
        }
    }

    fun resetFlightCounter() {
        scope.launch(Dispatchers.IO) {
            flightEngine.resetCounter()
            requestRecompute()
        }
    }

    private fun recomputeAndEmit() {
        val cfg = currentConfig
        val buses = busEngine.recompute1Hz()
        val flights = flightEngine.recompute1Hz()
        val (busPassed, busHist) = busEngine.getPassStats()
        val (flightPassed, flightHist) = flightEngine.getPassStats()

        val nowMs = System.currentTimeMillis()
        val nowS = nowMs / 1000.0
        val oled = buildOledPreview(cfg, buses, flights, busPassed, flightPassed, nowMs, nowS)

        if (oled.alertLevel > 0) {
            alertManager.onAlertTick(oled.alertLevel, cfg.vibrarAlertas)
        }

        // Read freshest config in case the user changed a toggle/mode while engines were computing
        val latestCfg = currentConfig
        _snapshot.value = RadarSnapshot(
            config = latestCfg,
            busStatus = busEngine.lastStatus,
            flightStatus = flightEngine.lastStatus,
            buses = buses,
            dir0Best = busEngine.dir0Best,
            dir1Best = busEngine.dir1Best,
            flights = flights,
            closestFlight = flights.firstOrNull(),
            busPassedToday = busPassed,
            busHistory = busHist,
            flightPassedToday = flightPassed,
            flightHistory = flightHist,
            oled = oled,
            corridor = cachedCorridorData,
            isTestActive = nowMs < testBusUntilMs || nowMs < testFlightUntilMs,
        )
    }

    private fun buildOledPreview(
        cfg: RadarConfig,
        buses: List<BusVehicle>,
        flights: List<FlightItem>,
        busPassed: Int,
        flightPassed: Int,
        nowMs: Long,
        nowS: Double,
    ): OledPreview {
        val silenciar = cfg.silenciarAlertas
        val linhaLabel = cfg.filtroLinha.ifBlank { "TODOS" }

        if (nowMs < testFlightUntilMs) {
            val al = if (silenciar) 5 else 4
            return OledPreview(
                modo = "AVIAO",
                headerLeft = "✈ TESTE (A320)",
                headerRight = "V:$flightPassed",
                mainDist = "1.85 km",
                statusLeft = "ALT 820m • 340km/h",
                statusRight = "NE 24°",
                bottomLeft = "GRU>GIG",
                bottomRight = "TESTE SONAR",
                alertLevel = al,
            )
        }
        if (nowMs < testBusUntilMs) {
            val al = if (silenciar) 3 else 2
            return OledPreview(
                modo = "ONIBUS",
                headerLeft = "⚠ ALERTA $linhaLabel >CTR",
                headerRight = "P:$busPassed",
                mainDist = "120 m",
                statusLeft = "TESTE URGENTE",
                statusRight = "35 km/h",
                bottomLeft = "Pref: TESTE",
                bottomRight = "Bus:${buses.size}",
                alertLevel = al,
            )
        }

        val filtrados = buses.filter { it.sentidoPermitido }
        val busAlert = filtrados.filter { it.emAlerta }
        val busAprox = filtrados.filter { !it.recemPassou && it.tendenciaCode == "APROX" }
        val avAlert = flights.filter { it.emAlerta }
        val avProx = flights.firstOrNull()

        val passouFoco = if (busEngine.lastPassFocusVid != null && (nowS - busEngine.lastPassFocusTs) <= 75.0) {
            filtrados.firstOrNull { it.id == busEngine.lastPassFocusVid && it.distM <= 850.0 }
        } else null

        val showPlane = when (cfg.modoOled) {
            OledMode.SO_AVIOES -> true
            OledMode.SO_ONIBUS -> false
            OledMode.MISTO -> when {
                busAlert.isNotEmpty() -> false
                avAlert.isNotEmpty() -> true
                passouFoco != null -> false
                avProx != null && avProx.distM <= kotlin.math.max(80000.0, cfg.alertaAviaoM * 2.0) -> (nowS.toLong() % 13L) >= 8L
                else -> false
            }
        }

        if (showPlane) {
            val alvo = avAlert.firstOrNull() ?: avProx
            if (alvo == null) {
                return OledPreview(
                    modo = "AVIAO",
                    headerLeft = "✈ CÉU DO RIO",
                    headerRight = "V:$flightPassed",
                    mainDist = "---",
                    statusLeft = "BUSCANDO ADS-B",
                    statusRight = "0 voos",
                    bottomLeft = "GIG / SDU",
                    bottomRight = "Raio 180km",
                    alertLevel = 0,
                )
            }
            val al = if (alvo.emAlerta) {
                if (silenciar || !cfg.apitarAviao) 5 else 4
            } else 0
            val hdr = if (alvo.emAlerta) "✈ SOBREVOANDO ${alvo.callsign}" else "✈ ${alvo.callsign} (${alvo.icaoType})"
            return OledPreview(
                modo = "AVIAO",
                headerLeft = hdr,
                headerRight = "V:$flightPassed",
                mainDist = GeoMath.formatDist(alvo.distM),
                statusLeft = "ALT ${alvo.altM}m • ${alvo.velKmh}km/h",
                statusRight = "${alvo.dirSigla} ${alvo.elevDeg}°",
                bottomLeft = alvo.rotaCurta,
                bottomRight = alvo.airline.take(14),
                alertLevel = al,
            )
        }

        if (filtrados.isEmpty()) {
            return OledPreview(
                modo = "ONIBUS",
                headerLeft = "LINHA $linhaLabel",
                headerRight = "P:$busPassed",
                mainDist = "---",
                statusLeft = "AGUARDANDO GPS",
                statusRight = "0 km/h",
                bottomLeft = "---",
                bottomRight = "Bus:${buses.size}",
                alertLevel = 0,
            )
        }

        val alvo: BusVehicle
        val statusLabel: String
        val alertLvl: Int
        when {
            busAlert.isNotEmpty() -> {
                alvo = busAlert.first()
                alertLvl = if (silenciar) 3 else if (alvo.urgente) 2 else 1
                statusLabel = if (alvo.urgente) "CHEGANDO AGORA!" else "PERTO (ETA ${alvo.etaMin}m)"
            }
            passouFoco != null -> {
                alvo = passouFoco
                alertLvl = 0
                statusLabel = "PASSOU NO PONTO"
            }
            busAprox.isNotEmpty() -> {
                alvo = busAprox.first()
                alertLvl = 0
                statusLabel = "APROX • ETA ${alvo.etaMin} min"
            }
            else -> {
                alvo = filtrados.first()
                alertLvl = 0
                statusLabel = alvo.tendencia.uppercase()
            }
        }

        val hdr = if (alertLvl in 1..3) {
            "⚠ ALERTA ${alvo.linha} ${alvo.sentidoOled}"
        } else {
            "LINHA ${alvo.linha} ${alvo.sentidoOled}"
        }
        return OledPreview(
            modo = "ONIBUS",
            headerLeft = hdr.trim(),
            headerRight = "P:$busPassed",
            mainDist = GeoMath.formatDist(alvo.distM, showPlus = alvo.recemPassou),
            statusLeft = statusLabel,
            statusRight = "${alvo.velKmh} km/h",
            bottomLeft = "Pref: ${alvo.prefixo}",
            bottomRight = "Bus:${buses.size}",
            alertLevel = alertLvl,
        )
    }
}
