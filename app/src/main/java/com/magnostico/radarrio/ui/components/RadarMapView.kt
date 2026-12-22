package com.magnostico.radarrio.ui.components

import android.graphics.*
import android.view.MotionEvent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.*

sealed class MapCameraCommand {
    data class CenterZoom(val lat: Double, val lon: Double, val zoom: Double, val seq: Long = System.nanoTime()) : MapCameraCommand()
    data class FitAirAlertCircle(val lat: Double, val lon: Double, val radiusM: Int, val seq: Long = System.nanoTime()) : MapCameraCommand()
    data class FitActiveTargets(val seq: Long = System.nanoTime()) : MapCameraCommand()
}

private fun tileSourceFor(style: MapTileStyle): OnlineTileSourceBase = when (style) {
    MapTileStyle.CARTO_DARK -> XYTileSource(
        "CartoDarkMatter", 0, 19, 256, ".png",
        arrayOf(
            "https://a.basemaps.cartocdn.com/dark_all/",
            "https://b.basemaps.cartocdn.com/dark_all/",
            "https://c.basemaps.cartocdn.com/dark_all/",
        )
    )
    MapTileStyle.GOOGLE_STREETS -> object : OnlineTileSourceBase(
        "GoogleStreets", 0, 20, 256, "", arrayOf("https://mt1.google.com/vt/lyrs=m")
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val z = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "https://mt1.google.com/vt/lyrs=m&x=$x&y=$y&z=$z"
        }
    }
    MapTileStyle.GOOGLE_HYBRID -> object : OnlineTileSourceBase(
        "GoogleHybrid", 0, 20, 256, "", arrayOf("https://mt1.google.com/vt/lyrs=y")
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val z = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "https://mt1.google.com/vt/lyrs=y&x=$x&y=$y&z=$z"
        }
    }
    MapTileStyle.OSM_STANDARD -> TileSourceFactory.MAPNIK
}

/**
 * Custom high-performance Canvas overlay rendering:
 *  - 2 corridor lanes (Av. Dom Helder Camara) + milestones
 *  - 3 alert radius rings (urgent bus, bus alert, airplane 4km)
 *  - GPS raw ghost dots & dashed link lines
 *  - Flight trails & rotated airplane vector icons + altitude pills
 *  - Directional bus markers with speed/distance tags
 *  - Home reference beacon + tap hit-testing for buses/planes/home move
 */
private class RadarCanvasOverlay(
    private val density: Float,
    var onBusTapped: (BusVehicle) -> Unit,
    var onFlightTapped: (FlightItem) -> Unit,
    var onHomePicked: (Double, Double) -> Unit,
) : Overlay() {

    var snapshot: RadarSnapshot = RadarSnapshot()
    var pinUnlocked: Boolean = false

    private val busHitAreas = mutableListOf<Pair<RectF, BusVehicle>>()
    private val flightHitAreas = mutableListOf<Pair<RectF, FlightItem>>()

    private val trackDir0Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 234, 88, 12)
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trackDir1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 2, 132, 199)
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val alertRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 245, 158, 11)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 6f * density), 0f)
    }
    private val alertRingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(22, 245, 158, 11)
        style = Paint.Style.FILL
    }
    private val urgentRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val urgentRingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(30, 239, 68, 68)
        style = Paint.Style.FILL
    }
    private val planeRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 192, 132, 252)
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(10f * density, 8f * density), 0f)
    }
    private val planeRingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(10, 168, 85, 247)
        style = Paint.Style.FILL
    }
    private val ghostLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 148, 163, 184)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }
    private val ghostDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 148, 163, 184)
        style = Paint.Style.FILL
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val reusePt = Point()
    private val reusePt2 = Point()
    private val reusePath = Path()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val snap = snapshot
        val cfg = snap.config
        val proj = mapView.projection
        val zoom = mapView.zoomLevelDouble

        val showBus = cfg.modoOled != OledMode.SO_AVIOES
        val showAir = (cfg.modoOled != OledMode.SO_ONIBUS) &&
            (cfg.modoOled == OledMode.SO_AVIOES || cfg.mostrarAvioesNoMapa)

        busHitAreas.clear()
        flightHitAreas.clear()

        // 1) Draw Corridor Lanes (Av. Dom Helder Camara) only when bus mode is active
        if (showBus && snap.corridor.loaded) {
            drawPolyline(canvas, proj, snap.corridor.dir0Track, trackDir0Paint)
            drawPolyline(canvas, proj, snap.corridor.dir1Track, trackDir1Paint)
            if (zoom >= 13.5) {
                snap.corridor.dir0Milestones.forEach { ms ->
                    proj.toPixels(GeoPoint(ms.lat, ms.lon), reusePt)
                    drawPill(canvas, reusePt.x.toFloat(), reusePt.y.toFloat(), "-${ms.metersBefore}m >CTR", Color.argb(215, 15, 23, 42), Color.rgb(245, 158, 11), Color.rgb(253, 230, 138), 9.5f)
                }
                snap.corridor.dir1Milestones.forEach { ms ->
                    proj.toPixels(GeoPoint(ms.lat, ms.lon), reusePt)
                    drawPill(canvas, reusePt.x.toFloat(), reusePt.y.toFloat(), "-${ms.metersBefore}m >NS", Color.argb(215, 15, 23, 42), Color.rgb(56, 189, 248), Color.rgb(186, 230, 253), 9.5f)
                }
            }
        }

        // 2) Alert radius rings around Home
        val homeGeo = GeoPoint(cfg.homeLat, cfg.homeLon)
        proj.toPixels(homeGeo, reusePt)
        val hx = reusePt.x.toFloat()
        val hy = reusePt.y.toFloat()
        val pxPerMeter = proj.metersToPixels(1000f) / 1000f

        if (showAir) {
            val rAir = cfg.alertaAviaoM * pxPerMeter
            if (rAir in 6f..6000f) {
                canvas.drawCircle(hx, hy, rAir, planeRingFill)
                canvas.drawCircle(hx, hy, rAir, planeRingStroke)
            }
        }
        if (showBus) {
            val rBus = cfg.alertaMetros * pxPerMeter
            if (rBus in 4f..3500f) {
                canvas.drawCircle(hx, hy, rBus, alertRingFill)
                canvas.drawCircle(hx, hy, rBus, alertRingStroke)
            }
            val rUrg = cfg.urgenteMetros * pxPerMeter
            if (rUrg in 3f..3500f) {
                canvas.drawCircle(hx, hy, rUrg, urgentRingFill)
                canvas.drawCircle(hx, hy, rUrg, urgentRingStroke)
            }
        }

        // 3) Home Pin
        drawHomeBeacon(canvas, hx, hy)

        // 4) Buses (GPS Ghost + Marker + Direction Arrow + Tag)
        if (showBus) {
            snap.buses.forEach { bus ->
                proj.toPixels(GeoPoint(bus.lat, bus.lon), reusePt)
                val bx = reusePt.x.toFloat()
                val by = reusePt.y.toFloat()
                if (bx < -100 || bx > canvas.width + 100 || by < -100 || by > canvas.height + 100) return@forEach

                if (cfg.mostrarSombraGps && bus.avancoM >= 8) {
                    proj.toPixels(GeoPoint(bus.rawLat, bus.rawLon), reusePt2)
                    canvas.drawLine(reusePt2.x.toFloat(), reusePt2.y.toFloat(), bx, by, ghostLinePaint)
                    canvas.drawCircle(reusePt2.x.toFloat(), reusePt2.y.toFloat(), 3.5f * density, ghostDotPaint)
                }

                val bodyColor = when {
                    bus.emAlerta -> Color.rgb(220, 38, 38)
                    bus.recemPassou -> Color.rgb(22, 163, 74)
                    bus.velKmh == 0 -> Color.rgb(100, 116, 139)
                    bus.directionId == 0 -> Color.rgb(234, 88, 12)
                    bus.directionId == 1 -> Color.rgb(2, 132, 199)
                    else -> Color.rgb(37, 99, 235)
                }
                val borderCol = when {
                    bus.emAlerta -> Color.rgb(254, 202, 202)
                    bus.recemPassou -> Color.rgb(134, 239, 172)
                    bus.directionId == 0 -> Color.rgb(245, 158, 11)
                    bus.directionId == 1 -> Color.rgb(56, 189, 248)
                    else -> Color.rgb(148, 163, 184)
                }

                bus.bearing?.let { brg ->
                    canvas.save()
                    canvas.translate(bx, by)
                    canvas.rotate(brg.toFloat())
                    reusePath.reset()
                    val r = 13.5f * density
                    reusePath.moveTo(0f, -r - 7f * density)
                    reusePath.lineTo(-5.5f * density, -r + 1f * density)
                    reusePath.lineTo(5.5f * density, -r + 1f * density)
                    reusePath.close()
                    fillPaint.color = Color.rgb(253, 224, 71)
                    canvas.drawPath(reusePath, fillPaint)
                    canvas.restore()
                }

                if (bus.emAlerta) {
                    fillPaint.color = Color.argb(85, 239, 68, 68)
                    canvas.drawCircle(bx, by, 18f * density, fillPaint)
                }

                val rad = 12f * density
                fillPaint.color = bodyColor
                canvas.drawCircle(bx, by, rad, fillPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 2f * density
                canvas.drawCircle(bx, by, rad, strokePaint)

                textPaint.textSize = 9.5f * density
                textPaint.color = Color.WHITE
                val shortLine = bus.linha.filter { it.isDigit() }.takeLast(3).ifEmpty { "B" }
                canvas.drawText(shortLine, bx, by + 3.5f * density, textPaint)

                val distTxt = GeoMath.formatDist(bus.distM, bus.recemPassou)
                val tagBg = if (bus.emAlerta) Color.rgb(185, 28, 28) else Color.argb(230, 15, 23, 42)
                drawPill(canvas, bx, by + 21f * density, "$distTxt • ${bus.velKmh}km/h", tagBg, borderCol, Color.WHITE, 9.5f)

                busHitAreas.add(RectF(bx - 28f * density, by - 22f * density, bx + 28f * density, by + 30f * density) to bus)
            }
        }

        // 5) Airplanes (Trails + Rotated Vector Aircraft + Tag)
        if (showAir) {
            snap.flights.forEach { fl ->
                proj.toPixels(GeoPoint(fl.lat, fl.lon), reusePt)
                val px = reusePt.x.toFloat()
                val py = reusePt.y.toFloat()

                val planeCol = when {
                    fl.emAlerta -> Color.rgb(239, 68, 68)
                    fl.altM < 1800 -> Color.rgb(232, 121, 249)
                    fl.altM < 4000 -> Color.rgb(192, 132, 252)
                    else -> Color.rgb(56, 189, 248)
                }

                // Draw trail
                if (fl.trail.size >= 2) {
                    trailPaint.color = Color.argb(145, Color.red(planeCol), Color.green(planeCol), Color.blue(planeCol))
                    drawPolyline(canvas, proj, fl.trail, trailPaint)
                }

                if (px < -100 || px > canvas.width + 100 || py < -100 || py > canvas.height + 100) return@forEach

                if (fl.emAlerta) {
                    fillPaint.color = Color.argb(85, 217, 70, 239)
                    canvas.drawCircle(px, py, 20f * density, fillPaint)
                }

                drawAirplaneVector(canvas, px, py, fl.track.toFloat(), planeCol)

                val altTxt = if (fl.altM >= 1000) "${"%.1f".format(fl.altM / 1000.0)}km" else "${fl.altM}m"
                val tagBg = if (fl.emAlerta) Color.rgb(147, 51, 234) else Color.argb(230, 30, 12, 48)
                val tagBorder = if (fl.emAlerta) Color.rgb(253, 224, 71) else Color.rgb(192, 132, 252)
                drawPill(canvas, px, py + 20f * density, "${fl.callsign} • $altTxt", tagBg, tagBorder, Color.WHITE, 9.5f)

                flightHitAreas.add(RectF(px - 30f * density, py - 24f * density, px + 30f * density, py + 30f * density) to fl)
            }
        }
    }

    private fun drawPolyline(canvas: Canvas, proj: org.osmdroid.views.Projection, pts: List<Pair<Double, Double>>, paint: Paint) {
        if (pts.size < 2) return
        reusePath.reset()
        pts.forEachIndexed { idx, (la, lo) ->
            proj.toPixels(GeoPoint(la, lo), reusePt)
            if (idx == 0) reusePath.moveTo(reusePt.x.toFloat(), reusePt.y.toFloat())
            else reusePath.lineTo(reusePt.x.toFloat(), reusePt.y.toFloat())
        }
        canvas.drawPath(reusePath, paint)
    }

    private fun drawHomeBeacon(canvas: Canvas, x: Float, y: Float) {
        fillPaint.color = Color.argb(60, 253, 224, 71)
        canvas.drawCircle(x, y, 16f * density, fillPaint)
        fillPaint.color = Color.rgb(15, 23, 42)
        canvas.drawCircle(x, y, 9f * density, fillPaint)
        strokePaint.color = Color.rgb(253, 224, 71)
        strokePaint.strokeWidth = 2.5f * density
        canvas.drawCircle(x, y, 9f * density, strokePaint)
        fillPaint.color = Color.rgb(253, 224, 71)
        canvas.drawCircle(x, y, 3.5f * density, fillPaint)
        drawPill(canvas, x, y - 19f * density, "MEU PONTO", Color.rgb(15, 23, 42), Color.rgb(253, 224, 71), Color.rgb(253, 224, 71), 9f)
    }

    private fun drawAirplaneVector(canvas: Canvas, x: Float, y: Float, headingDeg: Float, color: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(headingDeg)
        val s = density * 1.15f
        reusePath.reset()
        // Crisp aircraft silhouette pointing North (0 deg)
        reusePath.moveTo(0f, -11f * s)
        reusePath.lineTo(2.2f * s, -4f * s)
        reusePath.lineTo(11f * s, 2f * s)
        reusePath.lineTo(11f * s, 4.5f * s)
        reusePath.lineTo(2.2f * s, 1.5f * s)
        reusePath.lineTo(2f * s, 7.5f * s)
        reusePath.lineTo(5.5f * s, 10f * s)
        reusePath.lineTo(5.5f * s, 11.5f * s)
        reusePath.lineTo(0f, 9.8f * s)
        reusePath.lineTo(-5.5f * s, 11.5f * s)
        reusePath.lineTo(-5.5f * s, 10f * s)
        reusePath.lineTo(-2f * s, 7.5f * s)
        reusePath.lineTo(-2.2f * s, 1.5f * s)
        reusePath.lineTo(-11f * s, 4.5f * s)
        reusePath.lineTo(-11f * s, 2f * s)
        reusePath.lineTo(-2.2f * s, -4f * s)
        reusePath.close()

        fillPaint.color = color
        canvas.drawPath(reusePath, fillPaint)
        strokePaint.color = Color.rgb(15, 23, 42)
        strokePaint.strokeWidth = 1.4f * density
        canvas.drawPath(reusePath, strokePaint)
        canvas.restore()
    }

    private fun drawPill(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        text: String,
        bgColor: Int,
        borderColor: Int,
        textColor: Int,
        spSize: Float,
    ) {
        textPaint.textSize = spSize * density
        val w = textPaint.measureText(text)
        val padH = 5.5f * density
        val padV = 3f * density
        val halfH = (spSize * density) * 0.55f + padV
        val rect = RectF(cx - w / 2f - padH, cy - halfH, cx + w / 2f + padH, cy + halfH)
        fillPaint.color = bgColor
        canvas.drawRoundRect(rect, halfH, halfH, fillPaint)
        strokePaint.color = borderColor
        strokePaint.strokeWidth = 1.3f * density
        canvas.drawRoundRect(rect, halfH, halfH, strokePaint)
        textPaint.color = textColor
        canvas.drawText(text, cx, cy + (spSize * density) * 0.34f, textPaint)
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val x = e.x
        val y = e.y
        if (pinUnlocked) {
            val gp = mapView.projection.fromPixels(x.toInt(), y.toInt()) as GeoPoint
            onHomePicked(gp.latitude, gp.longitude)
            return true
        }
        // Check planes first (usually on top), then buses
        flightHitAreas.asReversed().firstOrNull { it.first.contains(x, y) }?.let {
            onFlightTapped(it.second)
            return true
        }
        busHitAreas.asReversed().firstOrNull { it.first.contains(x, y) }?.let {
            onBusTapped(it.second)
            return true
        }
        return false
    }
}

@Composable
fun RadarMapView(
    snapshot: RadarSnapshot,
    pinUnlocked: Boolean,
    cameraCommand: MapCameraCommand?,
    onBusSelected: (BusVehicle) -> Unit,
    onFlightSelected: (FlightItem) -> Unit,
    onHomePicked: (Double, Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnBus by rememberUpdatedState(onBusSelected)
    val latestOnFlight by rememberUpdatedState(onFlightSelected)
    val latestOnHome by rememberUpdatedState(onHomePicked)

    var lastAppliedStyle by remember { mutableStateOf<MapTileStyle?>(null) }
    var lastAppliedCommand by remember { mutableStateOf<MapCameraCommand?>(null) }
    var overlayRef by remember { mutableStateOf<RadarCanvasOverlay?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val density = ctx.resources.displayMetrics.density
            val ov = RadarCanvasOverlay(
                density = density,
                onBusTapped = { latestOnBus(it) },
                onFlightTapped = { latestOnFlight(it) },
                onHomePicked = { la, lo -> latestOnHome(la, lo) },
            ).also { overlayRef = it }

            MapView(ctx).apply {
                setTileSource(tileSourceFor(snapshot.config.mapStyle))
                lastAppliedStyle = snapshot.config.mapStyle
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 7.0
                maxZoomLevel = 19.5
                controller.setZoom(15.5)
                controller.setCenter(GeoPoint(snapshot.config.homeLat, snapshot.config.homeLon))
                overlays.add(ov)
            }
        },
        update = { mapView ->
            if (lastAppliedStyle != snapshot.config.mapStyle) {
                mapView.setTileSource(tileSourceFor(snapshot.config.mapStyle))
                lastAppliedStyle = snapshot.config.mapStyle
            }

            overlayRef?.let { ov ->
                ov.snapshot = snapshot
                ov.pinUnlocked = pinUnlocked
                ov.onBusTapped = { latestOnBus(it) }
                ov.onFlightTapped = { latestOnFlight(it) }
                ov.onHomePicked = { la, lo -> latestOnHome(la, lo) }
            }

            if (cameraCommand != null && cameraCommand != lastAppliedCommand) {
                lastAppliedCommand = cameraCommand
                when (cameraCommand) {
                    is MapCameraCommand.CenterZoom -> {
                        mapView.controller.animateTo(
                            GeoPoint(cameraCommand.lat, cameraCommand.lon),
                            cameraCommand.zoom,
                            450L,
                        )
                    }
                    is MapCameraCommand.FitAirAlertCircle -> {
                        val rMeters = cameraCommand.radiusM.coerceAtLeast(1500).toDouble()
                        val dLat = (rMeters / 111320.0) * 1.15
                        val dLon = (rMeters / (111320.0 * max(0.2, cos(Math.toRadians(cameraCommand.lat))))) * 1.15
                        val box = org.osmdroid.util.BoundingBox(
                            cameraCommand.lat + dLat,
                            cameraCommand.lon + dLon,
                            cameraCommand.lat - dLat,
                            cameraCommand.lon - dLon,
                        )
                        mapView.zoomToBoundingBox(box, true, 48, 12.2, 450L)
                    }
                    is MapCameraCommand.FitActiveTargets -> {
                        val mode = snapshot.config.modoOled
                        val pts = mutableListOf(GeoPoint(snapshot.config.homeLat, snapshot.config.homeLon))
                        if (mode != OledMode.SO_AVIOES) {
                            snapshot.buses.forEach { pts.add(GeoPoint(it.lat, it.lon)) }
                        }
                        if (mode != OledMode.SO_ONIBUS) {
                            snapshot.flights.forEach { pts.add(GeoPoint(it.lat, it.lon)) }
                        }
                        if (pts.size >= 2) {
                            val box = org.osmdroid.util.BoundingBox.fromGeoPoints(pts)
                            val maxZ = if (mode == OledMode.SO_AVIOES) 12.0 else 15.0
                            mapView.zoomToBoundingBox(box.increaseByScale(1.2f), true, 60, maxZ, 450L)
                        } else {
                            mapView.controller.animateTo(pts.first(), if (mode == OledMode.SO_AVIOES) 10.5 else 15.0, 450L)
                        }
                    }
                }
            }

            mapView.invalidate()
        },
    )
}
