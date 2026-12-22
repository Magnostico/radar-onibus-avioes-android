package com.magnostico.radarrio.engine

import com.magnostico.radarrio.data.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.*

private val AIRLINE_PREFIXES = mapOf(
    "GLO" to "GOL",
    "TAM" to "LATAM Brasil",
    "LAN" to "LATAM",
    "LPE" to "LATAM Peru",
    "AZU" to "Azul",
    "SKU" to "Sky Airline",
    "JAT" to "JetSMART",
    "JES" to "JetSMART",
    "ARG" to "Aerolíneas Arg.",
    "AVA" to "Avianca",
    "CMP" to "Copa Airlines",
    "TAP" to "TAP Portugal",
    "AFR" to "Air France",
    "KLM" to "KLM",
    "IBE" to "Iberia",
    "BAW" to "British Airways",
    "DLH" to "Lufthansa",
    "AAL" to "American Airlines",
    "UAL" to "United Airlines",
    "DAL" to "Delta Air Lines",
    "UAE" to "Emirates",
    "QTR" to "Qatar Airways",
    "ETH" to "Ethiopian",
    "FAB" to "Força Aérea BR",
    "PTB" to "Voepass",
    "ACN" to "Azul Conecta",
)

private data class AircraftRaw(
    val icao24: String,
    var callsign: String,
    var lat: Double,
    var lon: Double,
    var altM: Double,
    var velMs: Double,
    var track: Double?,
    var vrMs: Double,
    var posTs: Double,
    var lastSeen: Double,
    var reg: String,
    var icaoType: String,
    var modelHint: String,
    var fonte: String,
    val trail: MutableList<Pair<Double, Double>>,
)

class FlightRadarEngine(
    private val httpClient: OkHttpClient,
    private val store: ConfigStore,
    private val getConfig: () -> RadarConfig,
) {
    private val lock = Any()
    private val rioTz = TimeZone.getTimeZone("GMT-03:00")

    private val acCache: MutableMap<String, AircraftMeta>
    private val rtCache: MutableMap<String, RouteMeta>
    private var state: PersistedFlightState

    private val aircraftRaw = mutableMapOf<String, AircraftRaw>()
    private val countedTs = mutableMapOf<String, Double>()
    private val enrichQueued = mutableSetOf<String>()
    private val enrichQueue = LinkedBlockingQueue<Pair<String, String>>()

    @Volatile private var openskyRemaining: Int? = null
    @Volatile private var openskyBackoffUntil: Double = 0.0
    @Volatile private var lastOpenskyTs: Double = 0.0
    @Volatile private var lastAdsblolTs: Double = 0.0
    @Volatile private var cacheDirty = false
    @Volatile private var lastCacheSave = 0.0

    var lastFlights: List<FlightItem> = emptyList()
        private set
    var lastStatus: FlightFeedStatus = FlightFeedStatus()
        private set

    init {
        val (ac, rt) = store.loadFlightCache()
        acCache = ac
        rtCache = rt
        state = store.loadFlightState(todayStr())
    }

    private fun nowS(): Double = System.currentTimeMillis() / 1000.0

    private fun todayStr(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = rioTz }
        return fmt.format(Date())
    }

    private fun nowTimeRio(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = rioTz }
        return fmt.format(Date())
    }

    private fun guessAirline(callsign: String): String {
        val cs = callsign.trim().uppercase(Locale.US)
        return if (cs.length >= 3) AIRLINE_PREFIXES[cs.substring(0, 3)] ?: "" else ""
    }

    private fun checkDayRolloverLocked() {
        val hoje = todayStr()
        if (state.date != hoje) {
            state = PersistedFlightState(hoje, 0, emptyList())
            store.saveFlightState(state)
        }
    }

    fun resetCounter() {
        synchronized(lock) {
            state = PersistedFlightState(todayStr(), 0, emptyList())
            countedTs.clear()
            store.saveFlightState(state)
        }
    }

    fun getPassStats(): Pair<Int, List<FlightPassEvent>> = synchronized(lock) {
        state.passedToday to state.history.take(25)
    }

    private fun queueEnrichLocked(icao24: String, callsign: String) {
        val now = nowS().toLong()
        val needAc = !acCache.containsKey(icao24)
        val cs = callsign.trim().uppercase(Locale.US)
        val rtEntry = if (cs.isNotEmpty()) rtCache[cs] else null
        val needRt = cs.length >= 4 && (rtEntry == null || (now - rtEntry.ts) > 43200L)

        if (needAc && enrichQueued.add("ac:$icao24")) {
            enrichQueue.offer("ac" to icao24)
        }
        if (needRt && enrichQueued.add("rt:$cs")) {
            enrichQueue.offer("rt" to cs)
        }
    }

    fun processOneEnrichStep() {
        val item = enrichQueue.poll()
        if (item == null) {
            val now = nowS()
            if (cacheDirty && (now - lastCacheSave) > 8.0) {
                synchronized(lock) {
                    store.saveFlightCache(acCache, rtCache)
                }
                cacheDirty = false
                lastCacheSave = now
            }
            return
        }

        val (kind, key) = item
        try {
            if (kind == "ac") {
                val req = Request.Builder()
                    .url("https://api.adsbdb.com/v0/aircraft/$key")
                    .header("User-Agent", "RadarRioAndroid/1.0")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return
                        val ac = JSONObject(body).optJSONObject("response")?.optJSONObject("aircraft")
                        if (ac != null) {
                            val manuf = ac.optString("manufacturer", "").trim()
                            val type = ac.optString("type", "").trim()
                            val meta = AircraftMeta(
                                icaoType = ac.optString("icao_type", "").trim(),
                                model = "$manuf $type".trim(),
                                reg = ac.optString("registration", "").trim(),
                                airline = ac.optString("registered_owner", "").trim(),
                                ts = nowS().toLong(),
                            )
                            synchronized(lock) {
                                acCache[key] = meta
                                cacheDirty = true
                            }
                        }
                    } else if (resp.code == 404) {
                        synchronized(lock) {
                            acCache[key] = AircraftMeta(ts = nowS().toLong())
                            cacheDirty = true
                        }
                    }
                }
            } else if (kind == "rt") {
                val req = Request.Builder()
                    .url("https://api.adsbdb.com/v0/callsign/$key")
                    .header("User-Agent", "RadarRioAndroid/1.0")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return
                        val fr = JSONObject(body).optJSONObject("response")?.optJSONObject("flightroute")
                        if (fr != null) {
                            val orig = fr.optJSONObject("origin")
                            val dest = fr.optJSONObject("destination")
                            val airl = fr.optJSONObject("airline")
                            val meta = RouteMeta(
                                origIata = orig?.optString("iata_code", "")?.ifBlank { orig.optString("icao_code", "") }?.trim() ?: "",
                                origCity = orig?.optString("municipality", "")?.ifBlank { orig.optString("name", "") }?.trim() ?: "",
                                destIata = dest?.optString("iata_code", "")?.ifBlank { dest.optString("icao_code", "") }?.trim() ?: "",
                                destCity = dest?.optString("municipality", "")?.ifBlank { dest.optString("name", "") }?.trim() ?: "",
                                airline = airl?.optString("name", "")?.trim() ?: "",
                                ts = nowS().toLong(),
                            )
                            synchronized(lock) {
                                rtCache[key] = meta
                                cacheDirty = true
                            }
                        }
                    } else if (resp.code == 404) {
                        synchronized(lock) {
                            rtCache[key] = RouteMeta(ts = nowS().toLong())
                            cacheDirty = true
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Silent ignore; enrichment is best-effort
        }
    }

    private fun upsertAircraftLocked(rec: AircraftRaw, now: Double) {
        val cur = aircraftRaw[rec.icao24]
        if (cur == null) {
            aircraftRaw[rec.icao24] = rec
        } else {
            if (rec.posTs >= cur.posTs - 1.0) {
                val moved = GeoMath.distMeters(cur.lat, cur.lon, rec.lat, rec.lon)
                cur.lat = rec.lat
                cur.lon = rec.lon
                cur.altM = rec.altM
                cur.velMs = rec.velMs
                if (rec.track != null) cur.track = rec.track
                cur.vrMs = rec.vrMs
                cur.posTs = rec.posTs
                cur.fonte = rec.fonte
                if (moved > 120.0) {
                    cur.trail.add(rec.lat to rec.lon)
                    if (cur.trail.size > 28) {
                        cur.trail.removeAt(0)
                    }
                }
            }
            if (rec.callsign.isNotEmpty()) cur.callsign = rec.callsign
            if (rec.reg.isNotEmpty()) cur.reg = rec.reg
            if (rec.icaoType.isNotEmpty()) cur.icaoType = rec.icaoType
            if (rec.modelHint.isNotEmpty()) cur.modelHint = rec.modelHint
            cur.lastSeen = now
        }
        queueEnrichLocked(rec.icao24, aircraftRaw[rec.icao24]?.callsign ?: "")
    }

    private fun pollAdsbLol(): Boolean {
        val cfg = getConfig()
        val url = "https://api.adsb.lol/v2/lat/${"%.5f".format(Locale.US, cfg.homeLat)}/lon/${"%.5f".format(Locale.US, cfg.homeLon)}/dist/100"
        return try {
            val req = Request.Builder().url(url).header("User-Agent", "RadarRioAndroid/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string() ?: return false
                val js = JSONObject(body)
                val acList = js.optJSONArray("ac") ?: return true
                val now = nowS()

                synchronized(lock) {
                    for (i in 0 until acList.length()) {
                        val a = acList.optJSONObject(i) ?: continue
                        if (!a.has("lat") || !a.has("lon")) continue
                        val altObj = a.opt("alt_baro") ?: continue
                        if (altObj.toString() == "ground") continue
                        val altFt = altObj.toString().toDoubleOrNull() ?: continue
                        val altM = altFt * 0.3048
                        if (altM < 30.0) continue

                        val icao = a.optString("hex", "").trim().lowercase(Locale.US)
                        if (icao.isEmpty()) continue
                        val lat = a.optDouble("lat", Double.NaN)
                        val lon = a.optDouble("lon", Double.NaN)
                        if (lat.isNaN() || lon.isNaN()) continue

                        val seenPos = (if (a.has("seen_pos")) a.optDouble("seen_pos", 0.0) else a.optDouble("seen", 0.0))
                            .coerceIn(0.0, 60.0)
                        val gsKt = a.optDouble("gs", 0.0)
                        val trk = if (a.has("track") && !a.isNull("track")) a.optDouble("track") else null
                        val vrFpm = if (a.has("baro_rate") && !a.isNull("baro_rate")) a.optDouble("baro_rate", 0.0) else 0.0

                        val rec = AircraftRaw(
                            icao24 = icao,
                            callsign = a.optString("flight", "").trim().uppercase(Locale.US),
                            lat = lat,
                            lon = lon,
                            altM = altM,
                            velMs = gsKt * 0.514444,
                            track = trk,
                            vrMs = vrFpm * 0.00508,
                            posTs = now - seenPos,
                            lastSeen = now,
                            reg = a.optString("r", "").trim(),
                            icaoType = a.optString("t", "").trim(),
                            modelHint = a.optString("desc", "").trim(),
                            fonte = "adsb.lol",
                            trail = mutableListOf(lat to lon),
                        )
                        upsertAircraftLocked(rec, now)
                    }
                    lastAdsblolTs = now
                    lastStatus = lastStatus.copy(
                        ok = true,
                        erro = "",
                        fonte = if (now < openskyBackoffUntil) "adsb.lol (OpenSky pausa)" else "adsb.lol + OpenSky",
                        atualizadoEm = nowTimeRio(),
                    )
                }
                true
            }
        } catch (exc: Exception) {
            synchronized(lock) {
                if (!lastStatus.ok) {
                    lastStatus = lastStatus.copy(erro = exc.message ?: "Erro adsb.lol")
                }
            }
            false
        }
    }

    private fun pollOpenSky(): Boolean {
        val now = nowS()
        if (now < openskyBackoffUntil) return false

        val cfg = getConfig()
        val lat = cfg.homeLat
        val lon = cfg.homeLon
        // Caixa ampliada (~220 km x 245 km) cobrindo todo o RJ, GIG, SDU, Costa Verde, Serra e Lagos
        val url = String.format(
            Locale.US,
            "https://opensky-network.org/api/states/all?lamin=%.4f&lomin=%.4f&lamax=%.4f&lomax=%.4f",
            lat - 1.00, lon - 1.20, lat + 1.00, lon + 1.20
        )

        return try {
            val req = Request.Builder().url(url).header("User-Agent", "RadarRioAndroid/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                resp.header("X-Rate-Limit-Remaining")?.toIntOrNull()?.let { openskyRemaining = it }
                if (resp.code == 429) {
                    val retry = resp.header("X-Rate-Limit-Retry-After-Seconds")?.toIntOrNull() ?: 600
                    openskyBackoffUntil = nowS() + retry.coerceIn(120, 1800)
                    return false
                }
                if (!resp.isSuccessful) return false
                val body = resp.body?.string() ?: return false
                val states = JSONObject(body).optJSONArray("states") ?: return true
                val tNow = nowS()

                synchronized(lock) {
                    for (i in 0 until states.length()) {
                        val s = states.optJSONArray(i) ?: continue
                        if (s.length() < 12) continue
                        val icao = s.optString(0, "").trim().lowercase(Locale.US)
                        if (icao.isEmpty() || s.isNull(5) || s.isNull(6)) continue
                        if (s.optBoolean(8, false)) continue
                        val altV = when {
                            !s.isNull(7) -> s.optDouble(7, 0.0)
                            s.length() > 13 && !s.isNull(13) -> s.optDouble(13, 0.0)
                            else -> 0.0
                        }
                        if (altV < 30.0) continue

                        val lonV = s.optDouble(5)
                        val latV = s.optDouble(6)
                        var tPos = when {
                            !s.isNull(3) -> s.optDouble(3, tNow)
                            !s.isNull(4) -> s.optDouble(4, tNow)
                            else -> tNow
                        }
                        if (abs(tNow - tPos) > 120.0) tPos = tNow - 5.0

                        val rec = AircraftRaw(
                            icao24 = icao,
                            callsign = s.optString(1, "").trim().uppercase(Locale.US),
                            lat = latV,
                            lon = lonV,
                            altM = altV,
                            velMs = if (!s.isNull(9)) s.optDouble(9, 0.0) else 0.0,
                            track = if (!s.isNull(10)) s.optDouble(10) else null,
                            vrMs = if (!s.isNull(11)) s.optDouble(11, 0.0) else 0.0,
                            posTs = tPos,
                            lastSeen = tNow,
                            reg = "",
                            icaoType = "",
                            modelHint = "",
                            fonte = "OpenSky",
                            trail = mutableListOf(latV to lonV),
                        )
                        upsertAircraftLocked(rec, tNow)
                    }
                    lastOpenskyTs = tNow
                    lastStatus = lastStatus.copy(
                        ok = true,
                        erro = "",
                        openskyCota = openskyRemaining,
                        fonte = "OpenSky + adsb.lol",
                        atualizadoEm = nowTimeRio(),
                    )
                }
                true
            }
        } catch (exc: Exception) {
            synchronized(lock) {
                if (!lastStatus.ok) {
                    lastStatus = lastStatus.copy(erro = exc.message ?: "Erro OpenSky")
                }
            }
            false
        }
    }

    private fun openskyIntervalS(): Double {
        val cfg = getConfig()
        val rem = openskyRemaining
        val raioProx = max(20000.0, cfg.alertaAviaoM * 1.5)
        val hasNear = lastFlights.any { it.distM <= raioProx }
        if (rem != null) {
            if (rem <= 35) return 180.0
            if (rem <= 100) return 80.0
        }
        return if (hasNear) 25.0 else 40.0
    }

    fun pollIfDue(force: Boolean = false) {
        val now = nowS()
        if (force || (now - lastAdsblolTs) >= 10.0) {
            pollAdsbLol()
        }
        if (force || (now - lastOpenskyTs) >= openskyIntervalS()) {
            pollOpenSky()
        }
        synchronized(lock) {
            val tNow = nowS()
            val exp = aircraftRaw.entries.filter { (tNow - it.value.lastSeen) > 95.0 }.map { it.key }
            exp.forEach { aircraftRaw.remove(it) }
            if (lastStatus.ok) {
                lastStatus = lastStatus.copy(
                    atualizadoEm = nowTimeRio(),
                    fonte = if (tNow < openskyBackoffUntil) "adsb.lol (OpenSky pausa)" else lastStatus.fonte,
                )
            }
        }
    }

    fun recompute1Hz(): List<FlightItem> {
        val cfg = getConfig()
        val homeLat = cfg.homeLat
        val homeLon = cfg.homeLon
        val alertaAviaoM = cfg.alertaAviaoM.toDouble()
        val altMaxAlertaM = cfg.altMaxAlertaM.toDouble()
        val now = nowS()

        synchronized(lock) {
            checkDayRolloverLocked()
            val list = ArrayList<FlightItem>(aircraftRaw.size)

            for ((icao, rec) in aircraftRaw) {
                val ageS = (now - rec.posTs).coerceIn(0.0, 50.0)
                val trk = rec.track
                val velMs = rec.velMs
                val vrMs = rec.vrMs

                val (estLat, estLon) = if (trk != null && velMs >= 15.0) {
                    GeoMath.advanceCoord(rec.lat, rec.lon, trk, velMs * ageS)
                } else {
                    rec.lat to rec.lon
                }

                val estAltM = max(30.0, rec.altM + vrMs * min(ageS, 25.0))
                val altFt = (estAltM * 3.28084).roundToInt()

                val distH = GeoMath.distMeters(homeLat, homeLon, estLat, estLon)
                if (distH > 180000.0) continue

                val dist3d = hypot(distH, estAltM)
                val brgFromHome = GeoMath.calcBearing(homeLat, homeLon, estLat, estLon)
                val (dirSigla, dirNome) = GeoMath.compassDir(brgFromHome)
                val elevDeg = Math.toDegrees(atan2(estAltM, max(1.0, distH))).roundToInt()

                val vTrend = when {
                    vrMs > 1.5 -> "Subindo ↗"
                    vrMs < -1.5 -> "Descendo ↘"
                    else -> "Nivelado →"
                }

                val cs = rec.callsign.ifEmpty { icao.uppercase(Locale.US) }
                val acMeta = acCache[icao]
                val rtMeta = rtCache[cs]

                val icaoType = acMeta?.icaoType?.ifEmpty { rec.icaoType } ?: rec.icaoType
                val modelo = acMeta?.model?.ifEmpty { null }
                    ?: rec.modelHint.ifEmpty { null }
                    ?: icaoType.ifEmpty { null }
                    ?: "Aeronave"
                val reg = acMeta?.reg?.ifEmpty { rec.reg } ?: rec.reg
                val airline = acMeta?.airline?.ifEmpty { null }
                    ?: rtMeta?.airline?.ifEmpty { null }
                    ?: guessAirline(cs).ifEmpty { null }
                    ?: "Aviação Geral"

                val origIata = rtMeta?.origIata ?: ""
                val destIata = rtMeta?.destIata ?: ""
                val rotaCurta = if (origIata.isNotEmpty() && destIata.isNotEmpty()) "$origIata>$destIata" else "---"
                val rotaLonga = if (origIata.isNotEmpty() && destIata.isNotEmpty()) {
                    val oc = rtMeta?.origCity?.ifEmpty { origIata } ?: origIata
                    val dc = rtMeta?.destCity?.ifEmpty { destIata } ?: destIata
                    "$origIata ($oc) → $destIata ($dc)"
                } else {
                    "Rota não informada"
                }

                val emAlerta = (distH <= alertaAviaoM && estAltM <= altMaxAlertaM)

                if (emAlerta && (now - (countedTs[icao] ?: 0.0)) > 900.0) {
                    countedTs[icao] = now
                    val nextNum = state.passedToday + 1
                    val ev = FlightPassEvent(
                        numero = nextNum,
                        hora = nowTimeRio(),
                        callsign = cs,
                        modelo = icaoType.ifEmpty { modelo.take(10) },
                        companhia = airline,
                        rota = rotaCurta,
                        distM = distH.roundToInt(),
                        altM = estAltM.roundToInt(),
                        dir = dirSigla,
                        elevDeg = elevDeg,
                    )
                    val newHist = (listOf(ev) + state.history).take(100)
                    state = PersistedFlightState(state.date, nextNum, newHist)
                    store.saveFlightState(state)
                }

                list.add(
                    FlightItem(
                        icao24 = icao,
                        callsign = cs,
                        airline = airline,
                        icaoType = icaoType.ifEmpty { "---" },
                        modelo = modelo,
                        reg = reg,
                        rotaCurta = rotaCurta,
                        rotaLonga = rotaLonga,
                        lat = estLat,
                        lon = estLon,
                        altM = estAltM.roundToInt(),
                        altFt = altFt,
                        velKmh = (velMs * 3.6).roundToInt(),
                        track = trk ?: 0.0,
                        vrMs = vrMs,
                        vTrend = vTrend,
                        distM = distH,
                        dist3dM = dist3d,
                        dirSigla = dirSigla,
                        dirNome = dirNome,
                        elevDeg = elevDeg,
                        idadeS = ageS.roundToInt(),
                        fonte = rec.fonte,
                        emAlerta = emAlerta,
                        trail = rec.trail.toList(),
                    )
                )
            }

            list.sortBy { it.distM }
            lastFlights = list
            lastStatus = lastStatus.copy(ativos = list.size)
            return list
        }
    }
}
