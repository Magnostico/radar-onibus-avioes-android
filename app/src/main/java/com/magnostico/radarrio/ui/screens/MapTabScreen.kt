package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.ui.components.MapCameraCommand
import com.magnostico.radarrio.ui.components.RadarMapView
import com.magnostico.radarrio.ui.theme.RadarColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapTabScreen(
    snapshot: RadarSnapshot,
    droneSnapshot: DroneSnapshot = DroneSnapshot(),
    isVisible: Boolean,
    cameraCommand: MapCameraCommand?,
    onIssueCamera: (MapCameraCommand) -> Unit,
    onRequestGpsHome: () -> Unit,
    onSetHomeCoords: (Double, Double, String) -> Unit,
    onChangeMapStyle: (MapTileStyle) -> Unit,
    onForceRefresh: () -> Unit,
    onPointDroneInSky: (DroneDetection) -> Unit = {},
) {
    var pinUnlocked by remember { mutableStateOf(false) }
    var selectedBus by remember { mutableStateOf<BusVehicle?>(null) }
    var selectedFlight by remember { mutableStateOf<FlightItem?>(null) }
    var selectedDrone by remember { mutableStateOf<DroneDetection?>(null) }
    var showLayerMenu by remember { mutableStateOf(false) }

    LaunchedEffect(isVisible) {
        if (!isVisible) {
            showLayerMenu = false
            pinUnlocked = false
        }
    }

    // Keep selected sheet items updated live at 1 Hz
    val liveBus = if (isVisible) selectedBus?.let { sel -> snapshot.buses.firstOrNull { it.id == sel.id } ?: sel } else null
    val liveFlight = if (isVisible) selectedFlight?.let { sel -> snapshot.flights.firstOrNull { it.icao24 == sel.icao24 } ?: sel } else null
    val liveDrone = if (isVisible) selectedDrone?.let { sel -> droneSnapshot.drones.firstOrNull { it.id == sel.id } ?: sel } else null

    val mode = snapshot.config.modoOled
    val showBus = mode != OledMode.SO_AVIOES
    val showAir = mode != OledMode.SO_ONIBUS

    Column(modifier = Modifier.fillMaxSize()) {
        // Adaptive Telemetry Strip: 2 cols (Só Ônibus), 1 full card (Só Aviões), or 3 cols (Ambos)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(RadarColors.Panel)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showBus) {
                CompactDirCard(
                    title = if (mode == OledMode.SO_ONIBUS) "🟠 Vindo NS (>CTR)" else "Vindo NS",
                    accent = RadarColors.Amber,
                    alert = snapshot.dir0Best?.emAlerta == true,
                    dist = snapshot.dir0Best?.let { GeoMath.formatDist(it.distM) } ?: "---",
                    sub = snapshot.dir0Best?.let {
                        if (mode == OledMode.SO_ONIBUS) "${it.prefixo} • ${it.etaMin}m • ${it.velKmh}km/h"
                        else "${it.etaMin}m • ${it.velKmh}km/h"
                    } ?: "Sem ônibus",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        snapshot.dir0Best?.let {
                            onIssueCamera(MapCameraCommand.CenterZoom(it.lat, it.lon, 17.0))
                            selectedBus = it
                        }
                    },
                )
                CompactDirCard(
                    title = if (mode == OledMode.SO_ONIBUS) "🔵 Indo NS (>NS)" else "Indo NS",
                    accent = RadarColors.Cyan,
                    alert = snapshot.dir1Best?.emAlerta == true,
                    dist = snapshot.dir1Best?.let { GeoMath.formatDist(it.distM) } ?: "---",
                    sub = snapshot.dir1Best?.let {
                        if (mode == OledMode.SO_ONIBUS) "${it.prefixo} • ${it.etaMin}m • ${it.velKmh}km/h"
                        else "${it.etaMin}m • ${it.velKmh}km/h"
                    } ?: "Sem ônibus",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        snapshot.dir1Best?.let {
                            onIssueCamera(MapCameraCommand.CenterZoom(it.lat, it.lon, 17.0))
                            selectedBus = it
                        }
                    },
                )
            }
            if (showAir) {
                val fl = snapshot.closestFlight
                CompactDirCard(
                    title = if (mode == OledMode.SO_AVIOES) {
                        "✈️ Avião Mais Próximo (${snapshot.flights.size} voos • até 180 km)"
                    } else {
                        "Avião ✈"
                    },
                    accent = RadarColors.Purple,
                    alert = fl?.emAlerta == true,
                    isPlaneAlert = true,
                    dist = fl?.let {
                        if (mode == OledMode.SO_AVIOES) "${GeoMath.formatDist(it.distM)}  •  ${it.callsign} (${it.icaoType})"
                        else GeoMath.formatDist(it.distM)
                    } ?: "---",
                    sub = fl?.let {
                        if (mode == OledMode.SO_AVIOES) {
                            "Alt ${it.altM}m • ${it.velKmh}km/h • Olhe ${it.dirSigla} ${it.elevDeg}° • ${it.rotaCurta} • ${it.airline}"
                        } else {
                            "${it.callsign} • ${it.dirSigla} ${it.elevDeg}°"
                        }
                    } ?: "Varrendo espaço aéreo RJ...",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        fl?.let {
                            onIssueCamera(MapCameraCommand.CenterZoom(it.lat, it.lon, 12.5))
                            selectedFlight = it
                        }
                    },
                )
            }
        }

        if (pinUnlocked) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF92400E))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Toque em qualquer local do mapa para mover seu Ponto",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { pinUnlocked = false }) {
                    Text("Cancelar", color = RadarColors.OledYellow, fontSize = 12.sp)
                }
            }
        }

        // Main Interactive Map Area
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            RadarMapView(
                snapshot = snapshot,
                droneSnapshot = droneSnapshot,
                isVisible = isVisible,
                pinUnlocked = pinUnlocked,
                cameraCommand = cameraCommand,
                onBusSelected = { selectedBus = it },
                onFlightSelected = { selectedFlight = it },
                onDroneSelected = { selectedDrone = it },
                onHomePicked = { lat, lon ->
                    pinUnlocked = false
                    onSetHomeCoords(lat, lon, "Ponto personalizado (${"%.4f".format(lat)}, ${"%.4f".format(lon)})")
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Floating Map Style Selector (top right)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = { showLayerMenu = true },
                    containerColor = RadarColors.Panel.copy(alpha = 0.92f),
                    contentColor = RadarColors.Cyan,
                ) {
                    Icon(Icons.Default.Layers, contentDescription = "Estilo do Mapa")
                }
                DropdownMenu(
                    expanded = showLayerMenu,
                    onDismissRequest = { showLayerMenu = false },
                ) {
                    MapTileStyle.entries.forEach { style ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    style.label,
                                    fontWeight = if (style == snapshot.config.mapStyle) FontWeight.Bold else FontWeight.Normal,
                                    color = if (style == snapshot.config.mapStyle) RadarColors.Cyan else RadarColors.Text,
                                )
                            },
                            onClick = {
                                showLayerMenu = false
                                onChangeMapStyle(style)
                            },
                        )
                    }
                }
            }

            // Compact Floating Legend (top left) adapted to active mode
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(RadarColors.Bg.copy(alpha = 0.82f))
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (showBus) {
                    LegendRow(RadarColors.Amber, "Vindo NS (>CTR)")
                    LegendRow(RadarColors.Cyan, "Indo NS (>NS)")
                }
                if (showAir) {
                    LegendRow(RadarColors.Magenta, "Avião ADS-B (≤180 km)")
                    LegendRow(RadarColors.Purple, "Raio ${"%.1f".format(snapshot.config.alertaAviaoM / 1000.0)} km")
                }
                if (droneSnapshot.config.showOnMap && droneSnapshot.drones.isNotEmpty()) {
                    LegendRow(Color(0xFF10B981), "Drone Remote ID (${droneSnapshot.drones.size})")
                }
            }

            // Bottom Floating Action Chips
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MapChipButton("🏠 Ponto") {
                    onIssueCamera(MapCameraCommand.CenterZoom(snapshot.config.homeLat, snapshot.config.homeLon, 16.0))
                }
                MapChipButton("📍 Meu GPS", containerColor = Color(0xFF0E7490)) {
                    onRequestGpsHome()
                }
                if (showBus) {
                    MapChipButton("🔍 1 km") {
                        onIssueCamera(MapCameraCommand.CenterZoom(snapshot.config.homeLat, snapshot.config.homeLon, 15.0))
                    }
                }
                if (showAir) {
                    MapChipButton("✈ Céu Rio", containerColor = Color(0xFF6B21A8)) {
                        onIssueCamera(
                            MapCameraCommand.FitAirAlertCircle(
                                snapshot.config.homeLat,
                                snapshot.config.homeLon,
                                snapshot.config.alertaAviaoM,
                            )
                        )
                    }
                }
                MapChipButton("🗺 Enquadrar") {
                    onIssueCamera(MapCameraCommand.FitActiveTargets())
                }
                MapChipButton(
                    if (pinUnlocked) "🔓 Tocando..." else "📌 Mover",
                    containerColor = if (pinUnlocked) Color(0xFFB45309) else RadarColors.Panel.copy(alpha = 0.92f),
                ) {
                    pinUnlocked = !pinUnlocked
                }
                MapChipButton("↻ Sync") {
                    onForceRefresh()
                }
            }
        }
    }

    // Bus Details Bottom Sheet
    if (liveBus != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedBus = null },
            containerColor = RadarColors.Panel,
            contentColor = RadarColors.Text,
        ) {
            BusDetailSheet(bus = liveBus)
        }
    }

    // Flight Details Bottom Sheet
    if (liveFlight != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedFlight = null },
            containerColor = RadarColors.Panel,
            contentColor = RadarColors.Text,
        ) {
            FlightDetailSheet(flight = liveFlight)
        }
    }

    // Drone Details Bottom Sheet
    if (liveDrone != null) {
        DroneDetailSheet(
            drone = liveDrone,
            onDismiss = { selectedDrone = null },
            onPointSky = {
                selectedDrone = null
                onPointDroneInSky(liveDrone)
            },
        )
    }
}

@Composable
private fun CompactDirCard(
    title: String,
    accent: Color,
    alert: Boolean,
    dist: String,
    sub: String,
    modifier: Modifier = Modifier,
    isPlaneAlert: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        alert && isPlaneAlert -> RadarColors.CardAlertPlane
        alert -> RadarColors.CardAlertBus
        else -> RadarColors.Card
    }
    val border = when {
        alert && isPlaneAlert -> RadarColors.Magenta
        alert -> RadarColors.Red
        else -> accent.copy(alpha = 0.6f)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.2.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(title, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(dist, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = RadarColors.Text, maxLines = 1)
        Text(sub, fontSize = 10.sp, color = RadarColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LegendRow(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(label, fontSize = 10.sp, color = RadarColors.Text)
    }
}

@Composable
private fun MapChipButton(
    label: String,
    containerColor: Color = RadarColors.Panel.copy(alpha = 0.92f),
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        border = androidx.compose.foundation.BorderStroke(1.dp, RadarColors.Border),
        shadowElevation = 4.dp,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun BusDetailSheet(bus: BusVehicle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "🚌 Linha ${bus.linha} • ${bus.prefixo}",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = RadarColors.Text,
            )
            if (bus.emAlerta) {
                Surface(color = RadarColors.Red, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        if (bus.urgente) "URGENTE" else "ALERTA",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Text(bus.sentidoNome, color = if (bus.directionId == 0) RadarColors.AmberSoft else RadarColors.Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        HorizontalDivider(color = RadarColors.Border)
        DetailRow("Distância estimada (1 Hz)", GeoMath.formatDist(bus.distM, bus.recemPassou))
        DetailRow("Último GPS bruto (há ${bus.idadeS}s)", "${GeoMath.formatDist(bus.rawDistM)} (+${bus.avancoM}m comp.)")
        DetailRow("Velocidade / Média pista", "${bus.velKmh} km/h  (média ${bus.velMediaKmh} km/h)")
        DetailRow("Status / Previsão", "${bus.tendencia}" + if (bus.etaMin > 0) " • ETA ${bus.etaMin} min" else "")
        DetailRow("Map-Matching / Sinal", (if (bus.onCorridor) "Encaixado na pista" else "GPS livre") + " • ${bus.hora}")
    }
}

@Composable
private fun FlightDetailSheet(flight: FlightItem) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("✈️ ${flight.callsign}", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = RadarColors.Text)
                Text(flight.airline, fontSize = 13.sp, color = RadarColors.Purple, fontWeight = FontWeight.SemiBold)
            }
            Surface(color = Color(0xFF4C1D95), shape = RoundedCornerShape(10.dp)) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("OLHE PARA", fontSize = 9.sp, color = Color(0xFFE9D5FF))
                    Text("${flight.dirSigla} • ${flight.elevDeg}°", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = RadarColors.OledYellow)
                }
            }
        }
        HorizontalDivider(color = RadarColors.Border)
        DetailRow("Aeronave", "${flight.modelo}" + if (flight.reg.isNotEmpty()) " (${flight.reg})" else "")
        DetailRow("Rota", flight.rotaLonga)
        DetailRow("Distância horizontal", GeoMath.formatDist(flight.distM))
        DetailRow("Altitude", "${flight.altM} m (${flight.altFt} ft) • ${flight.vTrend}")
        DetailRow("Velocidade / Rumo", "${flight.velKmh} km/h • ${flight.track.toInt()}°")
        DetailRow("Direção no céu", "${flight.dirNome} (${flight.dirSigla}) a ${flight.elevDeg}° acima do horizonte")
        DetailRow("Fonte ADS-B", "${flight.fonte} • sinal há ${flight.idadeS}s")
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 12.5.sp, color = RadarColors.Muted)
        Spacer(Modifier.width(12.dp))
        Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = RadarColors.Text)
    }
}
