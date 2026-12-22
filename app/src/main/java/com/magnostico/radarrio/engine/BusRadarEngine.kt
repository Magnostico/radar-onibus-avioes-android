package com.magnostico.radarrio.engine

import com.magnostico.radarrio.data.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

private data class DirMeta(
    val code: String,
    val nome: String,
    val curto: String,
    val oled: String,
)

private val DIR_META = mapOf(
    0 to DirMeta("VINDO_NS", "Vindo do NorteShopping (-> Centro)", "Vindo NS", ">CTR"),
    1 to DirMeta("INDO_NS", "Indo p/ NorteShopping (-> Praça Seca)", "Indo NS", ">NS"),
)

private data class VehicleMem(
    val id: String,
    var linha: String,
    var prefixo: String,
    var directionId: Int?,
    var rawLat: Double,
    var rawLon: Double,
    var snapLat: Double,
    var snapLon: Double,
    var bearing: Double?,
    var rawBearing: Double?,
    var vGpsMs: Double,
    var prevVGpsMs: Double,
    var vSmoothMs: Double,
    var vRealMs: Double?,
    var vTs: Long,
    var onCorridor: Boolean,
    var rawS: Double?,
    var rawSignedM: Double?,
    var prevRawSignedM: Double?,
    var perpM: Double,
    var rawHavM: Double,
    var minHavM: Double,
    var enteredZone: Boolean,
    var fallbackTrend: String,
    var lastCountedTs: Double,
    var passedRecentlyTs: Double,
    var lastSeenLocal: Double,
    // Anti-rubber-band continuous kinematic display state
    var dispS: Double? = null,
    var dispLat: Double = rawLat,
    var dispLon: Double = rawLon,
    var dispBearing: Double? = bearing,
    var lastStepLocal: Double = lastSeenLocal,
    var inAlertState: Boolean = false,
)

class BusRadarEngine(
    private val httpClient: OkHttpClient,
    private val store: ConfigStore,
    val corridor: CorridorMap,
    private val getConfig: () -> RadarConfig,
) {
    private val lock = Any()
    private val rioTz = TimeZone.getTimeZone("GMT-03:00")
    private val vehiclesMem = mutableMapOf<String, VehicleMem>()

    private var clockOffsetS: Double? = null
    private var lastEtag: String? = null
    private var lastFeedHdrTs: Long = 0L

    private var state: PersistedBusState = store.loadBusState(todayStrLocked())
    var lastStatus: BusFeedStatus = BusFeedStatus()
        private set
    var lastVehicles: List<BusVehicle> = emptyList()
        private set
    var dir0Best: BusVehicle? = null
        private set
    var dir1Best: BusVehicle? = null
        private set
    var lastPassFocusVid: String? = null
        private set
    var lastPassFocusTs: Double = 0.0
        private set

    private fun localNowS(): Double = System.currentTimeMillis() / 1000.0

    private fun serverNowS(): Double {
        val local = localNowS()
        val off = clockOffsetS ?: return local
        return local - off
    }

    private fun todayStrLocked(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = rioTz }
        return fmt.format(Date((serverNowS() * 1000.0).toLong()))
    }

    private fun formatTimeRio(epochSec: Double): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = rioTz }
        return fmt.format(Date((epochSec * 1000.0).toLong()))
    }

    private fun checkDayRolloverLocked() {
        val hoje = todayStrLocked()
        if (state.date != hoje) {
            state = PersistedBusState(hoje, 0, emptyList())
            store.saveBusState(state)
        }
    }

    fun resetMemory() {
        synchronized(lock) {
            vehiclesMem.clear()
            lastPassFocusVid = null
            lastEtag = null
        }
    }

    fun resetCounter() {
        val newState = synchronized(lock) {
            val fresh = PersistedBusState(todayStrLocked(), 0, emptyList())
            state = fresh
            lastPassFocusVid = null
            vehiclesMem.values.forEach {
                it.lastCountedTs = 0.0
                it.passedRecentlyTs = 0.0
            }
            fresh
        }
        store.saveBusState(newState)
    }

    fun getPassStats(): Pair<Int, List<BusPassEvent>> = synchronized(lock) {
        state.passedToday to state.history.take(30)
    }

    private fun registerPassLocked(vid: String, mem: VehicleMem, minDist: Double, nowLocal: Double) {
        checkDayRolloverLocked()
        val nextNum = state.passedToday + 1
        val horaStr = formatTimeRio(serverNowS())
        val sentCurto = mem.directionId?.let { DIR_META[it]?.curto } ?: "N/A"
        val ev = BusPassEvent(
            numero = nextNum,
            hora = horaStr,
            prefixo = mem.prefixo,
            linha = mem.linha,
            sentido = sentCurto,
            directionId = mem.directionId,
            minDistM = minDist.roundToInt(),
            velKmh = (mem.vGpsMs * 3.6).roundToInt(),
        )
        val newHist = (listOf(ev) + state.history).take(100)
        state = PersistedBusState(state.date, nextNum, newHist)
        store.saveBusState(state)
        lastPassFocusVid = vid
        lastPassFocusTs = nowLocal
    }

    private fun inferDirectionId(rawDid: Int?, lat: Double, lon: Double, bearing: Double?): Int? {
        if (rawDid == 0 || rawDid == 1) return rawDid
        if (!corridor.loaded || bearing == null) return null
        val p0 = corridor.project(0, lat, lon)
        val p1 = corridor.project(1, lat, lon)
        if (min(p0.perpM, p1.perpM) <= 120.0) {
            val a0 = GeoMath.angleDiff(bearing, p0.bearing)
            val a1 = GeoMath.angleDiff(bearing, p1.bearing)
            return if (a0 <= a1) 0 else 1
        }
        return null
    }

    private fun parseHttpDate(dateHeader: String?): Double? {
        if (dateHeader.isNullOrBlank()) return null
        return try {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            fmt.parse(dateHeader)?.time?.div(1000.0)
        } catch (_: Exception) {
            null
        }
    }

    fun fetchOnce(force: Boolean = false) {
        val cfg = getConfig()
        val modal = if (cfg.modal == "brt") "brt" else "onibus"
        val filtro = cfg.filtroLinha.trim().uppercase(Locale.US)
        val homeLat = cfg.homeLat
        val homeLon = cfg.homeLon
        val passagemM = cfg.passagemMetros.toDouble()
        val usaCorredor371 = (modal == "onibus" && filtro.contains("371") && corridor.loaded)

        val url = "https://dados.mobilidade.rio/gtfs/realtime/$modal/vehicle-positions"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "RadarRioAndroid/1.2")
        val etagSnap = synchronized(lock) { lastEtag }
        if (!force && !etagSnap.isNullOrBlank()) {
            reqBuilder.header("If-None-Match", etagSnap)
        }

        try {
            val tStart = localNowS()
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val tMid = 0.5 * (tStart + localNowS())
                parseHttpDate(resp.header("Date"))?.let { srvTs ->
                    val obs = tMid - srvTs
                    synchronized(lock) {
                        clockOffsetS = clockOffsetS?.let { 0.8 * it + 0.2 * obs } ?: obs
                    }
                }

                if (resp.code == 304) return
                if (!resp.isSuccessful) {
                    synchronized(lock) {
                        lastStatus = lastStatus.copy(ok = false, erro = "HTTP ${resp.code} (Prefeitura RJ)")
                    }
                    return
                }

                val newEtag = resp.header("ETag")
                val bodyBytes = resp.body?.bytes() ?: return
                val feed = GtfsRtDecoder.decode(bodyBytes)
                val hdrTs = feed.headerTimestamp

                synchronized(lock) {
                    if (!force && hdrTs > 0 && hdrTs == lastFeedHdrTs && newEtag == lastEtag) {
                        return
                    }
                    lastEtag = newEtag
                    if (hdrTs > 0) lastFeedHdrTs = hdrTs

                    val nowLocal = localNowS()
                    val srvNow = serverNowS()
                    checkDayRolloverLocked()
                    val seenIds = mutableSetOf<String>()

                    for (v in feed.vehicles) {
                        val lat = v.latitude
                        val lon = v.longitude
                        if (lat !in -23.2..-22.7 || lon !in -43.9..-43.0) continue

                        val linha = v.routeId.trim().ifEmpty { "Sem linha" }
                        if (filtro.isNotEmpty() && !linha.uppercase(Locale.US).contains(filtro)) continue

                        val vid = v.vehicleId.ifBlank { v.vehicleLabel.ifBlank { v.entityId } }
                        val prefixo = v.vehicleLabel.ifBlank { v.vehicleId.ifBlank { "Sem ID" } }.trim()
                        val vGpsMs = max(0.0, v.speedMs)
                        val bearing = v.bearing
                        val vTs = if (v.timestamp > 0) v.timestamp else srvNow.toLong()
                        val did = inferDirectionId(v.directionId, lat, lon, bearing)

                        seenIds.add(vid)
                        val existing = vehiclesMem[vid]

                        // Strict monotonic GPS guard: ignore stale/out-of-order delayed packets!
                        if (existing != null && vTs < existing.vTs) {
                            existing.lastSeenLocal = nowLocal
                            continue
                        }

                        // Reject impossible GPS teleport spikes (> 42 m/s = 151 km/h for a city bus)
                        if (existing != null && vTs > existing.vTs) {
                            val dtCheck = (vTs - existing.vTs).toDouble()
                            val jumpM = GeoMath.distMeters(existing.rawLat, existing.rawLon, lat, lon)
                            if (jumpM > 900.0 && (jumpM / dtCheck) > 42.0) {
                                existing.lastSeenLocal = nowLocal
                                continue
                            }
                        }

                        val havRaw = GeoMath.distMeters(homeLat, homeLon, lat, lon)

                        var onCorridor = false
                        var rawS: Double? = null
                        var rawSignedM: Double? = null
                        var snapLat = lat
                        var snapLon = lon
                        var roadBrg = bearing
                        var perpM = 9999.0

                        if (usaCorredor371 && (did == 0 || did == 1) && corridor.hasHomeOnCorridor(did)) {
                            val proj = corridor.project(did, lat, lon)
                            // Hysteresis on corridor lock: enter <= 90m, stay locked up to 135m
                            val maxPerp = if (existing?.onCorridor == true && existing.directionId == did) 135.0 else 90.0
                            val brgOk = (bearing == null || vGpsMs < 1.5 || GeoMath.angleDiff(bearing, proj.bearing) <= 95.0)
                            if (proj.perpM <= maxPerp && brgOk) {
                                onCorridor = true
                                rawS = proj.s
                                val hs = corridor.getHomeS(did) ?: 0.0
                                rawSignedM = proj.s - hs
                                snapLat = proj.plat
                                snapLon = proj.plon
                                roadBrg = proj.bearing
                                perpM = proj.perpM
                            }
                        }

                        if (existing == null) {
                            var fallbackTrend = if (vGpsMs < 0.8) "PARADO" else "ESTAVEL"
                            if (!onCorridor && bearing != null && vGpsMs >= 1.5) {
                                val brgHome = GeoMath.calcBearing(lat, lon, homeLat, homeLon)
                                val ang = GeoMath.angleDiff(bearing, brgHome)
                                if (ang <= 65.0) fallbackTrend = "APROX"
                                else if (ang >= 115.0) fallbackTrend = "AFAST"
                            }
                            vehiclesMem[vid] = VehicleMem(
                                id = vid,
                                linha = linha,
                                prefixo = prefixo,
                                directionId = did,
                                rawLat = lat,
                                rawLon = lon,
                                snapLat = snapLat,
                                snapLon = snapLon,
                                bearing = roadBrg,
                                rawBearing = bearing,
                                vGpsMs = vGpsMs,
                                prevVGpsMs = vGpsMs,
                                vSmoothMs = vGpsMs,
                                vRealMs = null,
                                vTs = vTs,
                                onCorridor = onCorridor,
                                rawS = rawS,
                                rawSignedM = rawSignedM,
                                prevRawSignedM = rawSignedM,
                                perpM = perpM,
                                rawHavM = havRaw,
                                minHavM = havRaw,
                                enteredZone = (rawSignedM != null && rawSignedM in -passagemM..30.0) ||
                                    (rawSignedM == null && havRaw <= passagemM),
                                fallbackTrend = fallbackTrend,
                                lastCountedTs = 0.0,
                                passedRecentlyTs = 0.0,
                                lastSeenLocal = nowLocal,
                                dispS = rawS,
                                dispLat = snapLat,
                                dispLon = snapLon,
                                dispBearing = roadBrg,
                                lastStepLocal = nowLocal,
                                inAlertState = false,
                            )
                        } else {
                            val mem = existing
                            val sameDir = (mem.directionId == did)
                            val dtGps = vTs - mem.vTs

                            // Smooth speed changes so stopping at a traffic light doesn't cause a sudden rubber-band collapse
                            if (dtGps > 0) {
                                mem.vSmoothMs = 0.45 * mem.vSmoothMs + 0.55 * vGpsMs
                            }

                            if (dtGps in 5..120) {
                                if (onCorridor && mem.onCorridor && sameDir && mem.rawS != null && rawS != null) {
                                    val ds = rawS - mem.rawS!!
                                    if (ds in -20.0..2500.0) {
                                        val vObs = (ds / dtGps).coerceIn(0.0, 22.0)
                                        mem.vRealMs = mem.vRealMs?.let { 0.45 * it + 0.55 * vObs } ?: vObs
                                    }
                                } else {
                                    val moved = GeoMath.distMeters(mem.rawLat, mem.rawLon, lat, lon)
                                    if (moved <= 2500.0) {
                                        val vObs = (moved / dtGps).coerceIn(0.0, 22.0)
                                        mem.vRealMs = mem.vRealMs?.let { 0.45 * it + 0.55 * vObs } ?: vObs
                                    }
                                }
                            }

                            val podeContar = (nowLocal - mem.lastCountedTs) > 600.0
                            if (podeContar) {
                                if (onCorridor && mem.onCorridor && sameDir && mem.rawSignedM != null && rawSignedM != null) {
                                    if (mem.rawSignedM!! < 40.0 && rawSignedM >= 10.0) {
                                        mem.vGpsMs = vGpsMs
                                        registerPassLocked(vid, mem, 0.0, nowLocal)
                                        mem.lastCountedTs = nowLocal
                                        mem.passedRecentlyTs = nowLocal
                                        mem.enteredZone = false
                                    }
                                } else if (!onCorridor) {
                                    val moved = GeoMath.distMeters(mem.rawLat, mem.rawLon, lat, lon)
                                    var crossed = false
                                    if (moved > 8.0) {
                                        val (segD, tProj) = GeoMath.distanceSegmentPoint(
                                            mem.rawLat, mem.rawLon, lat, lon, homeLat, homeLon
                                        )
                                        mem.minHavM = min(mem.minHavM, segD)
                                        if (tProj in 0.05..0.98 && segD <= min(passagemM, 160.0) && havRaw > segD + 15.0) {
                                            crossed = true
                                        }
                                        val diffD = havRaw - mem.rawHavM
                                        if (diffD < -10.0) mem.fallbackTrend = "APROX"
                                        else if (diffD > 10.0) mem.fallbackTrend = "AFAST"
                                    }
                                    if (havRaw <= passagemM) mem.enteredZone = true
                                    if (crossed || (mem.enteredZone && havRaw >= mem.minHavM + 35.0)) {
                                        mem.vGpsMs = vGpsMs
                                        registerPassLocked(vid, mem, mem.minHavM, nowLocal)
                                        mem.lastCountedTs = nowLocal
                                        mem.passedRecentlyTs = nowLocal
                                        mem.enteredZone = false
                                    }
                                }
                            }

                            // Only overwrite raw telemetry if this fix is actually newer (or first corridor lock)
                            if (dtGps > 0 || (onCorridor && !mem.onCorridor)) {
                                mem.linha = linha
                                mem.prefixo = prefixo
                                mem.directionId = did
                                mem.prevVGpsMs = mem.vGpsMs
                                mem.vGpsMs = vGpsMs
                                mem.prevRawSignedM = mem.rawSignedM
                                mem.rawLat = lat
                                mem.rawLon = lon
                                mem.snapLat = snapLat
                                mem.snapLon = snapLon
                                mem.bearing = roadBrg ?: mem.bearing
                                mem.rawBearing = bearing
                                mem.vTs = vTs
                                mem.onCorridor = onCorridor
                                mem.rawS = rawS
                                mem.rawSignedM = rawSignedM
                                mem.perpM = perpM
                                mem.rawHavM = havRaw
                                mem.minHavM = if (havRaw < 900.0) min(mem.minHavM, havRaw) else havRaw

                                if (onCorridor && rawSignedM != null && rawSignedM in -passagemM..30.0) {
                                    mem.enteredZone = true
                                }
                                if (!sameDir) {
                                    mem.vRealMs = null
                                    mem.enteredZone = false
                                    mem.dispS = rawS
                                    mem.dispLat = snapLat
                                    mem.dispLon = snapLon
                                    mem.inAlertState = false
                                }
                            }
                            mem.lastSeenLocal = nowLocal
                        }
                    }

                    val expired = vehiclesMem.entries
                        .filter { (nowLocal - it.value.lastSeenLocal) > 240.0 }
                        .map { it.key }
                    expired.forEach { vehiclesMem.remove(it) }

                    val feedLag = if (hdrTs > 0) max(0, (srvNow - hdrTs).roundToInt()) else 0
                    val feedHora = if (hdrTs > 0) formatTimeRio(hdrTs.toDouble()) else "--:--:--"
                    lastStatus = BusFeedStatus(
                        ok = true,
                        erro = "",
                        atualizadoEm = formatTimeRio(srvNow),
                        feedHora = feedHora,
                        feedLagS = feedLag,
                        total = seenIds.size,
                        exibidos = seenIds.size,
                    )
                }
            }
        } catch (exc: Exception) {
            synchronized(lock) {
                lastStatus = lastStatus.copy(ok = false, erro = exc.message ?: "Erro de rede GTFS-RT")
            }
        }
    }

    private fun computeEffectiveSpeedMs(mem: VehicleMem): Double {
        // Blend smoothed GPS speed with real average corridor speed so red-light pauses stay smooth
        val vGps = mem.vGpsMs
        val vBase = if (vGps < 0.8) mem.vSmoothMs * 0.25 else (0.65 * vGps + 0.35 * mem.vSmoothMs)
        if (vBase < 0.6) return 0.0

        val vReal = mem.vRealMs
        val rawSigned = mem.rawSignedM
        val emDescidaViaduto = (
            mem.directionId == 0 &&
                mem.onCorridor &&
                rawSigned != null &&
                rawSigned in -1600.0..20.0
            )
        if (vReal != null && vReal >= 0.5) {
            return if (emDescidaViaduto) {
                min(19.0, 0.65 * vBase + 0.35 * max(vReal, vBase * 0.85))
            } else {
                min(18.0, 0.50 * vBase + 0.50 * vReal)
            }
        }
        return min(18.0, vBase)
    }

    fun recompute1Hz(): List<BusVehicle> {
        val cfg = getConfig()
        val nowLocal = localNowS()
        val srvNow = serverNowS()

        synchronized(lock) {
            val alertaM = cfg.alertaMetros.toDouble()
            val urgenteM = cfg.urgenteMetros.toDouble()
            val compFator = cfg.compensacaoLag / 100.0
            val filtroSent = cfg.filtroSentido
            val limite = cfg.limiteSemFiltro
            val filtroLinha = cfg.filtroLinha.trim()
            val homeLat = cfg.homeLat
            val homeLon = cfg.homeLon

            if (lastFeedHdrTs > 0) {
                lastStatus = lastStatus.copy(feedLagS = max(0, (srvNow - lastFeedHdrTs).roundToInt()))
            }

            val result = ArrayList<BusVehicle>(vehiclesMem.size)

            for ((vid, mem) in vehiclesMem) {
                val dtStep = (nowLocal - mem.lastStepLocal).coerceIn(0.1, 3.0)
                mem.lastStepLocal = nowLocal

                val ageS = (srvNow - mem.vTs).coerceIn(0.0, 95.0)
                val vEffMs = computeEffectiveSpeedMs(mem)
                val vGpsKmh = (mem.vGpsMs * 3.6).roundToInt()
                val vRealKmh = mem.vRealMs?.let { (it * 3.6).roundToInt() } ?: vGpsKmh

                // Asymptotically damped lag compensation: linear up to 16s, saturates smoothly (~28s max)
                // Prevents projecting 400m+ into the future when a bus stops at a red light!
                val dampedAge = if (ageS <= 16.0) {
                    ageS
                } else {
                    16.0 + 12.0 * (1.0 - exp(-(ageS - 16.0) / 16.0))
                }
                val effDt = dampedAge * compFator
                val advanceM = if (vEffMs > 0.0) min(vEffMs * effDt, 340.0) else 0.0

                val did = mem.directionId
                val dmeta = DIR_META[did] ?: DirMeta("DESCONHECIDO", "Indefinido", "Indef.", "")

                val estLat: Double
                val estLon: Double
                val estBrg: Double?
                val distM: Double
                val rawSignedM: Double?
                val estSignedM: Double?
                val tendCode: String
                val tendTxt: String
                val etaMin: Int

                if (mem.onCorridor && (did == 0 || did == 1) && mem.rawS != null && corridor.hasHomeOnCorridor(did)) {
                    val maxS = corridor.totalLength(did)
                    val targetS = (mem.rawS!! + advanceM).coerceIn(0.0, maxS)

                    // Continuous Anti-Rubber-Band Kinematic Smoother along corridor s!
                    val prevDispS = mem.dispS
                    val estS = if (prevDispS == null || abs(targetS - prevDispS) > 700.0) {
                        targetS
                    } else {
                        val diff = targetS - prevDispS
                        when {
                            // Normal forward progress: glide smoothly toward targetS
                            diff >= 0.0 -> {
                                val step = min(diff, max(vEffMs * dtStep * 1.35, min(diff * 0.45, 22.0 * dtStep)))
                                (prevDispS + step).coerceIn(0.0, maxS)
                            }
                            // Small overshoot (bus slowed/stopped at traffic light): HOLD steady instead of snapping backwards!
                            diff > -165.0 -> prevDispS
                            // Genuine large discrepancy (>165m behind): gently ease back without teleporting
                            else -> (prevDispS - min(abs(diff) * 0.25, 14.0 * dtStep)).coerceIn(0.0, maxS)
                        }
                    }
                    mem.dispS = estS

                    val hs = corridor.getHomeS(did) ?: 0.0
                    estSignedM = estS - hs
                    rawSignedM = mem.rawSignedM
                    val (la, lo, brg) = corridor.pointAt(did, estS)
                    estLat = la
                    estLon = lo
                    estBrg = brg
                    mem.dispLat = estLat
                    mem.dispLon = estLon
                    mem.dispBearing = estBrg
                    distM = abs(estSignedM)

                    val podeContar = (nowLocal - mem.lastCountedTs) > 600.0
                    if (
                        podeContar &&
                        rawSignedM != null &&
                        rawSignedM in -420.0..15.0 &&
                        mem.vGpsMs >= 3.5 &&
                        estSignedM >= 25.0
                    ) {
                        registerPassLocked(vid, mem, 0.0, nowLocal)
                        mem.lastCountedTs = nowLocal
                        mem.passedRecentlyTs = nowLocal
                        mem.enteredZone = false
                    }

                    if (estSignedM < 0.0) {
                        tendCode = "APROX"
                        tendTxt = if (vGpsKmh <= 2) "No sinal/ponto (aprox.)" else "Aproximando"
                    } else {
                        tendCode = "AFAST"
                        tendTxt = "Passou / Afastando"
                    }

                    val velEtaKmh = if (vEffMs > 0) max(vEffMs * 3.6, 18.0) else 18.0
                    etaMin = if (estSignedM < 0) max(1, ((distM / 1000.0) / velEtaKmh * 60.0).roundToInt()) else 0
                } else {
                    val targetBrg = mem.bearing
                    val (targetLat, targetLon) = if (targetBrg != null && advanceM > 0) {
                        GeoMath.advanceCoord(mem.rawLat, mem.rawLon, targetBrg, min(advanceM, 240.0))
                    } else {
                        mem.rawLat to mem.rawLon
                    }

                    // Smooth off-corridor kinematic filter (no sudden snaps or backwards pops)
                    val gapM = GeoMath.distMeters(mem.dispLat, mem.dispLon, targetLat, targetLon)
                    if (gapM > 800.0) {
                        mem.dispLat = targetLat
                        mem.dispLon = targetLon
                    } else if (gapM > 2.0) {
                        val toTargetBrg = GeoMath.calcBearing(mem.dispLat, mem.dispLon, targetLat, targetLon)
                        val isBackwards = targetBrg != null && GeoMath.angleDiff(toTargetBrg, targetBrg) > 120.0
                        if (isBackwards && gapM < 130.0) {
                            // Hold position gently while real GPS catches up
                        } else {
                            val alpha = if (isBackwards) 0.18 else 0.42
                            mem.dispLat += (targetLat - mem.dispLat) * alpha
                            mem.dispLon += (targetLon - mem.dispLon) * alpha
                        }
                    }
                    mem.dispBearing = targetBrg ?: mem.dispBearing
                    estLat = mem.dispLat
                    estLon = mem.dispLon
                    estBrg = mem.dispBearing

                    distM = GeoMath.distMeters(homeLat, homeLon, estLat, estLon)
                    rawSignedM = null
                    estSignedM = null
                    tendCode = if (filtroLinha.uppercase(Locale.US).contains("371") && (did == 0 || did == 1)) {
                        if (did == 0) {
                            if (estLon < homeLon) "APROX" else "AFAST"
                        } else {
                            if (estLon > homeLon) "APROX" else "AFAST"
                        }
                    } else {
                        mem.fallbackTrend
                    }
                    tendTxt = when (tendCode) {
                        "APROX" -> "Aproximando"
                        "AFAST" -> "Afastando"
                        "PARADO" -> "Parado"
                        else -> "Rastreando"
                    }
                    val velEtaKmh = max(vGpsKmh, 18).toDouble()
                    etaMin = if (tendCode == "APROX") {
                        max(1, ((distM * 1.25 / 1000.0) / velEtaKmh * 60.0).roundToInt())
                    } else 0
                }

                val recemPassou = (nowLocal - mem.passedRecentlyTs) < 150.0
                val sentidoPermitido = when (filtroSent) {
                    DirectionFilter.AMBOS -> true
                    DirectionFilter.VINDO_NS -> did == 0
                    DirectionFilter.INDO_NS -> did == 1
                }

                // Alert perimeter with 85m hysteresis so buses never flicker in/out of the boundary
                val emAlerta = if (!sentidoPermitido || recemPassou) {
                    false
                } else if (mem.onCorridor && estSignedM != null) {
                    if (mem.inAlertState) {
                        estSignedM in -(alertaM + 85.0)..50.0
                    } else {
                        estSignedM in -alertaM..25.0
                    }
                } else {
                    if (mem.inAlertState) {
                        distM <= (alertaM + 85.0) && (tendCode != "AFAST" || distM <= 110.0)
                    } else {
                        distM <= alertaM && (tendCode != "AFAST" || distM <= 80.0)
                    }
                }
                mem.inAlertState = emAlerta
                val urgente = emAlerta && distM <= urgenteM

                result.add(
                    BusVehicle(
                        id = vid,
                        linha = mem.linha,
                        prefixo = mem.prefixo,
                        directionId = did,
                        sentidoCode = dmeta.code,
                        sentidoNome = dmeta.nome,
                        sentidoCurto = dmeta.curto,
                        sentidoOled = dmeta.oled,
                        sentidoPermitido = sentidoPermitido,
                        onCorridor = mem.onCorridor,
                        lat = estLat,
                        lon = estLon,
                        rawLat = mem.rawLat,
                        rawLon = mem.rawLon,
                        velKmh = vGpsKmh,
                        velMediaKmh = vRealKmh,
                        bearing = estBrg,
                        idadeS = ageS.roundToInt(),
                        avancoM = advanceM.roundToInt(),
                        hora = formatTimeRio(mem.vTs.toDouble()),
                        distM = distM,
                        rawDistM = rawSignedM?.let { abs(it) } ?: mem.rawHavM,
                        signedM = estSignedM,
                        etaMin = etaMin,
                        tendenciaCode = tendCode,
                        tendencia = tendTxt,
                        emAlerta = emAlerta,
                        urgente = urgente,
                        recemPassou = recemPassou,
                    )
                )
            }

            result.sortBy { it.distM }
            val total = result.size
            val trimmed = if (filtroLinha.isEmpty() && result.size > limite) result.take(limite) else result

            lastVehicles = trimmed
            lastStatus = lastStatus.copy(total = total, exibidos = trimmed.size)

            fun bestApproaching(targetDid: Int): BusVehicle? = trimmed.firstOrNull {
                it.directionId == targetDid && !it.recemPassou && (it.tendenciaCode == "APROX" || it.emAlerta)
            }
            dir0Best = bestApproaching(0)
            dir1Best = bestApproaching(1)
            return trimmed
        }
    }
}
