package com.magnostico.radarrio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.ui.theme.RadarColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val TIME_HM = DateTimeFormatter.ofPattern("HH:mm")

fun visibilityColor(tier: VisibilityTier): Color = when (tier) {
    VisibilityTier.GOOD -> RadarColors.Green
    VisibilityTier.MODERATE -> RadarColors.Amber
    VisibilityTier.POOR -> RadarColors.Red
}

@Composable
fun VisibilityScorePill(
    vis: VisibilityScore,
    modifier: Modifier = Modifier,
) {
    val c = visibilityColor(vis.tier)
    Surface(
        modifier = modifier,
        color = c.copy(alpha = 0.16f),
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, c.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(c),
            )
            Text(
                text = "${"%.1f".format(vis.score)}/10",
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                color = c,
            )
        }
    }
}

@Composable
fun InstrumentBadge(
    instrument: RecommendedInstrument,
    modifier: Modifier = Modifier,
) {
    val bg = when (instrument) {
        RecommendedInstrument.NAKED_EYE -> Color(0xFF0F2942)
        RecommendedInstrument.BINOCULARS -> Color(0xFF281B47)
        RecommendedInstrument.TELESCOPE -> Color(0xFF331B3E)
        RecommendedInstrument.INFO_ONLY -> Color(0xFF1E293B)
    }
    val fg = when (instrument) {
        RecommendedInstrument.NAKED_EYE -> RadarColors.Cyan
        RecommendedInstrument.BINOCULARS -> RadarColors.Purple
        RecommendedInstrument.TELESCOPE -> RadarColors.Magenta
        RecommendedInstrument.INFO_ONLY -> RadarColors.Muted
    }
    Surface(
        modifier = modifier,
        color = bg,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = instrument.badge,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            maxLines = 1,
        )
    }
}

/**
 * Elevation vs Time sky trajectory chart rendered natively on Compose Canvas.
 * Displays 0° horizon, 10° practical floor, 30° optimal band, darkness shading, and trajectory curve.
 */
@Composable
fun SkyElevationChart(
    trajectory: List<SkyTrackPoint>,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault(),
) {
    if (trajectory.size < 2) return

    val minT = trajectory.first().epochMs
    val maxT = trajectory.last().epochMs.coerceAtLeast(minT + 60_000L)
    val spanT = (maxT - minT).toFloat()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(RadarColors.Bg)
            .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
            .padding(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Trajetória no céu (Elevação × Hora)",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = RadarColors.Cyan,
            )
            Text(
                "0° a 90°",
                fontSize = 10.5.sp,
                color = RadarColors.Muted,
            )
        }
        Spacer(Modifier.height(6.dp))

        Box(modifier = Modifier.fillMaxWidth().height(132.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val padLeft = 28.dp.toPx()
                val padRight = 8.dp.toPx()
                val padTop = 8.dp.toPx()
                val padBottom = 14.dp.toPx()
                val plotW = (w - padLeft - padRight).coerceAtLeast(10f)
                val plotH = (h - padTop - padBottom).coerceAtLeast(10f)

                fun xFor(ms: Long): Float = padLeft + ((ms - minT) / spanT).coerceIn(0f, 1f) * plotW
                fun yFor(altDeg: Double): Float {
                    val clamped = altDeg.coerceIn(-10.0, 90.0)
                    val norm = ((clamped + 10.0) / 100.0).toFloat()
                    return padTop + plotH * (1f - norm)
                }

                // Shade astronomical dark segments
                for (i in 0 until trajectory.lastIndex) {
                    val p0 = trajectory[i]
                    val p1 = trajectory[i + 1]
                    val bgShade = when {
                        p0.sunAltDeg <= -18.0 -> Color(0xFF0A1429)
                        p0.sunAltDeg <= -6.0 -> Color(0xFF141E3A)
                        else -> Color(0xFF1F273C)
                    }
                    val x0 = xFor(p0.epochMs)
                    val x1 = xFor(p1.epochMs)
                    drawRect(
                        color = bgShade,
                        topLeft = Offset(x0, padTop),
                        size = androidx.compose.ui.geometry.Size((x1 - x0).coerceAtLeast(1f), plotH),
                    )
                }

                // Guide lines: 0° (horizon), 10° (minimum), 30° (optimal), 60°
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                val y0 = yFor(0.0)
                val y10 = yFor(10.0)
                val y30 = yFor(30.0)
                val y60 = yFor(60.0)

                drawLine(Color(0xFF475569), Offset(padLeft, y0), Offset(w - padRight, y0), strokeWidth = 1.8f)
                drawLine(RadarColors.Amber.copy(alpha = 0.45f), Offset(padLeft, y10), Offset(w - padRight, y10), strokeWidth = 1.2f, pathEffect = dash)
                drawLine(RadarColors.Green.copy(alpha = 0.45f), Offset(padLeft, y30), Offset(w - padRight, y30), strokeWidth = 1.2f, pathEffect = dash)
                drawLine(RadarColors.Border.copy(alpha = 0.5f), Offset(padLeft, y60), Offset(w - padRight, y60), strokeWidth = 1f, pathEffect = dash)

                // Trajectory path
                val path = Path()
                var peakPt = trajectory.first()
                trajectory.forEachIndexed { idx, pt ->
                    val px = xFor(pt.epochMs)
                    val py = yFor(pt.altitudeDeg)
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    if (pt.altitudeDeg > peakPt.altitudeDeg) peakPt = pt
                }
                drawPath(
                    path = path,
                    color = RadarColors.Cyan,
                    style = Stroke(width = 3.2f, cap = StrokeCap.Round),
                )

                // Cloud cover dots along the curve (green <=25%, amber 26-60%, red >60%)
                val dotStep = (trajectory.size / 12).coerceAtLeast(1)
                trajectory.forEachIndexed { idx, pt ->
                    if (idx % dotStep == 0 && pt.altitudeDeg >= 0.0 && pt.cloudCoverPct != null) {
                        val dotColor = when {
                            pt.cloudCoverPct <= 25 -> RadarColors.Green
                            pt.cloudCoverPct <= 60 -> RadarColors.Amber
                            else -> RadarColors.Red
                        }
                        drawCircle(
                            color = dotColor,
                            radius = 3.8f,
                            center = Offset(xFor(pt.epochMs), yFor(pt.altitudeDeg)),
                        )
                    }
                }

                // Highlight peak point
                if (peakPt.altitudeDeg > 0.0) {
                    val pk = Offset(xFor(peakPt.epochMs), yFor(peakPt.altitudeDeg))
                    drawCircle(color = RadarColors.Magenta.copy(alpha = 0.28f), radius = 10f, center = pk)
                    drawCircle(color = RadarColors.Magenta, radius = 5f, center = pk)
                }
            }

            // Left axis labels
            Column(
                modifier = Modifier.fillMaxHeight().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("90°", fontSize = 9.sp, color = RadarColors.Muted)
                Text("30°", fontSize = 9.sp, color = RadarColors.Green)
                Text("10°", fontSize = 9.sp, color = RadarColors.Amber)
                Text("0°", fontSize = 9.sp, color = RadarColors.Muted)
            }
        }

        // Bottom time ticks
        val midT = (minT + maxT) / 2L
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 26.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(Instant.ofEpochMilli(minT).atZone(zoneId).format(TIME_HM), fontSize = 10.sp, color = RadarColors.Muted)
            Text(Instant.ofEpochMilli(midT).atZone(zoneId).format(TIME_HM), fontSize = 10.sp, color = RadarColors.Muted)
            Text(Instant.ofEpochMilli(maxT).atZone(zoneId).format(TIME_HM), fontSize = 10.sp, color = RadarColors.Muted)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Linha verde = ótimo (>30°) • Amarela = mínimo (10°) • Pontos = nuvens previstas",
            fontSize = 9.5.sp,
            color = RadarColors.Muted,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkyEventDetailSheet(
    event: SkyEventItem,
    onDismiss: () -> Unit,
    onToggleRemind: (SkyEventItem) -> Unit,
    onPointToTarget: ((SkyEventItem) -> Unit)? = null,
) {
    val zoneId = ZoneId.systemDefault()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = RadarColors.Panel,
        contentColor = RadarColors.Text,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        event.kind.label.uppercase(),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = RadarColors.Cyan,
                    )
                    Text(
                        event.title,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = RadarColors.Text,
                    )
                }
                event.visibility?.let { VisibilityScorePill(it) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                InstrumentBadge(event.recommendedInstrument)
                if (event.azimuthDeg != null && event.elevationDeg != null) {
                    val (sigla, nome) = GeoMath.compassDir(event.azimuthDeg)
                    Surface(color = RadarColors.Card, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            "🧭 $sigla ($nome) • ${event.elevationDeg.roundToInt()}°",
                            fontSize = 11.sp,
                            color = RadarColors.Text,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            // Summary callout
            Surface(
                color = RadarColors.Card,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    event.visibility?.let { visibilityColor(it.tier).copy(alpha = 0.5f) } ?: RadarColors.Border,
                ),
            ) {
                Text(
                    text = event.subtitle,
                    fontSize = 13.sp,
                    color = RadarColors.Text,
                    modifier = Modifier.padding(12.dp),
                )
            }

            // Elevation vs Time chart
            if (event.trajectory.size >= 2) {
                SkyElevationChart(trajectory = event.trajectory, zoneId = zoneId)
            }

            // Detailed telemetry table
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(RadarColors.Card)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                event.details.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(k, fontSize = 12.sp, color = RadarColors.Muted, modifier = Modifier.weight(0.45f))
                        Text(
                            v,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RadarColors.Text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.55f),
                        )
                    }
                }
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (event.canRemind && !event.isInfoOnly) {
                    Button(
                        onClick = { onToggleRemind(event) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (event.isWatched) RadarColors.Green else RadarColors.Cyan,
                            contentColor = Color(0xFF041422),
                        ),
                    ) {
                        Icon(
                            if (event.isWatched) Icons.Default.NotificationsActive else Icons.Default.Notifications,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (event.isWatched) "Aviso ativo" else "Me avise",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                }
                if (onPointToTarget != null && event.azimuthDeg != null && !event.isInfoOnly) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onPointToTarget(event)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Apontar", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
