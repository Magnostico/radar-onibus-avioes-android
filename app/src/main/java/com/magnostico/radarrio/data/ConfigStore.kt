package com.magnostico.radarrio.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedBusState(
    val date: String,
    val passedToday: Int,
    val history: List<BusPassEvent>,
)

data class PersistedFlightState(
    val date: String,
    val passedToday: Int,
    val history: List<FlightPassEvent>,
)

data class AircraftMeta(
    val icaoType: String = "",
    val model: String = "",
    val reg: String = "",
    val airline: String = "",
    val ts: Long = 0L,
)

data class RouteMeta(
    val origIata: String = "",
    val origCity: String = "",
    val destIata: String = "",
    val destCity: String = "",
    val airline: String = "",
    val ts: Long = 0L,
)

class ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("radar_rio_prefs", Context.MODE_PRIVATE)
    private val busStateFile = File(context.filesDir, "estado_radar_bus.json")
    private val flightStateFile = File(context.filesDir, "estado_radar_flights.json")
    private val flightCacheFile = File(context.filesDir, "cache_avioes.json")

    fun loadConfig(): RadarConfig {
        val schemaVer = prefs.getInt("prefs_schema_version", 1)
        var alertaAviao = prefs.getInt("alerta_aviao_m", 10000)
        var altMaxAlerta = prefs.getInt("alt_max_alerta_m", 12000)
        if (schemaVer < 2) {
            if (alertaAviao == 4000) alertaAviao = 10000
            if (altMaxAlerta == 5500) altMaxAlerta = 12000
            prefs.edit()
                .putInt("prefs_schema_version", 2)
                .putInt("alerta_aviao_m", alertaAviao)
                .putInt("alt_max_alerta_m", altMaxAlerta)
                .apply()
        }
        return RadarConfig(
            modal = prefs.getString("modal", "onibus") ?: "onibus",
            filtroLinha = prefs.getString("filtro_linha", "371") ?: "371",
            filtroSentido = DirectionFilter.fromCode(prefs.getString("filtro_sentido", "AMBOS") ?: "AMBOS"),
            homeLat = Double.fromBits(prefs.getLong("home_lat", RadarConfig.DEFAULT_HOME_LAT.toRawBits())),
            homeLon = Double.fromBits(prefs.getLong("home_lon", RadarConfig.DEFAULT_HOME_LON.toRawBits())),
            homeLabel = prefs.getString("home_label", RadarConfig.DEFAULT_HOME_LABEL)
                ?: RadarConfig.DEFAULT_HOME_LABEL,
            alertaMetros = prefs.getInt("alerta_metros", 600),
            urgenteMetros = prefs.getInt("urgente_metros", 250),
            passagemMetros = prefs.getInt("passagem_metros", 250),
            compensacaoLag = prefs.getInt("compensacao_lag", 95),
            intervaloPollS = prefs.getInt("intervalo_poll_s", 3),
            limiteSemFiltro = prefs.getInt("limite_sem_filtro", 120),
            silenciarAlertas = prefs.getBoolean("silenciar_alertas", false),
            vibrarAlertas = prefs.getBoolean("vibrar_alertas", true),
            manterTelaLigada = prefs.getBoolean("manter_tela_ligada", true),
            mostrarSombraGps = prefs.getBoolean("mostrar_sombra_gps", true),
            mostrarAvioesNoMapa = prefs.getBoolean("mostrar_avioes_mapa", true),
            modoOled = OledMode.fromCode(prefs.getString("modo_oled", "MISTO") ?: "MISTO"),
            alertaAviaoM = alertaAviao,
            altMaxAlertaM = altMaxAlerta,
            apitarAviao = prefs.getBoolean("apitar_aviao", true),
            mapStyle = MapTileStyle.fromId(prefs.getString("map_style", "dark") ?: "dark"),
        )
    }

    fun saveConfig(cfg: RadarConfig) {
        prefs.edit()
            .putString("modal", cfg.modal)
            .putString("filtro_linha", cfg.filtroLinha)
            .putString("filtro_sentido", cfg.filtroSentido.code)
            .putLong("home_lat", cfg.homeLat.toRawBits())
            .putLong("home_lon", cfg.homeLon.toRawBits())
            .putString("home_label", cfg.homeLabel)
            .putInt("alerta_metros", cfg.alertaMetros)
            .putInt("urgente_metros", cfg.urgenteMetros)
            .putInt("passagem_metros", cfg.passagemMetros)
            .putInt("compensacao_lag", cfg.compensacaoLag)
            .putInt("intervalo_poll_s", cfg.intervaloPollS)
            .putInt("limite_sem_filtro", cfg.limiteSemFiltro)
            .putBoolean("silenciar_alertas", cfg.silenciarAlertas)
            .putBoolean("vibrar_alertas", cfg.vibrarAlertas)
            .putBoolean("manter_tela_ligada", cfg.manterTelaLigada)
            .putBoolean("mostrar_sombra_gps", cfg.mostrarSombraGps)
            .putBoolean("mostrar_avioes_mapa", cfg.mostrarAvioesNoMapa)
            .putString("modo_oled", cfg.modoOled.code)
            .putInt("alerta_aviao_m", cfg.alertaAviaoM)
            .putInt("alt_max_alerta_m", cfg.altMaxAlertaM)
            .putBoolean("apitar_aviao", cfg.apitarAviao)
            .putString("map_style", cfg.mapStyle.id)
            .apply()
    }

    fun loadBusState(today: String): PersistedBusState {
        if (!busStateFile.exists()) return PersistedBusState(today, 0, emptyList())
        return try {
            val obj = JSONObject(busStateFile.readText(Charsets.UTF_8))
            if (obj.optString("data") != today) return PersistedBusState(today, 0, emptyList())
            val arr = obj.optJSONArray("historico") ?: JSONArray()
            val list = buildList {
                for (i in 0 until minOf(arr.length(), 100)) {
                    val o = arr.getJSONObject(i)
                    add(
                        BusPassEvent(
                            numero = o.optInt("numero"),
                            hora = o.optString("hora"),
                            prefixo = o.optString("prefixo"),
                            linha = o.optString("linha"),
                            sentido = o.optString("sentido"),
                            directionId = if (o.isNull("direction_id")) null else o.optInt("direction_id"),
                            minDistM = o.optInt("min_dist_m"),
                            velKmh = o.optInt("vel_kmh"),
                        )
                    )
                }
            }
            PersistedBusState(today, obj.optInt("passaram_hoje"), list)
        } catch (_: Exception) {
            PersistedBusState(today, 0, emptyList())
        }
    }

    fun saveBusState(state: PersistedBusState) {
        try {
            val arr = JSONArray()
            state.history.take(100).forEach { e ->
                arr.put(JSONObject().apply {
                    put("numero", e.numero)
                    put("hora", e.hora)
                    put("prefixo", e.prefixo)
                    put("linha", e.linha)
                    put("sentido", e.sentido)
                    put("direction_id", e.directionId)
                    put("min_dist_m", e.minDistM)
                    put("vel_kmh", e.velKmh)
                })
            }
            val root = JSONObject().apply {
                put("data", state.date)
                put("passaram_hoje", state.passedToday)
                put("historico", arr)
            }
            busStateFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadFlightState(today: String): PersistedFlightState {
        if (!flightStateFile.exists()) return PersistedFlightState(today, 0, emptyList())
        return try {
            val obj = JSONObject(flightStateFile.readText(Charsets.UTF_8))
            if (obj.optString("data") != today) return PersistedFlightState(today, 0, emptyList())
            val arr = obj.optJSONArray("historico") ?: JSONArray()
            val list = buildList {
                for (i in 0 until minOf(arr.length(), 100)) {
                    val o = arr.getJSONObject(i)
                    add(
                        FlightPassEvent(
                            numero = o.optInt("numero"),
                            hora = o.optString("hora"),
                            callsign = o.optString("callsign"),
                            modelo = o.optString("modelo"),
                            companhia = o.optString("companhia"),
                            rota = o.optString("rota"),
                            distM = o.optInt("dist_m"),
                            altM = o.optInt("alt_m"),
                            dir = o.optString("dir"),
                            elevDeg = o.optInt("elev_deg"),
                        )
                    )
                }
            }
            PersistedFlightState(today, obj.optInt("passaram_hoje"), list)
        } catch (_: Exception) {
            PersistedFlightState(today, 0, emptyList())
        }
    }

    fun saveFlightState(state: PersistedFlightState) {
        try {
            val arr = JSONArray()
            state.history.take(100).forEach { e ->
                arr.put(JSONObject().apply {
                    put("numero", e.numero)
                    put("hora", e.hora)
                    put("callsign", e.callsign)
                    put("modelo", e.modelo)
                    put("companhia", e.companhia)
                    put("rota", e.rota)
                    put("dist_m", e.distM)
                    put("alt_m", e.altM)
                    put("dir", e.dir)
                    put("elev_deg", e.elevDeg)
                })
            }
            val root = JSONObject().apply {
                put("data", state.date)
                put("passaram_hoje", state.passedToday)
                put("historico", arr)
            }
            flightStateFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadFlightCache(): Pair<MutableMap<String, AircraftMeta>, MutableMap<String, RouteMeta>> {
        val acMap = mutableMapOf<String, AircraftMeta>()
        val rtMap = mutableMapOf<String, RouteMeta>()
        if (!flightCacheFile.exists()) return acMap to rtMap
        try {
            val root = JSONObject(flightCacheFile.readText(Charsets.UTF_8))
            root.optJSONObject("aircraft")?.let { acs ->
                acs.keys().forEach { k ->
                    val o = acs.optJSONObject(k) ?: return@forEach
                    acMap[k] = AircraftMeta(
                        icaoType = o.optString("icao_type"),
                        model = o.optString("model"),
                        reg = o.optString("reg"),
                        airline = o.optString("airline"),
                        ts = o.optLong("ts"),
                    )
                }
            }
            root.optJSONObject("routes")?.let { rts ->
                rts.keys().forEach { k ->
                    val o = rts.optJSONObject(k) ?: return@forEach
                    rtMap[k] = RouteMeta(
                        origIata = o.optString("orig_iata"),
                        origCity = o.optString("orig_city"),
                        destIata = o.optString("dest_iata"),
                        destCity = o.optString("dest_city"),
                        airline = o.optString("airline"),
                        ts = o.optLong("ts"),
                    )
                }
            }
        } catch (_: Exception) {}
        return acMap to rtMap
    }

    fun saveFlightCache(acMap: Map<String, AircraftMeta>, rtMap: Map<String, RouteMeta>) {
        try {
            val acObj = JSONObject()
            acMap.entries.take(500).forEach { (k, v) ->
                acObj.put(k, JSONObject().apply {
                    put("icao_type", v.icaoType)
                    put("model", v.model)
                    put("reg", v.reg)
                    put("airline", v.airline)
                    put("ts", v.ts)
                })
            }
            val rtObj = JSONObject()
            rtMap.entries.take(500).forEach { (k, v) ->
                rtObj.put(k, JSONObject().apply {
                    put("orig_iata", v.origIata)
                    put("orig_city", v.origCity)
                    put("dest_iata", v.destIata)
                    put("dest_city", v.destCity)
                    put("airline", v.airline)
                    put("ts", v.ts)
                })
            }
            val root = JSONObject().apply {
                put("aircraft", acObj)
                put("routes", rtObj)
            }
            flightCacheFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    // ─── Sky (Astronomy) Config & Offline Caches ───────────────────────────

    private val skyWeatherFile = File(prefsDir(context), "sky_weather_cache.json")
    private val skyTleFile = File(prefsDir(context), "sky_tle_cache.json")
    private val skyNeoFile = File(prefsDir(context), "sky_neo_cache.json")

    private fun prefsDir(ctx: Context): File = ctx.filesDir

    fun loadSkyConfig(): SkyConfig {
        val watched = prefs.getStringSet("sky_watched_events", emptySet())?.toSet() ?: emptySet()
        return SkyConfig(
            instrument = SkyInstrument.fromCode(prefs.getString("sky_instrument", "NAKED_EYE") ?: "NAKED_EYE"),
            alertsEnabled = prefs.getBoolean("sky_alerts_enabled", true),
            alertLeadMinutes = prefs.getInt("sky_alert_lead_min", 15).coerceIn(5, 60),
            alertMinScore = prefs.getInt("sky_alert_min_score", 7).coerceIn(4, 10),
            silentNightAlerts = prefs.getBoolean("sky_silent_night", false),
            maxAlertsPerNight = prefs.getInt("sky_max_alerts_night", 4).coerceIn(1, 8),
            watchedEventIds = watched,
        )
    }

    fun saveSkyConfig(cfg: SkyConfig) {
        prefs.edit()
            .putString("sky_instrument", cfg.instrument.code)
            .putBoolean("sky_alerts_enabled", cfg.alertsEnabled)
            .putInt("sky_alert_lead_min", cfg.alertLeadMinutes)
            .putInt("sky_alert_min_score", cfg.alertMinScore)
            .putBoolean("sky_silent_night", cfg.silentNightAlerts)
            .putInt("sky_max_alerts_night", cfg.maxAlertsPerNight)
            .putStringSet("sky_watched_events", cfg.watchedEventIds.toSet())
            .apply()
    }

    // ─── Drone (OpenDroneID Remote ID) Config ──────────────────────────────

    fun loadDroneConfig(): DroneConfig = DroneConfig(
        scanningEnabled = prefs.getBoolean("drone_scanning_enabled", true),
        alertsEnabled = prefs.getBoolean("drone_alerts_enabled", true),
        alertRadiusM = prefs.getInt("drone_alert_radius_m", 500).coerceIn(100, 1500),
        silentAlerts = prefs.getBoolean("drone_silent_alerts", false),
        showOnMap = prefs.getBoolean("drone_show_on_map", true),
        showInSkyView = prefs.getBoolean("drone_show_in_sky", true),
    )

    fun saveDroneConfig(cfg: DroneConfig) {
        prefs.edit()
            .putBoolean("drone_scanning_enabled", cfg.scanningEnabled)
            .putBoolean("drone_alerts_enabled", cfg.alertsEnabled)
            .putInt("drone_alert_radius_m", cfg.alertRadiusM)
            .putBoolean("drone_silent_alerts", cfg.silentAlerts)
            .putBoolean("drone_show_on_map", cfg.showOnMap)
            .putBoolean("drone_show_in_sky", cfg.showInSkyView)
            .apply()
    }

    fun saveSkyWeatherRaw(lat: Double, lon: Double, fetchedAtMs: Long, rawJson: String) {
        try {
            val wrapper = JSONObject().apply {
                put("lat", lat)
                put("lon", lon)
                put("fetched_at_ms", fetchedAtMs)
                put("payload", rawJson)
            }
            skyWeatherFile.writeText(wrapper.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadSkyWeatherRaw(): QuadWeatherCache? {
        if (!skyWeatherFile.exists()) return null
        return try {
            val w = JSONObject(skyWeatherFile.readText(Charsets.UTF_8))
            val payload = w.optString("payload", "")
            if (payload.isBlank()) return null
            QuadWeatherCache(
                lat = w.optDouble("lat", 0.0),
                lon = w.optDouble("lon", 0.0),
                fetchedAtMs = w.optLong("fetched_at_ms", 0L),
                rawJson = payload,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveSkyTleCache(fetchedAtMs: Long, stationsTle: String, visualTle: String, starlinkTle: String) {
        try {
            val obj = JSONObject().apply {
                put("fetched_at_ms", fetchedAtMs)
                put("stations", stationsTle)
                put("visual", visualTle)
                put("starlink", starlinkTle)
            }
            skyTleFile.writeText(obj.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadSkyTleCache(): PersistedTleCache? {
        if (!skyTleFile.exists()) return null
        return try {
            val o = JSONObject(skyTleFile.readText(Charsets.UTF_8))
            PersistedTleCache(
                fetchedAtMs = o.optLong("fetched_at_ms", 0L),
                stationsTle = o.optString("stations", ""),
                visualTle = o.optString("visual", ""),
                starlinkTle = o.optString("starlink", ""),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveSkyNeoCache(fetchedAtMs: Long, startDate: String, rawJson: String) {
        try {
            val obj = JSONObject().apply {
                put("fetched_at_ms", fetchedAtMs)
                put("start_date", startDate)
                put("payload", rawJson)
            }
            skyNeoFile.writeText(obj.toString(), Charsets.UTF_8)
        } catch (_: Exception) {}
    }

    fun loadSkyNeoCache(): PersistedNeoCache? {
        if (!skyNeoFile.exists()) return null
        return try {
            val o = JSONObject(skyNeoFile.readText(Charsets.UTF_8))
            val payload = o.optString("payload", "")
            if (payload.isBlank()) return null
            PersistedNeoCache(
                fetchedAtMs = o.optLong("fetched_at_ms", 0L),
                startDate = o.optString("start_date", ""),
                rawJson = payload,
            )
        } catch (_: Exception) {
            null
        }
    }
}

data class QuadWeatherCache(
    val lat: Double,
    val lon: Double,
    val fetchedAtMs: Long,
    val rawJson: String,
)

data class PersistedTleCache(
    val fetchedAtMs: Long,
    val stationsTle: String,
    val visualTle: String,
    val starlinkTle: String,
)

data class PersistedNeoCache(
    val fetchedAtMs: Long,
    val startDate: String,
    val rawJson: String,
)

