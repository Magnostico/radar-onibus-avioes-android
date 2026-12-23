package com.magnostico.radarrio.ui.screens

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnostico.radarrio.data.DroneDetection
import com.magnostico.radarrio.data.FlightItem
import com.magnostico.radarrio.data.SkySnapshot
import com.magnostico.radarrio.engine.GeoMath
import com.magnostico.radarrio.engine.sky.Sgp4Propagator
import com.magnostico.radarrio.engine.sky.SkyEphemeris
import com.magnostico.radarrio.engine.sky.StarCatalog
import com.magnostico.radarrio.ui.theme.RadarColors
import kotlinx.coroutines.delay
import kotlin.math.*

/**
 * Unified "Aponte o Celular" sky viewfinder combining hardware compass + inclinometer
 * (TYPE_ROTATION_VECTOR with accel+mag fallback) and GeomagneticField true-north declination.
 *
 * Displays with distinct icons & colors:
 * - Moon & Planets (amber/gold discs)
 * - Satellites / ISS (cyan diamonds)
 * - Live ADS-B Airplanes (magenta jet triangles)
 * - Live OpenDroneID Drones (emerald quadcopter icons + edge-of-screen arrows when out of FOV!)
 * - Bright stars & classic constellations
 */
@Composable
fun SkyPointScreen(
    snapshot: SkySnapshot,
    trackedSatellites: List<Sgp4Propagator.TleRecord>,
    flights: List<FlightItem> = emptyList(),
    drones: List<DroneDetection> = emptyList(),
    initialTargetId: String? = null,
) {
    val context = LocalContext.current
    var useSensors by remember { mutableStateOf(true) }
    var sensorAvailable by remember { mutableStateOf(true) }

    var lookAzDeg by remember { mutableDoubleStateOf(180.0) }
    var lookAltDeg by remember { mutableDoubleStateOf(25.0) }
    var selectedTargetId by remember(initialTargetId) { mutableStateOf(initialTargetId) }

    // 1 Hz refresh when drones/flights are active so sky markers track smoothly in real time
    var tickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            tickMs = System.currentTimeMillis()
        }
    }

    val dome = remember(tickMs, snapshot.observerLat, snapshot.observerLon, trackedSatellites, flights, drones) {
        StarCatalog.computeSkyDome(
            epochMs = tickMs,
            latDeg = snapshot.observerLat,
            lonDeg = snapshot.observerLon,
            satellites = trackedSatellites,
            flights = flights,
            drones = drones,
        )
    }

    // Magnetic declination for exact observer coordinates (essential: ~ -23 deg in Brazil!)
    val magDeclinationDeg = remember(snapshot.observerLat, snapshot.observerLon) {
        runCatching {
            GeomagneticField(
                snapshot.observerLat.toFloat(),
                snapshot.observerLon.toFloat(),
                50f,
                System.currentTimeMillis(),
            ).declination.toDouble()
        }.getOrDefault(0.0)
    }

    // Live hardware compass + inclinometer listener
    DisposableEffect(useSensors, magDeclinationDeg) {
        if (!useSensors) {
            return@DisposableEffect onDispose {}
        }
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (sm == null) {
            sensorAvailable = false
            return@DisposableEffect onDispose {}
        }

        val rotSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

        if (rotSensor == null && (accelSensor == null || magSensor == null)) {
            sensorAvailable = false
            return@DisposableEffect onDispose {}
        }
        sensorAvailable = true

        var smoothE = 0.0
        var smoothN = 1.0
        var smoothU = 0.3
        var hasInit = false
        val rotMat = FloatArray(9)
        val lastAccel = FloatArray(3)
        val lastMag = FloatArray(3)
        var hasAccel = false
        var hasMag = false

        fun updateFromRotationMatrix(r: FloatArray) {
            val east = -r[2].toDouble()
            val north = -r[5].toDouble()
            val up = -r[8].toDouble()
            if (!hasInit) {
                smoothE = east
                smoothN = north
                smoothU = up
                hasInit = true
            } else {
                val alpha = 0.18
                smoothE += alpha * (east - smoothE)
                smoothN += alpha * (north - smoothN)
                smoothU += alpha * (up - smoothU)
            }
            val norm = sqrt(smoothE * smoothE + smoothN * smoothN + smoothU * smoothU).coerceAtLeast(1e-6)
            val alt = Math.toDegrees(asin((smoothU / norm).coerceIn(-1.0, 1.0)))
            val magAz = SkyEphemeris.norm360(Math.toDegrees(atan2(smoothE, smoothN)))
            lookAzDeg = SkyEphemeris.norm360(magAz + magDeclinationDeg)
            lookAltDeg = alt.coerceIn(-89.0, 89.0)
        }

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(rotMat, event.values)
                        updateFromRotationMatrix(rotMat)
                    }
                    Sensor.TYPE_ACCELEROMETER -> {
                        System.arraycopy(event.values, 0, lastAccel, 0, 3)
                        hasAccel = true
                        if (hasMag && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                            updateFromRotationMatrix(rotMat)
                        }
                    }
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        System.arraycopy(event.values, 0, lastMag, 0, 3)
                        hasMag = true
                        if (hasAccel && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                            updateFromRotationMatrix(rotMat)
                        }
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        if (rotSensor != null) {
            sm.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            accelSensor?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
            magSensor?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        }

        onDispose {
            sm.unregisterListener(listener)
        }
    }

    // Closest object currently inside center reticle (~12 deg radius), prioritizing Drones > Airplanes > Moon/Planets/Satellites
    val inCrosshair = remember(dome, lookAzDeg, lookAltDeg) {
        dome.targets
            .filter { it.altitudeDeg >= -2.0 }
            .map { t -> t to SkyEphemeris.angularSeparationDeg(lookAltDeg, lookAzDeg, t.altitudeDeg, t.azimuthDeg) }
            .filter { it.second <= 12.0 }
            .minByOrNull { (t, sep) ->
                val bonus = when (t.kind) {
                    StarCatalog.SkyPointKind.DRONE -> -4.0
                    StarCatalog.SkyPointKind.AIRCRAFT -> -3.2
                    StarCatalog.SkyPointKind.MOON, StarCatalog.SkyPointKind.PLANET, StarCatalog.SkyPointKind.SATELLITE -> -2.5
                    StarCatalog.SkyPointKind.STAR -> -1.0
                    else -> 0.0
                }
                sep + bonus
            }?.first
    }

    // Quick-select targets: detected Drones first, then nearest Airplanes, then Moon/Planets/ISS/Constellations/Stars
    val quickTargets = remember(dome) {
        val liveDrones = dome.targets.filter { it.kind == StarCatalog.SkyPointKind.DRONE }
        val liveFlights = dome.targets.filter { it.kind == StarCatalog.SkyPointKind.AIRCRAFT }.take(4)
        val wantedAstro = listOf(
            "moon", "planet_jupiter", "planet_venus", "planet_saturn", "planet_mars",
            "sat_25544", "sat_48274", "sat_20580",
            "const_CRU", "const_ORI", "const_SCO", "const_LEO", "const_GEM", "const_TAU",
            "star_sirius", "star_canopus", "star_rigil_kent",
        )
        val byId = dome.targets.associateBy { it.id }
        val astroOrdered = wantedAstro.mapNotNull { byId[it] }.sortedByDescending { it.altitudeDeg >= 0.0 }
        liveDrones + liveFlights + astroOrdered
    }

    val activeTarget = remember(selectedTargetId, dome) {
        if (selectedTargetId == null) null
        else dome.targets.firstOrNull { it.id == selectedTargetId }
            ?: dome.targets.firstOrNull { selectedTargetId!!.contains(it.id, ignoreCase = true) }
    }

    val guidance = remember(activeTarget, lookAzDeg, lookAltDeg) {
        activeTarget?.let {
            StarCatalog.computeGuidance(lookAzDeg, lookAltDeg, it.azimuthDeg, it.altitudeDeg)
        }
    }

    val (lookSigla, lookDirName) = GeoMath.compassDir(lookAzDeg)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RadarColors.Bg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // Sensor vs Manual toggle + Compass readout
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(RadarColors.Panel)
                .border(1.dp, RadarColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    "🧭 ${lookAzDeg.roundToInt()}° $lookSigla ($lookDirName) • Elev ${lookAltDeg.roundToInt()}°",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RadarColors.Cyan,
                )
                Text(
                    if (useSensors && sensorAvailable) "Bússola real (declinação ${"%.1f".format(magDeclinationDeg)}°)"
                    else "Modo manual — arraste o céu com o dedo",
                    fontSize = 10.5.sp,
                    color = RadarColors.Muted,
                )
            }
            FilledTonalButton(
                onClick = { useSensors = !useSensors },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    if (useSensors) "🖐 Arrastar" else "🧭 Sensores",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Distinct category legend (never confuse Moon/Planets vs ISS vs Airplanes vs Drones)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("🟡 Astros", fontSize = 10.sp, color = Color(0xFFFDE68A), fontWeight = FontWeight.Bold)
            Text("🔷 ISS/Sats", fontSize = 10.sp, color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
            Text("🟣 Aviões (${dome.targets.count { it.kind == StarCatalog.SkyPointKind.AIRCRAFT }})", fontSize = 10.sp, color = Color(0xFFE879F9), fontWeight = FontWeight.Bold)
            Text("🟢 Drones (${dome.targets.count { it.kind == StarCatalog.SkyPointKind.DRONE }})", fontSize = 10.sp, color = Color(0xFF10B981), fontWeight = FontWeight.Bold)
        }

        // Target selector chips ("Guiar até...")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = selectedTargetId == null,
                onClick = { selectedTargetId = null },
                label = { Text("Livre", fontSize = 11.sp) },
            )
            quickTargets.forEach { t ->
                val above = t.altitudeDeg >= 0.0
                FilterChip(
                    selected = activeTarget?.id == t.id,
                    onClick = { selectedTargetId = t.id },
                    label = {
                        Text(
                            if (above) t.label else "${t.label} (↓)",
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        // Guidance banner when a target is selected
        if (activeTarget != null && guidance != null) {
            val gColor = when {
                guidance.onTarget -> RadarColors.Green
                activeTarget.altitudeDeg < 0.0 -> RadarColors.Red
                activeTarget.kind == StarCatalog.SkyPointKind.DRONE -> Color(0xFF10B981)
                else -> RadarColors.Amber
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(gColor.copy(alpha = 0.14f))
                    .border(1.dp, gColor.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Guiando para ${activeTarget.label}",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = RadarColors.Text,
                    )
                    Text(
                        guidance.instructionPt,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = gColor,
                    )
                }
                Text(
                    "${activeTarget.altitudeDeg.roundToInt()}°",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = gColor,
                )
            }
        }

        // Interactive AMOLED Sky Dome Viewfinder Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF040814))
                .border(1.dp, RadarColors.Border, RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        useSensors = false
                        lookAzDeg = SkyEphemeris.norm360(lookAzDeg - dragAmount.x * 0.18)
                        lookAltDeg = (lookAltDeg + dragAmount.y * 0.18).coerceIn(-30.0, 89.0)
                    }
                },
        ) {
            SkyViewfinderCanvas(
                dome = dome,
                lookAzDeg = lookAzDeg,
                lookAltDeg = lookAltDeg,
                activeTarget = activeTarget,
                guidance = guidance,
                modifier = Modifier.fillMaxSize(),
            )

            // Bottom "Na sua mira agora" HUD pill
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(10.dp),
                color = RadarColors.Panel.copy(alpha = 0.92f),
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, RadarColors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (inCrosshair != null) {
                        Text(
                            "Na mira: ${inCrosshair.label}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(inCrosshair.colorHex),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${inCrosshair.subtitle} • ${inCrosshair.altitudeDeg.roundToInt()}° elev",
                            fontSize = 10.5.sp,
                            color = RadarColors.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            "Aponte o celular para o céu — mostra astros, ISS, aviões e drones",
                            fontSize = 11.sp,
                            color = RadarColors.Muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SkyViewfinderCanvas(
    dome: StarCatalog.SkyDomeState,
    lookAzDeg: Double,
    lookAltDeg: Double,
    activeTarget: StarCatalog.SkyPointTarget?,
    guidance: StarCatalog.GuidanceDelta?,
    modifier: Modifier = Modifier,
) {
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 25f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK)
        }
    }
    val subPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 21f
            color = android.graphics.Color.argb(190, 148, 163, 184)
            setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK)
        }
    }

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val fovDeg = 72.0
        val pxPerDeg = (min(size.width, size.height) / fovDeg).toFloat()

        val lookAltR = Math.toRadians(lookAltDeg)
        val lookAzR = Math.toRadians(lookAzDeg)

        val fwdE = cos(lookAltR) * sin(lookAzR)
        val fwdN = cos(lookAltR) * cos(lookAzR)
        val fwdU = sin(lookAltR)

        val rightE = cos(lookAzR)
        val rightN = -sin(lookAzR)
        val rightU = 0.0

        val upE = -sin(lookAltR) * sin(lookAzR)
        val upN = -sin(lookAltR) * cos(lookAzR)
        val upU = cos(lookAltR)

        fun project(azDeg: Double, altDeg: Double): Offset? {
            val aR = Math.toRadians(altDeg)
            val zR = Math.toRadians(azDeg)
            val vx = cos(aR) * sin(zR)
            val vy = cos(aR) * cos(zR)
            val vz = sin(aR)

            val dotFwd = vx * fwdE + vy * fwdN + vz * fwdU
            if (dotFwd <= 0.15) return null
            val dotRight = vx * rightE + vy * rightN + vz * rightU
            val dotUp = vx * upE + vy * upN + vz * upU

            val angX = Math.toDegrees(atan2(dotRight, dotFwd))
            val angY = Math.toDegrees(atan2(dotUp, dotFwd))
            val sx = cx + (angX * pxPerDeg).toFloat()
            val sy = cy - (angY * pxPerDeg).toFloat()
            if (sx < -80f || sx > size.width + 80f || sy < -80f || sy > size.height + 80f) return null
            return Offset(sx, sy)
        }

        // 1) Draw altitude grid rings (0° horizon, 30°, 60°)
        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
        for (gridAlt in listOf(0.0, 30.0, 60.0)) {
            val path = Path()
            var started = false
            for (azStep in 0..360 step 5) {
                val p = project(azStep.toDouble(), gridAlt)
                if (p != null) {
                    if (!started) {
                        path.moveTo(p.x, p.y)
                        started = true
                    } else {
                        path.lineTo(p.x, p.y)
                    }
                } else {
                    started = false
                }
            }
            if (gridAlt == 0.0) {
                drawPath(path, Color(0xFF38BDF8).copy(alpha = 0.55f), style = Stroke(width = 2.4f))
            } else {
                drawPath(path, RadarColors.Border.copy(alpha = 0.55f), style = Stroke(width = 1.2f, pathEffect = dash))
            }
        }

        // Cardinal compass ticks
        val cardinals = listOf(
            0.0 to "N", 45.0 to "NE", 90.0 to "L", 135.0 to "SE",
            180.0 to "S", 225.0 to "SO", 270.0 to "O", 315.0 to "NO",
        )
        for ((cAz, cLabel) in cardinals) {
            val pt = project(cAz, 1.5) ?: continue
            labelPaint.color = if (cLabel == "N") android.graphics.Color.rgb(239, 68, 68) else android.graphics.Color.rgb(56, 189, 248)
            labelPaint.textSize = 27f
            drawContext.canvas.nativeCanvas.drawText(cLabel, pt.x - 12f, pt.y, labelPaint)
        }

        // 2) Constellation stick lines
        for (line in dome.constellationLines) {
            val p1 = project(line.az1, line.alt1) ?: continue
            val p2 = project(line.az2, line.alt2) ?: continue
            drawLine(
                color = Color(0xFF60A5FA).copy(alpha = 0.35f),
                start = p1,
                end = p2,
                strokeWidth = 2.0f,
                cap = StrokeCap.Round,
            )
        }

        // 3) Draw celestial bodies, satellites, airplanes, and drones with distinct shapes & colors
        val offscreenDrones = mutableListOf<StarCatalog.SkyPointTarget>()

        for (t in dome.targets) {
            if (t.altitudeDeg < -5.0 && t.id != activeTarget?.id && t.kind != StarCatalog.SkyPointKind.DRONE) continue
            val pt = project(t.azimuthDeg, t.altitudeDeg)
            val insideScreen = pt != null && pt.x in 18f..(size.width - 18f) && pt.y in 18f..(size.height - 18f)

            if (!insideScreen) {
                if (t.kind == StarCatalog.SkyPointKind.DRONE) {
                    offscreenDrones.add(t)
                }
                continue
            }

            val p = pt!!
            val col = Color(t.colorHex)
            val isTarget = t.id == activeTarget?.id

            when (t.kind) {
                StarCatalog.SkyPointKind.CONSTELLATION -> {
                    subPaint.color = android.graphics.Color.argb(170, 192, 132, 252)
                    drawContext.canvas.nativeCanvas.drawText(t.label.removePrefix("✦ "), p.x - 24f, p.y, subPaint)
                }
                StarCatalog.SkyPointKind.STAR -> {
                    val radius = ((3.2 - (t.mag ?: 2.0)) * 2.1).toFloat().coerceIn(2.6f, 8.5f)
                    drawCircle(col.copy(alpha = 0.25f), radius * 2.1f, p)
                    drawCircle(col, radius, p)
                    if ((t.mag ?: 3.0) <= 1.6 || isTarget) {
                        subPaint.color = android.graphics.Color.argb(215, 226, 232, 240)
                        drawContext.canvas.nativeCanvas.drawText(t.label.removePrefix("★ "), p.x + radius + 6f, p.y + 6f, subPaint)
                    }
                }
                StarCatalog.SkyPointKind.MOON, StarCatalog.SkyPointKind.SUN -> {
                    drawCircle(col.copy(alpha = 0.22f), 26f, p)
                    drawCircle(col, 13f, p)
                    labelPaint.color = android.graphics.Color.WHITE
                    labelPaint.textSize = 25f
                    drawContext.canvas.nativeCanvas.drawText(t.label, p.x + 18f, p.y + 8f, labelPaint)
                }
                StarCatalog.SkyPointKind.PLANET -> {
                    drawCircle(col.copy(alpha = 0.26f), 19f, p)
                    drawCircle(col, 8.5f, p)
                    labelPaint.color = android.graphics.Color.WHITE
                    labelPaint.textSize = 24f
                    drawContext.canvas.nativeCanvas.drawText(t.label, p.x + 14f, p.y + 7f, labelPaint)
                }
                StarCatalog.SkyPointKind.SATELLITE -> {
                    // Cyan Diamond shape for satellites / ISS
                    val r = 10f
                    val dia = Path().apply {
                        moveTo(p.x, p.y - r)
                        lineTo(p.x + r, p.y)
                        lineTo(p.x, p.y + r)
                        lineTo(p.x - r, p.y)
                        close()
                    }
                    drawCircle(col.copy(alpha = 0.22f), 20f, p)
                    drawPath(dia, col)
                    labelPaint.color = android.graphics.Color.rgb(56, 189, 248)
                    labelPaint.textSize = 23f
                    drawContext.canvas.nativeCanvas.drawText(t.label, p.x + 15f, p.y + 7f, labelPaint)
                }
                StarCatalog.SkyPointKind.AIRCRAFT -> {
                    // Magenta jet delta triangle for ADS-B Airplanes
                    val tri = Path().apply {
                        moveTo(p.x, p.y - 12f)
                        lineTo(p.x + 11f, p.y + 9f)
                        lineTo(p.x, p.y + 4f)
                        lineTo(p.x - 11f, p.y + 9f)
                        close()
                    }
                    drawCircle(col.copy(alpha = 0.24f), 22f, p)
                    drawPath(tri, col)
                    labelPaint.color = android.graphics.Color.rgb(232, 121, 249)
                    labelPaint.textSize = 23f
                    val txt = if (t.compactTag.isNotBlank()) "✈ ${t.compactTag}" else t.label
                    drawContext.canvas.nativeCanvas.drawText(txt, p.x + 16f, p.y + 7f, labelPaint)
                }
                StarCatalog.SkyPointKind.DRONE -> {
                    // Emerald X-quadcopter icon for OpenDroneID Drones!
                    drawCircle(col.copy(alpha = 0.28f), 26f, p)
                    drawLine(Color.White, Offset(p.x - 10f, p.y - 10f), Offset(p.x + 10f, p.y + 10f), strokeWidth = 3f)
                    drawLine(Color.White, Offset(p.x - 10f, p.y + 10f), Offset(p.x + 10f, p.y - 10f), strokeWidth = 3f)
                    for ((ox, oy) in listOf(-10f to -10f, 10f to -10f, -10f to 10f, 10f to 10f)) {
                        drawCircle(col, 5.5f, Offset(p.x + ox, p.y + oy), style = Stroke(width = 2.4f))
                    }
                    drawCircle(col, 5.5f, p)
                    labelPaint.color = android.graphics.Color.rgb(52, 211, 153)
                    labelPaint.textSize = 24f
                    val txt = if (t.compactTag.isNotBlank()) "🛸 ${t.compactTag}" else t.label
                    drawContext.canvas.nativeCanvas.drawText(txt, p.x + 18f, p.y + 7f, labelPaint)
                }
            }

            if (isTarget) {
                drawCircle(
                    color = RadarColors.Green,
                    radius = 29f,
                    center = p,
                    style = Stroke(width = 3.2f),
                )
            }
        }

        // 4) Edge-of-screen directional arrows for any detected Drones outside current FOV
        for (drone in offscreenDrones) {
            val dg = StarCatalog.computeGuidance(lookAzDeg, lookAltDeg, drone.azimuthDeg, drone.altitudeDeg)
            val ang = dg.screenAngleRad
            val padX = 36f
            val padY = 44f
            val dx = cos(ang).toFloat()
            val dy = sin(ang).toFloat()
            val tx = if (abs(dx) > 1e-4f) ((if (dx > 0) size.width - padX - cx else padX - cx) / dx) else Float.MAX_VALUE
            val ty = if (abs(dy) > 1e-4f) ((if (dy > 0) size.height - padY - cy else padY - cy) / dy) else Float.MAX_VALUE
            val tEdge = min(abs(tx), abs(ty))
            val ex = (cx + dx * tEdge).coerceIn(padX, size.width - padX)
            val ey = (cy + dy * tEdge).coerceIn(padY, size.height - padY)

            val col = Color(drone.colorHex)
            val tip = Offset(ex + dx * 16f, ey + dy * 16f)
            val left = Offset(ex - dy * 11f - dx * 6f, ey + dx * 11f - dy * 6f)
            val right = Offset(ex + dy * 11f - dx * 6f, ey - dx * 11f - dy * 6f)
            val edgeArrow = Path().apply {
                moveTo(tip.x, tip.y)
                lineTo(left.x, left.y)
                lineTo(right.x, right.y)
                close()
            }
            drawPath(edgeArrow, col)
            labelPaint.color = android.graphics.Color.rgb(52, 211, 153)
            labelPaint.textSize = 21f
            val shortTxt = drone.compactTag.ifBlank { drone.label }
            val textX = if (ex > cx) ex - 160f else ex + 18f
            drawContext.canvas.nativeCanvas.drawText("🛸 $shortTxt", textX.coerceIn(12f, size.width - 170f), ey + 7f, labelPaint)
        }

        // 5) Center crosshair reticle
        val reticleCol = if (guidance?.onTarget == true) RadarColors.Green else RadarColors.Cyan.copy(alpha = 0.8f)
        drawCircle(reticleCol, radius = 32f, center = Offset(cx, cy), style = Stroke(width = 2.2f))
        drawLine(reticleCol, Offset(cx - 46f, cy), Offset(cx - 18f, cy), strokeWidth = 2f)
        drawLine(reticleCol, Offset(cx + 18f, cy), Offset(cx + 46f, cy), strokeWidth = 2f)
        drawLine(reticleCol, Offset(cx, cy - 46f), Offset(cx, cy - 18f), strokeWidth = 2f)
        drawLine(reticleCol, Offset(cx, cy + 18f), Offset(cx, cy + 46f), strokeWidth = 2f)

        // 6) Orbiting reticle guidance arrow toward selected target
        if (guidance != null && activeTarget != null && activeTarget.altitudeDeg >= -2.0 && !guidance.onTarget) {
            val ang = guidance.screenAngleRad
            val arrowR = 64f
            val tip = Offset(cx + (cos(ang) * (arrowR + 18f)).toFloat(), cy + (sin(ang) * (arrowR + 18f)).toFloat())
            val left = Offset(cx + (cos(ang - 0.22) * arrowR).toFloat(), cy + (sin(ang - 0.22) * arrowR).toFloat())
            val right = Offset(cx + (cos(ang + 0.22) * arrowR).toFloat(), cy + (sin(ang + 0.22) * arrowR).toFloat())
            val arrowPath = Path().apply {
                moveTo(tip.x, tip.y)
                lineTo(left.x, left.y)
                lineTo(right.x, right.y)
                close()
            }
            drawPath(arrowPath, if (activeTarget.kind == StarCatalog.SkyPointKind.DRONE) Color(0xFF10B981) else RadarColors.Amber)
        }
    }
}
