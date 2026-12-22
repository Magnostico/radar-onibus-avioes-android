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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.FlightItem
import com.magnostico.radarrio.data.RadarSnapshot
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.ui.theme.RadarColors

@Composable
fun FlightsTabScreen(
    snapshot: RadarSnapshot,
    onFocusFlightOnMap: (FlightItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Purple.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (snapshot.flightStatus.ok) RadarColors.Green else RadarColors.Amber),
                    )
                    Column {
                        Text(
                            "✈️ Céu do Rio (180 km) — ${snapshot.flights.size} voos",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = RadarColors.Text,
                        )
                        Text(
                            "${snapshot.flightStatus.fonte} • Alerta ≤ ${"%.1f".format(snapshot.config.alertaAviaoM / 1000.0)} km • ${snapshot.flightStatus.atualizadoEm}",
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${snapshot.flightPassedToday}", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = RadarColors.Purple)
                    Text("sobrevoos", fontSize = 10.sp, color = RadarColors.Muted)
                }
            }
        }

        if (snapshot.flights.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        snapshot.flightStatus.erro.ifBlank { "Varrendo espaço aéreo do Rio de Janeiro (GIG / SDU)..." },
                        color = RadarColors.Muted,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            items(snapshot.flights, key = { it.icao24 }) { flight ->
                FlightListCard(flight = flight, onClick = { onFocusFlightOnMap(flight) })
            }
        }
    }
}

@Composable
private fun FlightListCard(flight: FlightItem, onClick: () -> Unit) {
    val border = if (flight.emAlerta) RadarColors.Magenta else RadarColors.Purple.copy(alpha = 0.4f)
    val bg = if (flight.emAlerta) RadarColors.CardAlertPlane else RadarColors.Card

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.2.dp, border, RoundedCornerShape(12.dp))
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("✈ ${flight.callsign}", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = RadarColors.Text)
                    if (flight.icaoType != "---") {
                        Surface(color = Color(0xFF3B1961), shape = RoundedCornerShape(5.dp)) {
                            Text(
                                flight.icaoType,
                                color = Color(0xFFE9D5FF),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (flight.emAlerta) {
                        Surface(color = RadarColors.Magenta, shape = RoundedCornerShape(5.dp)) {
                            Text(
                                "SOBREVOANDO",
                                color = Color(0xFF1F082E),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Text(
                    "${flight.airline} • ${flight.modelo}",
                    fontSize = 12.sp,
                    color = RadarColors.Purple,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    GeoMath.formatDist(flight.distM),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (flight.emAlerta) RadarColors.OledYellow else RadarColors.Text,
                )
                Text("Alt ${flight.altM} m", fontSize = 11.5.sp, color = RadarColors.Cyan)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (flight.rotaCurta != "---") "Rota ${flight.rotaCurta} • ${flight.velKmh} km/h • ${flight.vTrend}"
                else "${flight.velKmh} km/h • ${flight.vTrend} • ${flight.altFt} ft",
                fontSize = 11.5.sp,
                color = RadarColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                color = Color(0xFF1E293B),
                shape = RoundedCornerShape(6.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarColors.OledYellow.copy(alpha = 0.5f)),
            ) {
                Text(
                    "👁 ${flight.dirSigla} ${flight.elevDeg}°",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = RadarColors.OledYellow,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
    }
}
