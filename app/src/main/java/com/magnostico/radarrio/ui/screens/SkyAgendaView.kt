package com.magnostico.radarrio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.ui.components.InstrumentBadge
import com.magnostico.radarrio.ui.theme.RadarColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val NEO_DT_FMT = DateTimeFormatter.ofPattern("dd/MM HH:mm")

@Composable
fun SkyAgenda7DaysList(
    snapshot: SkySnapshot,
    onEventClick: (SkyEventItem) -> Unit,
    onToggleWatch: (SkyEventItem) -> Unit,
) {
    val zoneId = ZoneId.systemDefault()
    val nowMs = System.currentTimeMillis()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Overview banner
        item(key = "agenda_overview") {
            val neoAge = if (snapshot.neoUpdatedAtMs > 0L) {
                val hrs = ((nowMs - snapshot.neoUpdatedAtMs) / 3600_000L).coerceAtLeast(0L)
                if (hrs == 0L) "agora" else "há ${hrs}h"
            } else {
                snapshot.neoError.ifBlank { "carregando..." }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "📅 Agenda do Céu — Próximos 7 Dias",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RadarColors.Cyan,
                )
                Text(
                    "🛰 ${snapshot.satellitePasses.size} passagens • ☄ ${snapshot.meteorShowers.size} chuvas de meteoros • 🪨 ${snapshot.asteroids.size} asteroides (NeoWs $neoAge)",
                    fontSize = 11.sp,
                    color = RadarColors.Muted,
                )
            }
        }

        // Day-by-day forecast & highlights
        snapshot.agendaDays.forEach { day ->
            item(key = "day_hdr_${day.dateKey}") {
                val cloudCol = when {
                    day.eveningCloudPct == null -> RadarColors.Muted
                    day.eveningCloudPct <= 25 -> RadarColors.Green
                    day.eveningCloudPct <= 60 -> RadarColors.Amber
                    else -> RadarColors.Red
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(RadarColors.Panel)
                        .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            day.dayTitlePt,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = RadarColors.Text,
                        )
                        Text(
                            "🌙 ${day.moonPhasePt} (${day.moonIllumPct}%)",
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                        )
                    }
                    Surface(
                        color = cloudCol.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = day.eveningCloudPct?.let { "☁ 21h: $it%" } ?: "☁ sem dados",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = cloudCol,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (day.events.isEmpty()) {
                item(key = "day_empty_${day.dateKey}") {
                    Text(
                        "Sem eventos de destaque previstos para este dia.",
                        fontSize = 11.5.sp,
                        color = RadarColors.Muted,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            } else {
                items(day.events, key = { "${day.dateKey}_${it.id}" }) { ev ->
                    SkyEventCard(
                        event = ev,
                        zoneId = zoneId,
                        onClick = { onEventClick(ev) },
                        onQuickRemind = { onToggleWatch(ev) },
                    )
                }
            }
        }

        // Dedicated Asteroids (NASA NeoWs) section with honest visibility notice
        item(key = "neo_section_hdr") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "🪨 Asteroides Próximos da Terra (NASA NeoWs)",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RadarColors.AmberSoft,
                )
                Text(
                    "Aviso honesto: quase todos os asteroides próximos NÃO são visíveis a olho nu. Cada objeto abaixo mostra o instrumento real necessário (ou 'Só informação').",
                    fontSize = 11.sp,
                    color = RadarColors.Muted,
                )
            }
        }

        if (snapshot.asteroids.isEmpty()) {
            item(key = "neo_empty") {
                Text(
                    snapshot.neoError.ifBlank { "Aguardando aproximações da NASA NeoWs..." },
                    fontSize = 12.sp,
                    color = RadarColors.Muted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        } else {
            items(snapshot.asteroids, key = { "neo_card_${it.id}" }) { neo ->
                AsteroidCard(neo = neo, zoneId = zoneId)
            }
        }

        // Bright Comets slot (honest — never invents comets when no reliable live bright comet exists)
        item(key = "comets_section") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RadarColors.Panel)
                    .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "☄ Cometas Brilhantes",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RadarColors.Purple,
                )
                if (snapshot.comets.isEmpty()) {
                    Text(
                        "Nenhum cometa brilhante confirmado para observação visual no momento. A estrutura já está pronta para exibir cometas assim que houver fonte pública confiável ativa — nenhum dado é inventado.",
                        fontSize = 11.5.sp,
                        color = RadarColors.Muted,
                    )
                } else {
                    snapshot.comets.forEach { c ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(c.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RadarColors.Text)
                                Text(c.notePt, fontSize = 11.sp, color = RadarColors.Muted)
                            }
                            InstrumentBadge(c.recommendedInstrument)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AsteroidCard(
    neo: NearEarthAsteroid,
    zoneId: ZoneId,
) {
    val dt = Instant.ofEpochMilli(neo.closeApproachMs).atZone(zoneId).format(NEO_DT_FMT)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RadarColors.Card)
            .border(1.dp, RadarColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                neo.name,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = RadarColors.Text,
                modifier = Modifier.weight(1f),
            )
            InstrumentBadge(neo.recommendedInstrument)
        }
        Text(
            neo.honestyNotePt,
            fontSize = 11.5.sp,
            color = if (neo.recommendedInstrument == RecommendedInstrument.INFO_ONLY) RadarColors.Muted else RadarColors.Cyan,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("📅 $dt", fontSize = 11.sp, color = RadarColors.Muted)
            Text("📏 ${neo.diameterMinM.roundToInt()}–${neo.diameterMaxM.roundToInt()} m", fontSize = 11.sp, color = RadarColors.Muted)
            Text("⚡ ${"%.1f".format(neo.velocityKms)} km/s", fontSize = 11.sp, color = RadarColors.Muted)
        }
        Text(
            "Distância: ${"%.1f".format(neo.missDistanceLunar)} distâncias lunares (${"%,.0f".format(neo.missDistanceKm)} km)",
            fontSize = 11.sp,
            color = RadarColors.Text.copy(alpha = 0.85f),
        )
    }
}
