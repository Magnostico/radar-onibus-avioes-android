package com.magnostico.radarrio.data

enum class OledMode(val code: String, val label: String) {
    MISTO("MISTO", "Misto (Ônibus + Aviões)"),
    SO_ONIBUS("SO_ONIBUS", "Só Ônibus"),
    SO_AVIOES("SO_AVIOES", "Só Aviões"),
    ;
    companion object {
        fun fromCode(code: String): OledMode = entries.firstOrNull { it.code == code } ?: MISTO
    }
}

enum class DirectionFilter(val code: String, val label: String) {
    AMBOS("AMBOS", "Ambos os sentidos"),
    VINDO_NS("VINDO_NS", "Só Vindo NorteShopping (>CTR)"),
    INDO_NS("INDO_NS", "Só Indo NorteShopping (>NS)"),
    ;
    companion object {
        fun fromCode(code: String): DirectionFilter = entries.firstOrNull { it.code == code } ?: AMBOS
    }
}

enum class MapTileStyle(val id: String, val label: String) {
    CARTO_DARK("dark", "Mapa Escuro (Radar)"),
    GOOGLE_STREETS("gstreets", "Google Ruas"),
    GOOGLE_HYBRID("ghybrid", "Google Satélite"),
    OSM_STANDARD("osm", "OpenStreetMap"),
    ;
    companion object {
        fun fromId(id: String): MapTileStyle = entries.firstOrNull { it.id == id } ?: CARTO_DARK
    }
}

data class RadarConfig(
    val modal: String = "onibus", // "onibus" | "brt"
    val filtroLinha: String = "371",
    val filtroSentido: DirectionFilter = DirectionFilter.AMBOS,
    val homeLat: Double = DEFAULT_HOME_LAT,
    val homeLon: Double = DEFAULT_HOME_LON,
    val homeLabel: String = DEFAULT_HOME_LABEL,
    val alertaMetros: Int = 600,
    val urgenteMetros: Int = 250,
    val passagemMetros: Int = 250,
    val compensacaoLag: Int = 95,
    val intervaloPollS: Int = 3,
    val limiteSemFiltro: Int = 120,
    val silenciarAlertas: Boolean = false,
    val vibrarAlertas: Boolean = true,
    val manterTelaLigada: Boolean = true,
    val mostrarSombraGps: Boolean = true,
    val mostrarAvioesNoMapa: Boolean = true,
    val modoOled: OledMode = OledMode.MISTO,
    val alertaAviaoM: Int = 10000,
    val altMaxAlertaM: Int = 12000,
    val apitarAviao: Boolean = true,
    val mapStyle: MapTileStyle = MapTileStyle.CARTO_DARK,
) {
    companion object {
        const val DEFAULT_HOME_LAT = -22.881
        const val DEFAULT_HOME_LON = -43.272
        const val DEFAULT_HOME_LABEL = "Del Castilho, RJ (Av. Dom Hélder Câmara)"
    }
}

data class BusVehicle(
    val id: String,
    val linha: String,
    val prefixo: String,
    val directionId: Int?,
    val sentidoCode: String,
    val sentidoNome: String,
    val sentidoCurto: String,
    val sentidoOled: String,
    val sentidoPermitido: Boolean,
    val onCorridor: Boolean,
    val lat: Double,
    val lon: Double,
    val rawLat: Double,
    val rawLon: Double,
    val velKmh: Int,
    val velMediaKmh: Int,
    val bearing: Double?,
    val idadeS: Int,
    val avancoM: Int,
    val hora: String,
    val distM: Double,
    val rawDistM: Double,
    val signedM: Double?,
    val etaMin: Int,
    val tendenciaCode: String, // APROX | AFAST | PARADO | ESTAVEL
    val tendencia: String,
    val emAlerta: Boolean,
    val urgente: Boolean,
    val recemPassou: Boolean,
)

data class BusPassEvent(
    val numero: Int,
    val hora: String,
    val prefixo: String,
    val linha: String,
    val sentido: String,
    val directionId: Int?,
    val minDistM: Int,
    val velKmh: Int,
)

data class FlightItem(
    val icao24: String,
    val callsign: String,
    val airline: String,
    val icaoType: String,
    val modelo: String,
    val reg: String,
    val rotaCurta: String,
    val rotaLonga: String,
    val lat: Double,
    val lon: Double,
    val altM: Int,
    val altFt: Int,
    val velKmh: Int,
    val track: Double,
    val vrMs: Double,
    val vTrend: String,
    val distM: Double,
    val dist3dM: Double,
    val dirSigla: String,
    val dirNome: String,
    val elevDeg: Int,
    val idadeS: Int,
    val fonte: String,
    val emAlerta: Boolean,
    val trail: List<Pair<Double, Double>>,
)

data class FlightPassEvent(
    val numero: Int,
    val hora: String,
    val callsign: String,
    val modelo: String,
    val companhia: String,
    val rota: String,
    val distM: Int,
    val altM: Int,
    val dir: String,
    val elevDeg: Int,
)

data class OledPreview(
    val modo: String = "ONIBUS", // ONIBUS | AVIAO
    val headerLeft: String = "LINHA 371",
    val headerRight: String = "P:0",
    val mainDist: String = "---",
    val statusLeft: String = "AGUARDANDO",
    val statusRight: String = "0 km/h",
    val bottomLeft: String = "---",
    val bottomRight: String = "Bus:0",
    val alertLevel: Int = 0, // 0=off, 1=bus prox, 2=bus urgent, 3=bus silent, 4=plane sonar, 5=plane silent
)

data class BusFeedStatus(
    val ok: Boolean = false,
    val erro: String = "Conectando ao GTFS-RT Rio...",
    val atualizadoEm: String = "--:--:--",
    val feedHora: String = "--:--:--",
    val feedLagS: Int = 0,
    val total: Int = 0,
    val exibidos: Int = 0,
)

data class FlightFeedStatus(
    val ok: Boolean = false,
    val fonte: String = "Iniciando ADS-B...",
    val atualizadoEm: String = "--:--:--",
    val openskyCota: Int? = null,
    val ativos: Int = 0,
    val erro: String = "",
)

data class CorridorMilestone(
    val metersBefore: Int,
    val lat: Double,
    val lon: Double,
)

data class CorridorMapData(
    val loaded: Boolean = false,
    val dir0Track: List<Pair<Double, Double>> = emptyList(),
    val dir1Track: List<Pair<Double, Double>> = emptyList(),
    val dir0Milestones: List<CorridorMilestone> = emptyList(),
    val dir1Milestones: List<CorridorMilestone> = emptyList(),
)

data class RadarSnapshot(
    val config: RadarConfig = RadarConfig(),
    val busStatus: BusFeedStatus = BusFeedStatus(),
    val flightStatus: FlightFeedStatus = FlightFeedStatus(),
    val buses: List<BusVehicle> = emptyList(),
    val dir0Best: BusVehicle? = null,
    val dir1Best: BusVehicle? = null,
    val flights: List<FlightItem> = emptyList(),
    val closestFlight: FlightItem? = null,
    val busPassedToday: Int = 0,
    val busHistory: List<BusPassEvent> = emptyList(),
    val flightPassedToday: Int = 0,
    val flightHistory: List<FlightPassEvent> = emptyList(),
    val oled: OledPreview = OledPreview(),
    val corridor: CorridorMapData = CorridorMapData(),
    val isTestActive: Boolean = false,
)
