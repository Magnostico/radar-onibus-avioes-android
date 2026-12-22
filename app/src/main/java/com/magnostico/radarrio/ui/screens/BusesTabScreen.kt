package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.BusVehicle
import com.magnostico.radarrio.data.RadarSnapshot
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.ui.components.OledHudCard
import com.magnostico.radarrio.ui.theme.RadarColors

@Composable
fun BusesTabScreen(
    snapshot: RadarSnapshot,
    onFocusBusOnMap: (BusVehicle) -> Unit,
    onTestBus: () -> Unit,
    onTestFlight: () -> Unit,
    onToggleMute: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            OledHudCard(
                oled = snapshot.oled,
                isMuted = snapshot.config.silenciarAlertas,
                onTestBus = onTestBus,
                onTestFlight = onTestFlight,
                onToggleMute = onToggleMute,
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (snapshot.busStatus.ok) RadarColors.Green else RadarColors.Red),
                    )
                    Column {
                        Text(
                            text = if (snapshot.busStatus.ok) {
                                "${snapshot.buses.size} veículos • Linha ${snapshot.config.filtroLinha.ifBlank { "TODAS" }}"
                            } else {
                                snapshot.busStatus.erro.ifBlank { "Conectando..." }
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = RadarColors.Text,
                        )
                        Text(
                            text = "Feed ${snapshot.busStatus.feedHora} • Lag GPS ${snapshot.busStatus.feedLagS}s • Passaram hoje: ${snapshot.busPassedToday}",
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                        )
                    }
                }
            }
        }

        if (snapshot.buses.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (snapshot.busStatus.ok) {
                            "Nenhum ônibus encontrado para a linha \"${snapshot.config.filtroLinha}\" no momento."
                        } else {
                            "Buscando posições ao vivo na Prefeitura do Rio..."
                        },
                        color = RadarColors.Muted,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            items(snapshot.buses, key = { it.id }) { bus ->
                BusListCard(bus = bus, onClick = { onFocusBusOnMap(bus) })
            }
        }
    }
}

@Composable
private fun BusListCard(bus: BusVehicle, onClick: () -> Unit) {
    val accent = when {
        bus.emAlerta -> RadarColors.Red
        bus.recemPassou -> RadarColors.Green
        bus.directionId == 0 -> RadarColors.Amber
        bus.directionId == 1 -> RadarColors.Cyan
        else -> RadarColors.Muted
    }
    val bg = if (bus.emAlerta) RadarColors.CardAlertBus else RadarColors.Card

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, accent.copy(alpha = if (bus.emAlerta) 0.9f else 0.45f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(color = accent.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = bus.linha,
                        color = accent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(bus.prefixo, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = RadarColors.Text)
                if (bus.onCorridor) {
                    Text("• Pista", fontSize = 11.sp, color = RadarColors.Green)
                }
            }
            Text(bus.sentidoNome, fontSize = 12.sp, color = accent)
            Text(
                "${bus.tendencia} • ${bus.velKmh} km/h • GPS há ${bus.idadeS}s (+${bus.avancoM}m)",
                fontSize = 11.sp,
                color = RadarColors.Muted,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = GeoMath.formatDist(bus.distM, bus.recemPassou),
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (bus.emAlerta) RadarColors.Red else RadarColors.Text,
            )
            Text(
                text = if (bus.etaMin > 0) "ETA ${bus.etaMin} min" else bus.sentidoOled,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (bus.etaMin > 0) RadarColors.Green else RadarColors.Muted,
            )
        }
    }
}
