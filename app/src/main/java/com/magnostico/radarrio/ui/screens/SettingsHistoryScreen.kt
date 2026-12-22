package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.ui.theme.RadarColors
import kotlin.math.roundToInt

@Composable
fun SettingsHistoryScreen(
    snapshot: RadarSnapshot,
    onUpdateConfig: ((RadarConfig) -> RadarConfig) -> Unit,
    onRequestGpsHome: () -> Unit,
    onResetBusCounter: () -> Unit,
    onResetFlightCounter: () -> Unit,
) {
    val cfg = snapshot.config
    var histTab by remember { mutableStateOf(if (cfg.modoOled == OledMode.SO_AVIOES) 1 else 0) }
    var linhaText by remember(cfg.filtroLinha) { mutableStateOf(cfg.filtroLinha) }

    LaunchedEffect(cfg.modoOled) {
        when (cfg.modoOled) {
            OledMode.SO_ONIBUS -> histTab = 0
            OledMode.SO_AVIOES -> histTab = 1
            OledMode.MISTO -> Unit
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1) Daily Counters & Pass History
        SectionBox(title = "Passaram Hoje no Ponto") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${snapshot.busPassedToday}", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, color = RadarColors.Green)
                    Text("🚌 Linha ${cfg.filtroLinha.ifBlank { "Todas" }}", fontSize = 12.sp, color = RadarColors.Muted)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${snapshot.flightPassedToday}", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, color = RadarColors.Purple)
                    Text("✈️ Sobrevoos", fontSize = 12.sp, color = RadarColors.Muted)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = histTab == 0,
                    onClick = { histTab = 0 },
                    label = { Text("🚌 Ônibus (${snapshot.busHistory.size})", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = histTab == 1,
                    onClick = { histTab = 1 },
                    label = { Text("✈️ Aviões (${snapshot.flightHistory.size})", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            if (histTab == 0) {
                if (snapshot.busHistory.isEmpty()) {
                    Text("Nenhuma passagem registrada hoje.", fontSize = 12.sp, color = RadarColors.Muted)
                } else {
                    snapshot.busHistory.take(12).forEach { ev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(RadarColors.Card)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("#${ev.numero} ${ev.hora} • ${ev.prefixo} (${ev.sentido})", fontSize = 12.sp, color = RadarColors.Text)
                            Text("${ev.velKmh} km/h", fontSize = 12.sp, color = RadarColors.Cyan, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onResetBusCounter, modifier = Modifier.fillMaxWidth()) {
                    Text("Zerar Contador de Ônibus", fontSize = 12.sp)
                }
            } else {
                if (snapshot.flightHistory.isEmpty()) {
                    Text("Nenhum sobrevoo dentro do raio hoje.", fontSize = 12.sp, color = RadarColors.Muted)
                } else {
                    snapshot.flightHistory.take(12).forEach { ev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(RadarColors.Card)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("#${ev.numero} ${ev.hora} • ${ev.callsign} (${ev.rota})", fontSize = 12.sp, color = RadarColors.Text)
                            Text("${ev.altM}m • ${ev.dir} ${ev.elevDeg}°", fontSize = 11.5.sp, color = RadarColors.Purple, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onResetFlightCounter, modifier = Modifier.fillMaxWidth()) {
                    Text("Zerar Contador de Aviões", fontSize = 12.sp)
                }
            }
        }

        // 2) Reference Point
        SectionBox(title = "Ponto de Referência") {
            Text(cfg.homeLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RadarColors.Text)
            Text(
                "Lat ${"%.5f".format(cfg.homeLat)} • Lon ${"%.5f".format(cfg.homeLon)}",
                fontSize = 11.5.sp,
                color = RadarColors.Muted,
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRequestGpsHome,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7490)),
                ) {
                    Text("📍 Usar GPS Atual", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        onUpdateConfig {
                            it.copy(
                                homeLat = RadarConfig.DEFAULT_HOME_LAT,
                                homeLon = RadarConfig.DEFAULT_HOME_LON,
                                homeLabel = RadarConfig.DEFAULT_HOME_LABEL,
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Del Castilho", fontSize = 12.sp)
                }
            }
        }

        // 3) Bus Filter & Modal
        SectionBox(title = "Filtro de Ônibus / BRT (Rio)") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = cfg.modal == "onibus",
                    onClick = { onUpdateConfig { it.copy(modal = "onibus") } },
                    label = { Text("🚌 Ônibus") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = cfg.modal == "brt",
                    onClick = { onUpdateConfig { it.copy(modal = "brt") } },
                    label = { Text("🚍 BRT") },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = linhaText,
                    onValueChange = { linhaText = it },
                    label = { Text("Linha (vazio = todas)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { onUpdateConfig { it.copy(filtroLinha = linhaText.trim().uppercase()) } },
                    colors = ButtonDefaults.buttonColors(containerColor = RadarColors.Green),
                ) {
                    Text("Aplicar", color = Color(0xFF04220E), fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Sentido monitorado (Linha 371)", fontSize = 12.sp, color = RadarColors.Muted)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DirectionFilter.entries.forEach { df ->
                    FilterChip(
                        selected = cfg.filtroSentido == df,
                        onClick = { onUpdateConfig { it.copy(filtroSentido = df) } },
                        label = {
                            Text(
                                when (df) {
                                    DirectionFilter.AMBOS -> "Ambos"
                                    DirectionFilter.VINDO_NS -> "Vindo NS"
                                    DirectionFilter.INDO_NS -> "Indo NS"
                                },
                                fontSize = 11.5.sp,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 4) Precision Sliders
        SectionBox(title = "Ajuste Fino (Alertas & Precisão 1 Hz)") {
            Text("Modo do Display OLED", fontSize = 12.sp, color = RadarColors.Muted)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OledMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.modoOled == mode,
                        onClick = { onUpdateConfig { it.copy(modoOled = mode) } },
                        label = {
                            Text(
                                when (mode) {
                                    OledMode.MISTO -> "Misto"
                                    OledMode.SO_ONIBUS -> "Ônibus"
                                    OledMode.SO_AVIOES -> "Aviões"
                                },
                                fontSize = 11.5.sp,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            SliderSetting(
                labelFor = { v ->
                    val am = (v / 25f).roundToInt() * 25
                    val um = (am * 0.42).roundToInt().coerceIn(60, 300)
                    "Raio Alerta Ônibus: $am m (urgente: $um m)"
                },
                value = cfg.alertaMetros.toFloat(),
                range = 150f..1500f,
                onCommit = { v -> onUpdateConfig { it.copy(alertaMetros = (v / 25f).roundToInt() * 25) } },
            )
            SliderSetting(
                labelFor = { v -> "Compensação Atraso GPS: ${(v / 5f).roundToInt() * 5}%" },
                value = cfg.compensacaoLag.toFloat(),
                range = 0f..130f,
                onCommit = { v -> onUpdateConfig { it.copy(compensacaoLag = (v / 5f).roundToInt() * 5) } },
            )
            SliderSetting(
                labelFor = { v -> "Raio Alerta Aviões: ${"%.1f".format(((v / 500f).roundToInt() * 500) / 1000.0)} km (até 50 km)" },
                value = cfg.alertaAviaoM.toFloat(),
                range = 1500f..50000f,
                onCommit = { v -> onUpdateConfig { it.copy(alertaAviaoM = (v / 500f).roundToInt() * 500) } },
            )
            SliderSetting(
                labelFor = { v -> "Altitude Máx Alerta Aviões: ${"%.1f".format(((v / 500f).roundToInt() * 500) / 1000.0)} km (até 15 km)" },
                value = cfg.altMaxAlertaM.toFloat(),
                range = 1000f..15000f,
                onCommit = { v -> onUpdateConfig { it.copy(altMaxAlertaM = (v / 500f).roundToInt() * 500) } },
            )
        }

        // 5) Switches (Audio, Haptics, Screen, Map layers)
        SectionBox(title = "Alertas & Exibição (Galaxy S25 FE)") {
            ToggleRow("Som dos Alertas (Bipe / Sonar)", !cfg.silenciarAlertas) { enabled ->
                onUpdateConfig { it.copy(silenciarAlertas = !enabled) }
            }
            ToggleRow("Vibração / Haptics nos Alertas", cfg.vibrarAlertas) { v ->
                onUpdateConfig { it.copy(vibrarAlertas = v) }
            }
            ToggleRow("Alertar Sobrevoo de Aviões", cfg.apitarAviao) { v ->
                onUpdateConfig { it.copy(apitarAviao = v) }
            }
            ToggleRow("Manter Tela Ligada (Modo Radar)", cfg.manterTelaLigada) { v ->
                onUpdateConfig { it.copy(manterTelaLigada = v) }
            }
            ToggleRow("Mostrar Sombra do GPS Bruto", cfg.mostrarSombraGps) { v ->
                onUpdateConfig { it.copy(mostrarSombraGps = v) }
            }
            ToggleRow("Mostrar Aviões no Mapa", cfg.mostrarAvioesNoMapa) { v ->
                onUpdateConfig { it.copy(mostrarAvioesNoMapa = v) }
            }
        }
    }
}

@Composable
private fun SectionBox(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RadarColors.Panel)
            .border(1.dp, RadarColors.Border, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text(
            text = title.uppercase(),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = RadarColors.Cyan,
            letterSpacing = 0.7.sp,
        )
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun SliderSetting(
    labelFor: (Float) -> String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Float) -> Unit,
) {
    var localVal by remember(value) { mutableFloatStateOf(value.coerceIn(range.start, range.endInclusive)) }
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(labelFor(localVal), fontSize = 12.sp, color = RadarColors.Text, fontWeight = FontWeight.Medium)
        Slider(
            value = localVal,
            onValueChange = { localVal = it },
            onValueChangeFinished = { onCommit(localVal) },
            valueRange = range,
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = RadarColors.Text, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
