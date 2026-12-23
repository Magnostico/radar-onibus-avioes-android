package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.magnostico.radarrio.ui.theme.RadarColors
import kotlin.math.roundToInt

private val DroneEmerald = Color(0xFF10B981)
private val DroneTeal = Color(0xFF14B8A6)

@Composable
fun DronesTabScreen(
    snapshot: DroneSnapshot,
    observerLabel: String,
    onRequestPermissions: () -> Unit,
    onOpenWifiThrottleSettings: () -> Unit,
    onRequestGpsLocation: () -> Unit,
    onPickLocationOnMap: () -> Unit,
    onUpdateConfig: ((DroneConfig) -> DroneConfig) -> Unit,
    onFocusDroneOnMap: (DroneDetection) -> Unit,
    onPointDroneInSky: (DroneDetection) -> Unit,
) {
    var selectedDrone by remember { mutableStateOf<DroneDetection?>(null) }
    var showAlertSettings by remember { mutableStateOf(false) }

    val sc = snapshot.scanner
    val missingAnyPerm = !sc.hasBluetoothPermission || !sc.hasLocationPermission || !sc.hasNearbyWifiPermission

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RadarColors.Bg),
    ) {
        // Compact header strip matching Sky & Radar AMOLED aesthetic
        Surface(color = RadarColors.Panel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "🛸 Drones (Remote ID)",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = RadarColors.Text,
                            )
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (sc.scanning) DroneEmerald else RadarColors.Amber),
                            )
                        }
                        Text(
                            observerLabel.ifBlank { "Localização local do aparelho" },
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showAlertSettings = true },
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (snapshot.config.alertsEnabled) Color(0xFF064E3B) else RadarColors.Card),
                        ) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                "Alertas de Drone",
                                tint = if (snapshot.config.alertsEnabled) DroneEmerald else RadarColors.Muted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = onRequestGpsLocation,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(RadarColors.Card),
                        ) {
                            Icon(Icons.Default.MyLocation, "Meu GPS", tint = RadarColors.Cyan, modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = onPickLocationOnMap,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(RadarColors.Card),
                        ) {
                            Icon(Icons.Default.PinDrop, "Escolher no mapa", tint = RadarColors.Amber, modifier = Modifier.size(18.dp))
                        }
                        Switch(
                            checked = snapshot.config.scanningEnabled,
                            onCheckedChange = { enabled -> onUpdateConfig { it.copy(scanningEnabled = enabled) } },
                        )
                    }
                }

                // Active transport status pills (BT4/BT5 LR, Wi-Fi Beacon, Wi-Fi NAN)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TransportBadge(
                        label = if (sc.bt5LongRangeSupported) "BT4+BT5 LR" else "BT4",
                        active = sc.btActive,
                        modifier = Modifier.weight(1f),
                    )
                    TransportBadge(
                        label = "Wi-Fi Beacon",
                        active = sc.wifiBeaconActive,
                        modifier = Modifier.weight(1f),
                    )
                    TransportBadge(
                        label = if (sc.wifiNanSupported) "Wi-Fi NAN" else "NAN indispon.",
                        active = sc.wifiNanActive,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1) Plain-language permissions explanation card (degrades gracefully if only BT or Wi-Fi granted)
            if (missingAnyPerm) {
                item(key = "perm_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E293B))
                            .border(1.dp, RadarColors.Amber.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "🔐 Permissões para escuta passiva Remote ID",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = RadarColors.AmberSoft,
                        )
                        Text(
                            "• Bluetooth: escuta sinais públicos OpenDroneID (BT4 e BT5 Long Range) sem parear.\n" +
                                "• Localização / Wi-Fi próximo: exigido pelo Android para ler Beacons Wi-Fi e Wi-Fi NAN e calcular distância/direção.\n" +
                                "• Tudo fica só no seu aparelho — se negar alguma, o app funciona no modo reduzido com o que estiver liberado.",
                            fontSize = 11.5.sp,
                            color = RadarColors.Text.copy(alpha = 0.9f),
                        )
                        Button(
                            onClick = onRequestPermissions,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RadarColors.Cyan,
                                contentColor = Color(0xFF041422),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Conceder permissões", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                    }
                }
            }

            // 2) Latest proximity alert banner if recent (< 5 min)
            snapshot.lastAlert?.let { al ->
                if ((System.currentTimeMillis() - al.timestampMs) < 5L * 60_000L) {
                    item(key = "last_alert_banner") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF064E3B))
                                .border(1.dp, DroneEmerald, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Default.Radar, null, tint = DroneEmerald, modifier = Modifier.size(18.dp))
                            Text(
                                "Alerta próximo: ${al.messagePt}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            // 3) Section header
            item(key = "list_hdr") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Drones por perto (${snapshot.drones.size})",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DroneTeal,
                    )
                    Text(
                        "Raio alerta: ${snapshot.config.alertRadiusM} m",
                        fontSize = 11.sp,
                        color = RadarColors.Muted,
                        modifier = Modifier.clickable { showAlertSettings = true },
                    )
                }
            }

            // 4) Honest empty state OR live sorted list
            if (snapshot.drones.isEmpty()) {
                item(key = "empty_drones") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(RadarColors.Panel)
                            .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Nenhum drone com Remote ID detectado por perto",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = RadarColors.Text,
                        )
                        Text(
                            sc.statusMessage,
                            fontSize = 11.5.sp,
                            color = DroneTeal,
                        )
                        Text(
                            "Alcance típico: centenas de metros até ~1 km em área aberta. Apenas drones que transmitem o sinal público aberto OpenDroneID (muitos modelos DJI e importados recentes) aparecem — drones caseiros, FPV montados ou modelos antigos sem Remote ID não são detectáveis por Bluetooth/Wi-Fi.",
                            fontSize = 11.5.sp,
                            color = RadarColors.Muted,
                        )
                    }
                }
            } else {
                items(snapshot.drones, key = { it.id }) { drone ->
                    DroneListCard(
                        drone = drone,
                        onClick = { selectedDrone = drone },
                        onFocusMap = { onFocusDroneOnMap(drone) },
                        onPointSky = { onPointDroneInSky(drone) },
                    )
                }
            }

            // 5) Discreet Android Wi-Fi scan throttling hint + optional Developer Options shortcut
            item(key = "wifi_throttle_hint") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(RadarColors.Panel)
                        .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        "💡 Dica opcional: limitação de busca Wi-Fi do Android",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = RadarColors.Cyan,
                    )
                    Text(
                        "O Android limita varreduras Wi-Fi em segundo plano (4 a cada 2 min), o que pode atrasar pacotes Wi-Fi Beacon. A escuta Bluetooth 4/5 continua em tempo real. Se quiser melhorar Wi-Fi Beacon, você pode desativar 'Limitação de busca de Wi-Fi' nas Opções do desenvolvedor (opcional).",
                        fontSize = 10.5.sp,
                        color = RadarColors.Muted,
                    )
                    TextButton(
                        onClick = onOpenWifiThrottleSettings,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    ) {
                        Text("Abrir Opções do desenvolvedor →", fontSize = 11.sp, color = RadarColors.Cyan)
                    }
                }
            }

            // 6) Discreet passive-only privacy note
            item(key = "privacy_note") {
                Text(
                    "🔒 Escuta 100% passiva e local (padrão aberto ASTM F3411 / OpenDroneID). Nenhum dado sai do aparelho e apenas os últimos 4 caracteres do número de série são exibidos.",
                    fontSize = 10.5.sp,
                    color = RadarColors.Muted,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }

    selectedDrone?.let { sel ->
        val live = snapshot.drones.firstOrNull { it.id == sel.id } ?: sel
        DroneDetailSheet(
            drone = live,
            onDismiss = { selectedDrone = null },
            onFocusMap = {
                selectedDrone = null
                onFocusDroneOnMap(live)
            },
            onPointSky = {
                selectedDrone = null
                onPointDroneInSky(live)
            },
        )
    }

    if (showAlertSettings) {
        DroneAlertsConfigSheet(
            config = snapshot.config,
            onDismiss = { showAlertSettings = false },
            onUpdateConfig = onUpdateConfig,
        )
    }
}

@Composable
private fun TransportBadge(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg = if (active) Color(0xFF064E3B) else RadarColors.Bg
    val border = if (active) DroneEmerald else RadarColors.Border
    val fg = if (active) Color(0xFF6EE7B7) else RadarColors.Muted
    Surface(
        modifier = modifier,
        color = bg,
        shape = RoundedCornerShape(7.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (active) DroneEmerald else RadarColors.Muted.copy(alpha = 0.5f)),
            )
            Spacer(Modifier.width(5.dp))
            Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DroneListCard(
    drone: DroneDetection,
    onClick: () -> Unit,
    onFocusMap: () -> Unit,
    onPointSky: () -> Unit,
) {
    val accent = when {
        drone.signalLost -> RadarColors.Muted
        drone.inAlertRadius -> DroneEmerald
        else -> DroneTeal
    }
    val distText = drone.distM?.let { GeoMath.formatDist(it) } ?: "Sem GPS"
    val altText = drone.displayAltitudeM?.let { "alt ${it} m" } ?: "alt --"
    val spdText = drone.speedMs?.let { "${"%.1f".format(it)} m/s" } ?: "-- m/s"
    val dirText = if (drone.elevDeg != null) "${drone.dirSigla} ${drone.elevDeg}°" else drone.dirSigla

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (drone.inAlertRadius && !drone.signalLost) Color(0xFF0A2420) else RadarColors.Card)
            .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "🛸 ${drone.displayLabel}",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (drone.signalLost) RadarColors.Muted else RadarColors.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${drone.status.labelPt} • ${drone.transport.label} • ${drone.rssiDbm} dBm • há ${drone.ageSec}s",
                    fontSize = 11.sp,
                    color = RadarColors.Muted,
                )
            }
            Surface(
                color = accent.copy(alpha = 0.18f),
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    if (drone.signalLost) "Sinal perdido" else distText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = accent,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        Text(
            "Dist $distText • $altText • $spdText • 🧭 $dirText" +
                if (drone.selfIdText.isNotBlank()) " • ${drone.selfIdText}" else "",
            fontSize = 12.sp,
            color = RadarColors.Text.copy(alpha = 0.92f),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (drone.lat != null && drone.lon != null) {
                OutlinedButton(
                    onClick = onFocusMap,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    Text("🗺 Ver no Mapa", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onPointSky,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    Text("🧭 Ver no Céu", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DroneDetailSheet(
    drone: DroneDetection,
    onDismiss: () -> Unit,
    onFocusMap: (() -> Unit)? = null,
    onPointSky: (() -> Unit)? = null,
) {
    val trackedStr = if (drone.trackedSec >= 60) {
        "${drone.trackedSec / 60}m ${drone.trackedSec % 60}s"
    } else {
        "${drone.trackedSec}s"
    }
    val rows = buildList {
        add("Série (parcial)" to drone.maskedSerial)
        add("Tipo / Status" to "${drone.uaType.labelPt} • ${drone.status.labelPt}")
        add("Distância" to (drone.distM?.let { GeoMath.formatDist(it) } ?: "Indisponível"))
        add("Direção / Elevação" to if (drone.elevDeg != null) "${drone.dirSigla} (${drone.dirNome}) • ${drone.elevDeg}°" else "${drone.dirSigla} (${drone.dirNome})")
        add("Altitude (exibida)" to (drone.displayAltitudeM?.let { "$it m" } ?: "--"))
        drone.altitudeGeoM?.let { add("Altitude geodésica" to "${it.roundToInt()} m") }
        add("Velocidade" to (drone.speedMs?.let { "${"%.1f".format(it)} m/s (${(it * 3.6).roundToInt()} km/h)" } ?: "--"))
        drone.verticalSpeedMs?.let { add("Velocidade vertical" to "${"%.1f".format(it)} m/s") }
        add("Rumo" to (drone.trackDeg?.let { "${it.roundToInt()}° (${GeoMath.compassDir(it).second})" } ?: "--"))
        if (drone.pilotLat != null && drone.pilotLon != null) {
            add(drone.pilotLocationTypeLabel to "${"%.5f".format(drone.pilotLat)}, ${"%.5f".format(drone.pilotLon)}")
        } else {
            add("Posição do piloto" to "Não transmitida")
        }
        if (drone.selfIdText.isNotBlank()) add("Self-ID" to drone.selfIdText)
        add("Sinal / Transporte" to "${drone.rssiDbm} dBm (${drone.transport.label})")
        add("Último pacote" to if (drone.signalLost) "Sinal perdido (há ${drone.ageSec}s)" else "há ${drone.ageSec}s")
        add("Acompanhado há" to trackedStr)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = RadarColors.Panel,
        contentColor = RadarColors.Text,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "🛸 ${drone.displayLabel}",
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                color = DroneEmerald,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(RadarColors.Card)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rows.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(k, fontSize = 12.sp, color = RadarColors.Muted, modifier = Modifier.weight(0.46f))
                        Text(v, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RadarColors.Text, modifier = Modifier.weight(0.54f))
                    }
                }
            }
            if (drone.lat != null && drone.lon != null && (onFocusMap != null || onPointSky != null)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onFocusMap != null) {
                        Button(
                            onClick = onFocusMap,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = DroneEmerald, contentColor = Color(0xFF032219)),
                        ) {
                            Text("🗺 Focar no Mapa", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                    }
                    if (onPointSky != null) {
                        OutlinedButton(onClick = onPointSky, modifier = Modifier.weight(1f)) {
                            Text("🧭 Apontar no Céu", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DroneAlertsConfigSheet(
    config: DroneConfig,
    onDismiss: () -> Unit,
    onUpdateConfig: ((DroneConfig) -> DroneConfig) -> Unit,
) {
    var radiusSlider by remember(config.alertRadiusM) { mutableFloatStateOf(config.alertRadiusM.toFloat()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = RadarColors.Panel,
        contentColor = RadarColors.Text,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "🛸 Alertas e Camadas de Drones",
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                color = RadarColors.Text,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Avisar drone próximo", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text("Avisa 1 vez ao detectar novo drone no raio (não repete)", fontSize = 11.sp, color = RadarColors.Muted)
                }
                Switch(
                    checked = config.alertsEnabled,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(alertsEnabled = v) } },
                )
            }

            Column {
                Text(
                    "Raio de alerta: ${radiusSlider.roundToInt()} m",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DroneTeal,
                )
                Slider(
                    value = radiusSlider,
                    onValueChange = { radiusSlider = it },
                    onValueChangeFinished = {
                        val snapped = ((radiusSlider / 50f).roundToInt() * 50).coerceIn(100, 1500)
                        onUpdateConfig { it.copy(alertRadiusM = snapped) }
                    },
                    valueRange = 100f..1500f,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Alerta silencioso", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text("Mostra só aviso visual, sem som ou vibração", fontSize = 11.sp, color = RadarColors.Muted)
                }
                Switch(
                    checked = config.silentAlerts,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(silentAlerts = v) } },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Mostrar drones no Mapa", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Switch(
                    checked = config.showOnMap,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(showOnMap = v) } },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Mostrar drones no 'Aponte o celular'", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Switch(
                    checked = config.showInSkyView,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(showInSkyView = v) } },
                )
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}
