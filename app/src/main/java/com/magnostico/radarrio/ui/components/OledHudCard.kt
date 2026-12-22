package com.magnostico.radarrio.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.OledPreview
import com.magnostico.radarrio.ui.theme.RadarColors

@Composable
fun OledHudCard(
    oled: OledPreview,
    isMuted: Boolean,
    onTestBus: () -> Unit,
    onTestFlight: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val isAlert = oled.alertLevel > 0
    val infiniteTransition = rememberInfiniteTransition(label = "oledBlink")
    val blinkPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "blink",
    )
    val flashOn = isAlert && blinkPhase > 0.5f

    val ledColor by animateColorAsState(
        targetValue = when {
            !isAlert -> Color(0xFF3F1515)
            oled.modo == "AVIAO" -> if (flashOn) RadarColors.Magenta else Color(0xFF4A1259)
            else -> if (flashOn) RadarColors.Red else Color(0xFF5C1111)
        },
        label = "ledColor",
    )

    val buzzText = when (oled.alertLevel) {
        1 -> "BIPE LENTO"
        2 -> "URGENTE!"
        3 -> "SILENCIADO"
        4 -> "SONAR ✈"
        5 -> "SILENCIADO"
        else -> "OFF"
    }
    val buzzColor = when (oled.alertLevel) {
        2 -> RadarColors.Red
        1 -> RadarColors.AmberSoft
        4 -> RadarColors.Magenta
        3, 5 -> RadarColors.Muted
        else -> RadarColors.Muted
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RadarColors.Panel)
            .border(1.dp, if (isAlert) RadarColors.Red.copy(alpha = 0.7f) else RadarColors.Border, RoundedCornerShape(14.dp))
            .padding(if (compact) 10.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Authentic 128x64 Yellow + Blue OLED Frame
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(RadarColors.OledBg)
                .border(2.dp, Color(0xFF2D3E5E), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 10.dp),
        ) {
            // Yellow Top Strip (16px equivalent)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (flashOn) RadarColors.OledYellow else Color.Transparent)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = oled.headerLeft,
                    color = if (flashOn) RadarColors.OledBg else RadarColors.OledYellow,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = oled.headerRight,
                    color = if (flashOn) RadarColors.OledBg else RadarColors.OledYellow,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 5.dp),
                thickness = 1.dp,
                color = RadarColors.OledYellow.copy(alpha = 0.65f),
            )

            // Cyan/Blue Lower Area (48px equivalent)
            Text(
                text = oled.mainDist,
                color = if (oled.modo == "AVIAO") Color(0xFFE9D5FF) else RadarColors.OledBlue,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (compact) 28.sp else 36.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = oled.statusLeft,
                    color = RadarColors.OledBlue,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = oled.statusRight,
                    color = RadarColors.OledBlue,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = oled.bottomLeft,
                    color = RadarColors.OledBlue.copy(alpha = 0.82f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = oled.bottomRight,
                    color = RadarColors.OledBlue.copy(alpha = 0.82f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!compact) {
            // Virtual Hardware LED + Buzzer Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(RadarColors.Card)
                        .border(1.dp, RadarColors.Border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("LED Alerta", fontSize = 12.sp, color = RadarColors.Muted)
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(ledColor)
                            .border(1.dp, RadarColors.Red.copy(alpha = 0.5f), CircleShape),
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(RadarColors.Card)
                        .border(1.dp, RadarColors.Border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Som/Vibra", fontSize = 12.sp, color = RadarColors.Muted)
                    Text(buzzText, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = buzzColor)
                }
            }

            // Test & Mute buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onTestBus,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C)),
                    shape = RoundedCornerShape(9.dp),
                ) {
                    Icon(Icons.Default.DirectionsBus, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Testar", fontSize = 12.sp, maxLines = 1)
                }
                Button(
                    onClick = onTestFlight,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7E22CE)),
                    shape = RoundedCornerShape(9.dp),
                ) {
                    Icon(Icons.Default.Flight, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Avião", fontSize = 12.sp, maxLines = 1)
                }
                FilledTonalButton(
                    onClick = onToggleMute,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isMuted) Color(0xFF92400E) else RadarColors.Card,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(9.dp),
                ) {
                    Icon(
                        if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (isMuted) "Mudo" else "Som", fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}
