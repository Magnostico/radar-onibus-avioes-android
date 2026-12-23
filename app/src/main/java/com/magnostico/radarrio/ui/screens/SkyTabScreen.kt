package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material.icons.filled.Refresh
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
import com.magnostico.radarrio.ui.components.InstrumentBadge
import com.magnostico.radarrio.ui.components.SkyEventDetailSheet
import com.magnostico.radarrio.ui.components.VisibilityScorePill
import com.magnostico.radarrio.ui.components.visibilityColor
import com.magnostico.radarrio.ui.theme.RadarColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val SKY_HM = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun SkyTabScreen(
    snapshot: SkySnapshot,
    trackedSatellites: List<com.magnostico.radarrio.engine.sky.Sgp4Propagator.TleRecord>,
    flights: List<FlightItem> = emptyList(),
    drones: List<DroneDetection> = emptyList(),
    externalPointTargetId: String? = null,
    onExternalTargetConsumed: () -> Unit = {},
    onSelectInstrument: (SkyInstrument) -> Unit,
    onToggleWatchEvent: (SkyEventItem) -> Unit,
    onRequestGpsLocation: () -> Unit,
    onPickLocationOnMap: () -> Unit,
    onForceRefresh: () -> Unit,
    onUpdateSkyConfig: ((SkyConfig) -> SkyConfig) -> Unit,
) {
    var subTab by remember { mutableIntStateOf(0) } // 0=Hoje à noite, 1=Agenda 7 dias, 2=Apontar
    var selectedEvent by remember { mutableStateOf<SkyEventItem?>(null) }
    var pointTargetId by remember { mutableStateOf<String?>(null) }
    var showAlertsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(externalPointTargetId) {
        if (externalPointTargetId != null) {
            pointTargetId = externalPointTargetId
            subTab = 2
            onExternalTargetConsumed()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RadarColors.Bg),
    ) {
        // Sub-tab bar + Instrument selector
        Surface(color = RadarColors.Panel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Location & Weather compact strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "✨ Modo Céu (Qualquer Local)",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = RadarColors.Text,
                        )
                        Text(
                            snapshot.observerLabel.ifBlank {
                                "${"%.3f".format(snapshot.observerLat)}, ${"%.3f".format(snapshot.observerLon)}"
                            },
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        IconButton(
                            onClick = { showAlertsSheet = true },
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (snapshot.skyConfig.alertsEnabled) Color(0xFF172554) else RadarColors.Card),
                        ) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                "Alertas do Céu",
                                tint = if (snapshot.skyConfig.alertsEnabled) RadarColors.Green else RadarColors.Muted,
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
                        IconButton(
                            onClick = onForceRefresh,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(RadarColors.Card),
                        ) {
                            Icon(Icons.Default.Refresh, "Atualizar", tint = RadarColors.Text, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Sub-tabs: Hoje | 7 Dias | Apontar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(RadarColors.Bg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SkySubTabPill("🌙 Hoje à noite", subTab == 0, Modifier.weight(1f)) { subTab = 0 }
                    SkySubTabPill("📅 7 Dias", subTab == 1, Modifier.weight(1f)) { subTab = 1 }
                    SkySubTabPill("🧭 Apontar", subTab == 2, Modifier.weight(1f)) { subTab = 2 }
                }

                // Instrument Filter (Olho nu / Binóculo / Telescópio)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SkyInstrument.entries.forEach { inst ->
                        val active = snapshot.skyConfig.instrument == inst
                        val iconPrefix = when (inst) {
                            SkyInstrument.NAKED_EYE -> "👁 "
                            SkyInstrument.BINOCULARS -> "🔭 "
                            SkyInstrument.TELESCOPE -> "🪐 "
                        }
                        FilterChip(
                            selected = active,
                            onClick = { onSelectInstrument(inst) },
                            label = {
                                Text(
                                    "$iconPrefix${inst.shortLabel}",
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Main content area
        when (subTab) {
            0 -> TonightSkyList(
                snapshot = snapshot,
                onEventClick = { selectedEvent = it },
                onToggleWatch = onToggleWatchEvent,
                onOpenAlertsSettings = { showAlertsSheet = true },
            )
            1 -> SkyAgenda7DaysList(
                snapshot = snapshot,
                onEventClick = { selectedEvent = it },
                onToggleWatch = onToggleWatchEvent,
            )
            2 -> SkyPointScreen(
                snapshot = snapshot,
                trackedSatellites = trackedSatellites,
                flights = flights,
                drones = drones,
                initialTargetId = pointTargetId,
            )
        }
    }

    selectedEvent?.let { ev ->
        val liveEv = snapshot.tonightEvents.firstOrNull { it.id == ev.id }
            ?: snapshot.agendaDays.asSequence().flatMap { it.events.asSequence() }.firstOrNull { it.id == ev.id }
            ?: ev
        SkyEventDetailSheet(
            event = liveEv,
            onDismiss = { selectedEvent = null },
            onToggleRemind = { onToggleWatchEvent(it) },
            onPointToTarget = { targetEv ->
                pointTargetId = mapEventToPointTargetId(targetEv)
                subTab = 2
            },
        )
    }

    if (showAlertsSheet) {
        SkyAlertsConfigSheet(
            snapshot = snapshot,
            onDismiss = { showAlertsSheet = false },
            onUpdateSkyConfig = onUpdateSkyConfig,
        )
    }
}

@Composable
private fun SkySubTabPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) Color(0xFF1E3A8A) else Color.Transparent,
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, RadarColors.Cyan) else null,
    ) {
        Box(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (selected) Color.White else RadarColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TonightSkyList(
    snapshot: SkySnapshot,
    onEventClick: (SkyEventItem) -> Unit,
    onToggleWatch: (SkyEventItem) -> Unit,
    onOpenAlertsSettings: () -> Unit,
) {
    val zoneId = ZoneId.systemDefault()
    val nowMs = System.currentTimeMillis()
    val nowWeather = snapshot.weather.atEpochMs(nowMs)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1) Cloud & Weather Summary Card
        item(key = "weather_card") {
            SkyWeatherCard(snapshot = snapshot, nowWeather = nowWeather, nowMs = nowMs)
        }

        // 2) Sun & Twilights Summary Card
        item(key = "sun_card") {
            SunTwilightSummaryCard(sun = snapshot.sun, zoneId = zoneId)
        }

        // 2.5) Satellites TLE & Smart Alerts Status Strip
        item(key = "sat_alert_strip") {
            val tleAge = if (snapshot.tleUpdatedAtMs > 0L) {
                val hrs = ((nowMs - snapshot.tleUpdatedAtMs) / 3600_000L).coerceAtLeast(0L)
                if (hrs == 0L) "TLE agora" else "TLE há ${hrs}h"
            } else {
                snapshot.tleError.ifBlank { "Carregando TLE..." }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
                    .clickable { onOpenAlertsSettings() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "🛰 ${snapshot.tleCount} sats ($tleAge) • ${snapshot.satellitePasses.size} passagens/7d",
                    fontSize = 11.sp,
                    color = RadarColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (snapshot.skyConfig.alertsEnabled) "🔔 ${snapshot.scheduledAlertCount} avisos" else "🔕 Off",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (snapshot.skyConfig.alertsEnabled) RadarColors.Green else RadarColors.Muted,
                )
            }
        }

        // 3) Section header
        item(key = "tonight_header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Linha do Tempo de Hoje à Noite",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RadarColors.Cyan,
                )
                Text(
                    "${snapshot.tonightEvents.size} itens",
                    fontSize = 11.sp,
                    color = RadarColors.Muted,
                )
            }
        }

        // 4) Events timeline
        items(snapshot.tonightEvents, key = { it.id }) { ev ->
            SkyEventCard(
                event = ev,
                zoneId = zoneId,
                onClick = { onEventClick(ev) },
                onQuickRemind = { onToggleWatch(ev) },
            )
        }
    }
}

@Composable
private fun SkyWeatherCard(
    snapshot: SkySnapshot,
    nowWeather: SkyWeatherHour?,
    nowMs: Long,
) {
    val cloudPct = nowWeather?.cloudCoverPct
    val cloudColor = when {
        cloudPct == null -> RadarColors.Muted
        cloudPct <= 25 -> RadarColors.Green
        cloudPct <= 60 -> RadarColors.Amber
        else -> RadarColors.Red
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RadarColors.Panel)
            .border(1.dp, cloudColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Cloud, null, tint = cloudColor, modifier = Modifier.size(18.dp))
                Text(
                    if (cloudPct != null) "Nuvens agora: $cloudPct%" else "Previsão de nuvens indisponível",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = RadarColors.Text,
                )
            }
            Text(
                "Open-Meteo • ${snapshot.weather.ageLabel(nowMs)}",
                fontSize = 10.sp,
                color = RadarColors.Muted,
            )
        }
        if (nowWeather != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Baixas ${nowWeather.cloudLowPct}%", fontSize = 11.sp, color = RadarColors.Muted)
                Text("Médias ${nowWeather.cloudMidPct}%", fontSize = 11.sp, color = RadarColors.Muted)
                Text("Altas ${nowWeather.cloudHighPct}%", fontSize = 11.sp, color = RadarColors.Muted)
                Text("Chuva ${nowWeather.precipProbPct}%", fontSize = 11.sp, color = RadarColors.Cyan)
            }
            Text(
                "Umidade ${nowWeather.humidityPct}% • Vento ${nowWeather.windKmh.roundToInt()} km/h" +
                    if (snapshot.weather.fromCache) " • Cache offline" else "",
                fontSize = 11.sp,
                color = RadarColors.Muted,
            )
        } else if (snapshot.weather.error.isNotBlank()) {
            Text(snapshot.weather.error, fontSize = 11.sp, color = RadarColors.Amber)
        }
    }
}

@Composable
private fun SunTwilightSummaryCard(
    sun: SunTwilightInfo,
    zoneId: ZoneId,
) {
    fun fmt(ms: Long?): String = if (ms == null) "--:--" else Instant.ofEpochMilli(ms).atZone(zoneId).format(SKY_HM)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RadarColors.Panel)
            .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "☀ ${sun.skyDarknessLabel}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                color = RadarColors.AmberSoft,
            )
            Text(
                "Sol ${sun.currentSunAltDeg.roundToInt()}°",
                fontSize = 11.sp,
                color = RadarColors.Muted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MiniTimeCol("Pôr do Sol", fmt(sun.sunsetMs), RadarColors.Amber)
            MiniTimeCol("H. Dourada", fmt(sun.goldenHourStartMs), RadarColors.AmberSoft)
            MiniTimeCol("H. Azul", fmt(sun.blueHourStartMs), RadarColors.Cyan)
            MiniTimeCol("Escuro -18°", fmt(sun.astroDuskMs), RadarColors.Purple)
            MiniTimeCol("Nascer", fmt(sun.nextSunriseMs), RadarColors.Text)
        }
    }
}

@Composable
private fun MiniTimeCol(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 9.5.sp, color = RadarColors.Muted)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = color)
    }
}

@Composable
fun SkyEventCard(
    event: SkyEventItem,
    zoneId: ZoneId,
    onClick: () -> Unit,
    onQuickRemind: () -> Unit,
) {
    val borderCol = event.visibility?.let { visibilityColor(it.tier).copy(alpha = 0.55f) } ?: RadarColors.Border
    val timeStr = Instant.ofEpochMilli(event.peakMs).atZone(zoneId).format(SKY_HM)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RadarColors.Card)
            .border(1.dp, borderCol, RoundedCornerShape(12.dp))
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = timeStr,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = RadarColors.Cyan,
                    )
                    Text(
                        text = event.title,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = RadarColors.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (event.isWatched) {
                    Icon(
                        Icons.Default.NotificationsActive,
                        contentDescription = "Alerta ativo",
                        tint = RadarColors.Green,
                        modifier = Modifier.size(16.dp),
                    )
                }
                event.visibility?.let { VisibilityScorePill(it) }
            }
        }

        Text(
            text = event.subtitle,
            fontSize = 12.sp,
            color = if (event.visibility?.blockedByClouds == true) RadarColors.Red else RadarColors.Text.copy(alpha = 0.9f),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InstrumentBadge(event.recommendedInstrument)
                if (event.azimuthDeg != null && event.elevationDeg != null) {
                    val (sigla, _) = GeoMath.compassDir(event.azimuthDeg)
                    val dirText = if (event.endAzimuthDeg != null) {
                        val (endSigla, _) = GeoMath.compassDir(event.endAzimuthDeg)
                        "🧭 $sigla→$endSigla • ${event.elevationDeg.roundToInt()}°"
                    } else {
                        "🧭 $sigla • ${event.elevationDeg.roundToInt()}°"
                    }
                    Text(
                        dirText,
                        fontSize = 11.sp,
                        color = RadarColors.Muted,
                    )
                }
                event.magnitude?.let { m ->
                    Text(
                        "mag ${"%.1f".format(m)}",
                        fontSize = 11.sp,
                        color = RadarColors.Muted,
                    )
                }
            }
            if (event.canRemind && !event.isInfoOnly) {
                Text(
                    if (event.isWatched) "✓ Avisar" else "+ Me avise",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (event.isWatched) RadarColors.Green else RadarColors.Cyan,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onQuickRemind() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkyAlertsConfigSheet(
    snapshot: SkySnapshot,
    onDismiss: () -> Unit,
    onUpdateSkyConfig: ((SkyConfig) -> SkyConfig) -> Unit,
) {
    val cfg = snapshot.skyConfig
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
                "🔔 Alertas Inteligentes do Céu",
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                color = RadarColors.Text,
            )
            Text(
                "Reavalia a previsão de nuvens minutos antes do evento: se encobrir, o aviso é cancelado automaticamente.",
                fontSize = 12.sp,
                color = RadarColors.Muted,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Avisos automáticos de bons eventos", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text("${snapshot.scheduledAlertCount} avisos agendados (WorkManager)", fontSize = 11.sp, color = RadarColors.Cyan)
                }
                Switch(
                    checked = cfg.alertsEnabled,
                    onCheckedChange = { enabled -> onUpdateSkyConfig { it.copy(alertsEnabled = enabled) } },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Modo silencioso à noite", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text("Envia só notificação visual sem som nem vibração", fontSize = 11.sp, color = RadarColors.Muted)
                }
                Switch(
                    checked = cfg.silentNightAlerts,
                    onCheckedChange = { silent -> onUpdateSkyConfig { it.copy(silentNightAlerts = silent) } },
                )
            }

            // Lead time selector (5 / 10 / 15 / 30 min)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Avisar com antecedência:", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = RadarColors.Text)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 10, 15, 30).forEach { mins ->
                        FilterChip(
                            selected = cfg.alertLeadMinutes == mins,
                            onClick = { onUpdateSkyConfig { it.copy(alertLeadMinutes = mins) } },
                            label = { Text("${mins} min", fontSize = 11.5.sp) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Minimum visibility score threshold (5..9)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Nota mínima de visibilidade: ${cfg.alertMinScore}/10",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = RadarColors.Text,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 6, 7, 8, 9).forEach { sc ->
                        FilterChip(
                            selected = cfg.alertMinScore == sc,
                            onClick = { onUpdateSkyConfig { it.copy(alertMinScore = sc) } },
                            label = { Text("$sc+", fontSize = 11.5.sp) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Anti-spam cap
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Limite anti-spam por noite: máx. ${cfg.maxAlertsPerNight} avisos",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = RadarColors.Text,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(2, 3, 4, 6).forEach { cap ->
                        FilterChip(
                            selected = cfg.maxAlertsPerNight == cap,
                            onClick = { onUpdateSkyConfig { it.copy(maxAlertsPerNight = cap) } },
                            label = { Text("$cap/noite", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun mapEventToPointTargetId(ev: SkyEventItem): String? = when (ev.kind) {
    SkyEventKind.MOON -> "moon"
    SkyEventKind.SUNSET, SkyEventKind.TWILIGHT, SkyEventKind.GOLDEN_BLUE_HOUR -> "sun"
    SkyEventKind.PLANET -> {
        val parts = ev.id.split("_")
        val planetId = parts.firstOrNull { it in setOf("mercury", "venus", "mars", "jupiter", "saturn", "uranus", "neptune") }
        planetId?.let { "planet_$it" }
    }
    SkyEventKind.SATELLITE -> {
        // Event id format: sat_<noradId>_<minute>
        val parts = ev.id.split("_")
        if (parts.size >= 2) "sat_${parts[1]}" else null
    }
    else -> null
}


