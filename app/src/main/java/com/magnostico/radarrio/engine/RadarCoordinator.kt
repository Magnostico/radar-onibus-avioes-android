package com.magnostico.radarrio.engine

import android.content.Context
import com.magnostico.radarrio.alerts.RadarAlertManager
import com.magnostico.radarrio.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val corridor = CorridorMap().apply {
        try {
            val json = appContext.assets.open("rotas_371.json").bufferedReader().use { it.readText() }
            loadFromJson(json)
        } catch (_: Exception) {}
    }

    @Volatile private var currentConfig: RadarConfig = store.loadConfig()
    @Volatile private var testBusUntilMs: Long = 0L
    @Volatile private var testFlightUntilMs: Long = 0L
    @Volatile private var forceBusPoll = false
    @Volatile private var forceFlightPoll = false

    private val busEngine = BusRadarEngine(httpClient, store, corridor) { currentConfig }
    private val flightEngine = FlightRadarEngine(httpClient, store) { currentConfig }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running = false

    private val _snapshot = MutableStateFlow(RadarSnapshot(config = currentConfig))
    val snapshot: StateFlow<RadarSnapshot> = _snapshot.asStateFlow()

    init {
        corridor.setHome(currentConfig.homeLat, currentConfig.homeLon)
        _snapshot.value = _snapshot.value.copy(corridor = corridor.exportForMap())
    }

    fun start() {
        if (running) return
        running = true

        // 1) Bus GTFS-RT poll loop (ETag every ~3s)
        scope.launch(Dispatchers.IO) {
            busEngine.fetchOnce(force = true)
            recomputeAndEmit()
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
                recomputeAndEmit()
            }
        }

        // 2) ADS-B flight poll loop (adsb.lol 3.5s + OpenSky adaptive)
        scope.launch(Dispatchers.IO) {
            flightEngine.pollIfDue(force = true)
            recomputeAndEmit()
            while (isActive) {
                var slept = 0L
                while (slept < 1500L && !forceFlightPoll && isActive) {
                    delay(250L)
                    slept += 250L
                }
                val force = forceFlightPoll
                forceFlightPoll = false
                flightEngine.pollIfDue(force = force)
                recomputeAndEmit()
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
                recomputeAndEmit()
            }
        }
    }

    fun stop() {
        running = false
        scope.cancel()
        alertManager.release()
    }

    fun forceRefresh() {
        forceBusPoll = true
        forceFlightPoll = true
    }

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
        store.saveConfig(updated)

        val homeChanged = kotlin.math.abs(old.homeLat - updated.homeLat) > 1e-6 ||
            kotlin.math.abs(old.homeLon - updated.homeLon) > 1e-6
        val filterChanged = old.modal != updated.modal || old.filtroLinha != updated.filtroLinha

        if (homeChanged) {
            corridor.setHome(updated.homeLat, updated.homeLon)
        }
        if (homeChanged || filterChanged) {
            busEngine.resetMemory()
            forceBusPoll = true
            forceFlightPoll = true
        }
        recomputeAndEmit()
    }

    fun triggerTestBusAlert(seconds: Int = 5) {
        testFlightUntilMs = 0L
        testBusUntilMs = System.currentTimeMillis() + seconds * 1000L
        recomputeAndEmit()
    }

    fun triggerTestFlightAlert(seconds: Int = 5) {
        testBusUntilMs = 0L
        testFlightUntilMs = System.currentTimeMillis() + seconds * 1000L
        recomputeAndEmit()
    }

    fun resetBusCounter() {
        busEngine.resetCounter()
        recomputeAndEmit()
    }

    fun resetFlightCounter() {
        flightEngine.resetCounter()
        recomputeAndEmit()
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

        _snapshot.value = RadarSnapshot(
            config = cfg,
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
            corridor = corridor.exportForMap(),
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
