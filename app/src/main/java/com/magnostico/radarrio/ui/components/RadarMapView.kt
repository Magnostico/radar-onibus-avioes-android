package com.magnostico.radarrio.ui.components

import android.graphics.*
import android.view.MotionEvent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import kotlinx.coroutines.isActive
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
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

private class VisualTrackState(
    var curLat: Double,
    var curLon: Double,
    var curBearing: Double,
    var anchorLat: Double,
    var anchorLon: Double,
    var targetBearing: Double,
    var velMs: Double,
    var anchorTimeNs: Long,
    var moving: Boolean,
)

// Native GPU Dark Radar filter over Google Streets tiles:
// Invert + 180-deg hue rotation (keeps blue water & green parks natural) +
// 45% saturation (reduces POI clutter) + deep AMOLED slate-navy radar contrast (#0B1120).
private val DARK_RADAR_COLOR_FILTER = ColorMatrixColorFilter(
    ColorMatrix(
        floatArrayOf(
            0.1480f, -1.0885f, -0.1095f, 0f, 269.75f,
            -0.3400f, -0.6453f, -0.1147f, 0f, 289.50f,
            -0.3771f, -1.2647f, 0.4218f, 0f, 333.10f,
            0f, 0f, 0f, 1f, 0f,
        )
    )
)

private val GOOGLE_STREETS_TILE_SOURCE: OnlineTileSourceBase = object : OnlineTileSourceBase(
    "GoogleStreets", 0, 20, 256, "", arrayOf("https://mt1.google.com/vt/lyrs=m")
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "https://mt1.google.com/vt/lyrs=m&x=$x&y=$y&z=$z"
    }
}

private val GOOGLE_HYBRID_TILE_SOURCE: OnlineTileSourceBase = object : OnlineTileSourceBase(
    "GoogleHybrid", 0, 20, 256, "", arrayOf("https://mt1.google.com/vt/lyrs=y")
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "https://mt1.google.com/vt/lyrs=y&x=$x&y=$y&z=$z"
    }
}

private fun tileSourceFor(style: MapTileStyle): OnlineTileSourceBase = when (style) {
    // CartoDB dark_all now requires a paid API key; reuse Google Streets with GPU Dark Radar filter
    MapTileStyle.CARTO_DARK -> GOOGLE_STREETS_TILE_SOURCE
    MapTileStyle.GOOGLE_STREETS -> GOOGLE_STREETS_TILE_SOURCE
    MapTileStyle.GOOGLE_HYBRID -> GOOGLE_HYBRID_TILE_SOURCE
    MapTileStyle.OSM_STANDARD -> TileSourceFactory.MAPNIK
}

private fun applyMapStyle(mapView: MapView, style: MapTileStyle, forceTileSource: Boolean = false) {
    val source = tileSourceFor(style)
    if (forceTileSource || mapView.tileProvider.tileSource.name() != source.name()) {
        mapView.setTileSource(source)
    }
    val filter = if (style == MapTileStyle.CARTO_DARK) DARK_RADAR_COLOR_FILTER else null
    mapView.overlayManager.tilesOverlay.setColorFilter(filter)
    mapView.invalidate()
}

private fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double =
    ((toDeg - fromDeg + 540.0) % 360.0) - 180.0

/**
 * Custom 60 FPS Canvas overlay rendering:
 *  - 2 corridor lanes (Av. Dom Helder Camara) + milestones
 *  - 3 alert radius rings (urgent bus, bus alert, airplane alert)
 *  - GPS raw ghost dots & dashed link lines
 *  - Smooth 60 FPS interpolated buses with crisp vector Bus icon + rotating heading arrow
 *  - Smooth 60 FPS interpolated airplanes with live-attached flight trails & rotated aircraft silhouette
 *  - Home reference beacon + tap hit-testing
 */
private class RadarCanvasOverlay(
    private val density: Float,
    var onBusTapped: (BusVehicle) -> Unit,
    var onFlightTapped: (FlightItem) -> Unit,
    var onDroneTapped: (DroneDetection) -> Unit,
    var onHomePicked: (Double, Double) -> Unit,
) : Overlay() {

    var snapshot: RadarSnapshot = RadarSnapshot()
    var droneSnapshot: DroneSnapshot = DroneSnapshot()
    var pinUnlocked: Boolean = false

    private val busVisuals = HashMap<String, VisualTrackState>()
    private val flightVisuals = HashMap<String, VisualTrackState>()
    private var lastFrameNs: Long = 0L
    private var animPhase: Float = 0f

    private val busHitAreas = mutableListOf<Pair<RectF, BusVehicle>>()
    private val flightHitAreas = mutableListOf<Pair<RectF, FlightItem>>()
    private val droneHitAreas = mutableListOf<Pair<RectF, DroneDetection>>()

    private val droneRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val pilotLinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 251, 191, 36)
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }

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
    private val reuseRect = RectF()

    private var lastSyncedSnap: RadarSnapshot? = null

    fun syncTargets(snap: RadarSnapshot) {
        if (snap === lastSyncedSnap) return
        lastSyncedSnap = snap
        snapshot = snap
        val nowNs = System.nanoTime()

        val activeBusIds = HashSet<String>(snap.buses.size)
        for (bus in snap.buses) {
            activeBusIds.add(bus.id)
            val brg = bus.bearing ?: busVisuals[bus.id]?.targetBearing ?: 0.0
            val reportedVelMs = bus.velKmh / 3.6
            val st = busVisuals[bus.id]
            if (st == null) {
                busVisuals[bus.id] = VisualTrackState(
                    curLat = bus.lat,
                    curLon = bus.lon,
                    curBearing = brg,
                    anchorLat = bus.lat,
                    anchorLon = bus.lon,
                    targetBearing = brg,
                    velMs = reportedVelMs,
                    anchorTimeNs = nowNs,
                    moving = bus.velKmh >= 3 && bus.idadeS < 40,
                )
            } else {
                val movedAnchor = GeoMath.distMeters(st.anchorLat, st.anchorLon, bus.lat, bus.lon)
                val dtAnchorS = ((nowNs - st.anchorTimeNs) / 1e9).coerceAtLeast(0.25)
                val curGap = GeoMath.distMeters(st.curLat, st.curLon, bus.lat, bus.lon)
                if (curGap > 1200.0) {
                    st.curLat = bus.lat
                    st.curLon = bus.lon
                    st.curBearing = brg
                }
                if (movedAnchor >= 0.8) {
                    val obsVel = (movedAnchor / dtAnchorS).coerceIn(0.0, 24.0)
                    st.anchorLat = bus.lat
                    st.anchorLon = bus.lon
                    st.targetBearing = brg
                    st.velMs = if (reportedVelMs > 0.8) (0.5 * reportedVelMs + 0.5 * obsVel) else obsVel
                    st.anchorTimeNs = nowNs
                    st.moving = st.velMs >= 0.8 && bus.idadeS < 45
                } else if (dtAnchorS >= 0.9) {
                    // Authoritative engine held position (e.g. stopped at traffic light): stop gently without oscillating
                    st.moving = false
                    st.velMs = 0.0
                    st.targetBearing = brg
                }
            }
        }
        busVisuals.keys.retainAll(activeBusIds)

        val activeFlightIds = HashSet<String>(snap.flights.size)
        for (fl in snap.flights) {
            activeFlightIds.add(fl.icao24)
            val reportedVelMs = fl.velKmh / 3.6
            val st = flightVisuals[fl.icao24]
            if (st == null) {
                flightVisuals[fl.icao24] = VisualTrackState(
                    curLat = fl.lat,
                    curLon = fl.lon,
                    curBearing = fl.track,
                    anchorLat = fl.lat,
                    anchorLon = fl.lon,
                    targetBearing = fl.track,
                    velMs = reportedVelMs,
                    anchorTimeNs = nowNs,
                    moving = fl.velKmh >= 40 && fl.idadeS < 35,
                )
            } else {
                val movedAnchor = GeoMath.distMeters(st.anchorLat, st.anchorLon, fl.lat, fl.lon)
                val dtAnchorS = ((nowNs - st.anchorTimeNs) / 1e9).coerceAtLeast(0.25)
                val curGap = GeoMath.distMeters(st.curLat, st.curLon, fl.lat, fl.lon)
                if (curGap > 5000.0) {
                    st.curLat = fl.lat
                    st.curLon = fl.lon
                    st.curBearing = fl.track
                }
                if (movedAnchor >= 5.0) {
                    val obsVel = (movedAnchor / dtAnchorS).coerceIn(0.0, 340.0)
                    st.anchorLat = fl.lat
                    st.anchorLon = fl.lon
                    st.targetBearing = fl.track
                    st.velMs = if (reportedVelMs > 10.0) (0.65 * reportedVelMs + 0.35 * obsVel) else obsVel
                    st.anchorTimeNs = nowNs
                    st.moving = st.velMs >= 10.0 && fl.idadeS < 35
                } else if (dtAnchorS >= 1.5) {
                    st.moving = false
                    st.velMs = 0.0
                    st.targetBearing = fl.track
                }
            }
        }
        flightVisuals.keys.retainAll(activeFlightIds)
    }

    /**
     * Advances every bus and airplane smoothly at 60 FPS using sub-second dead-reckoning
     * plus exponential convergence toward the latest authoritative 1 Hz anchor.
     */
    fun stepAnimation(frameTimeNs: Long): Boolean {
        val dtS = if (lastFrameNs == 0L) 0.016 else ((frameTimeNs - lastFrameNs) / 1e9).coerceIn(0.001, 0.06)
        lastFrameNs = frameTimeNs
        animPhase = ((animPhase + dtS.toFloat() * 0.85f) % 1f)

        val busAlpha = 1.0 - exp(-dtS / 0.55)
        val busBrgAlpha = 1.0 - exp(-dtS / 0.35)
        for (st in busVisuals.values) {
            val elapsed = ((frameTimeNs - st.anchorTimeNs) / 1e9).coerceIn(0.0, 1.15)
            val (refLat, refLon) = if (st.moving && st.velMs > 0.5) {
                GeoMath.advanceCoord(st.anchorLat, st.anchorLon, st.targetBearing, st.velMs * elapsed)
            } else {
                st.anchorLat to st.anchorLon
            }
            st.curLat += (refLat - st.curLat) * busAlpha
            st.curLon += (refLon - st.curLon) * busAlpha
            st.curBearing = (st.curBearing + shortestAngleDelta(st.curBearing, st.targetBearing) * busBrgAlpha + 360.0) % 360.0
        }

        val flAlpha = 1.0 - exp(-dtS / 0.45)
        val flBrgAlpha = 1.0 - exp(-dtS / 0.40)
        for (st in flightVisuals.values) {
            val elapsed = ((frameTimeNs - st.anchorTimeNs) / 1e9).coerceIn(0.0, 1.25)
            val (refLat, refLon) = if (st.moving && st.velMs > 10.0) {
                GeoMath.advanceCoord(st.anchorLat, st.anchorLon, st.targetBearing, st.velMs * elapsed)
            } else {
                st.anchorLat to st.anchorLon
            }
            st.curLat += (refLat - st.curLat) * flAlpha
            st.curLon += (refLon - st.curLon) * flAlpha
            st.curBearing = (st.curBearing + shortestAngleDelta(st.curBearing, st.targetBearing) * flBrgAlpha + 360.0) % 360.0
        }

        return busVisuals.isNotEmpty() || flightVisuals.isNotEmpty() || droneSnapshot.drones.isNotEmpty()
    }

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
        droneHitAreas.clear()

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
        if (droneSnapshot.config.showOnMap && droneSnapshot.drones.isNotEmpty()) {
            val rDrone = droneSnapshot.config.alertRadiusM * pxPerMeter
            if (rDrone in 6f..3500f) {
                canvas.drawCircle(hx, hy, rDrone, droneRingStroke)
            }
        }

        // 3) Home Pin
        drawHomeBeacon(canvas, hx, hy)

        // 4) Buses (Smooth 60 FPS position + Crisp Vector Bus Icon + Animated Heading Arrow)
        if (showBus) {
            val showLinePrefix = cfg.filtroLinha.isBlank()
            snap.buses.forEach { bus ->
                val vis = busVisuals[bus.id]
                val drawLat = vis?.curLat ?: bus.lat
                val drawLon = vis?.curLon ?: bus.lon
                val drawBrg = vis?.curBearing ?: bus.bearing

                proj.toPixels(GeoPoint(drawLat, drawLon), reusePt)
                val bx = reusePt.x.toFloat()
                val by = reusePt.y.toFloat()
                if (bx < -100 || bx > canvas.width + 100 || by < -100 || by > canvas.height + 100) return@forEach

                if (cfg.mostrarSombraGps && bus.avancoM >= 8) {
                    proj.toPixels(GeoPoint(bus.rawLat, bus.rawLon), reusePt2)
                    canvas.drawLine(reusePt2.x.toFloat(), reusePt2.y.toFloat(), bx, by, ghostLinePaint)
                    canvas.drawCircle(reusePt2.x.toFloat(), reusePt2.y.toFloat(), 3.2f * density, ghostDotPaint)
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

                // Animated live pulse ring for moving or alert buses
                if (bus.emAlerta) {
                    val pulseR = (15f + 11f * animPhase) * density
                    val pulseAlpha = ((1f - animPhase) * 145f).toInt().coerceIn(0, 255)
                    fillPaint.color = Color.argb(pulseAlpha, 239, 68, 68)
                    canvas.drawCircle(bx, by, pulseR, fillPaint)
                } else if (bus.velKmh >= 4) {
                    val pulseR = (14.5f + 6.5f * animPhase) * density
                    val pulseAlpha = ((1f - animPhase) * 85f).toInt().coerceIn(0, 255)
                    strokePaint.color = Color.argb(pulseAlpha, Color.red(borderCol), Color.green(borderCol), Color.blue(borderCol))
                    strokePaint.strokeWidth = 1.6f * density
                    canvas.drawCircle(bx, by, pulseR, strokePaint)
                }

                // Smoothly rotated directional chevron/arrow
                if (drawBrg != null) {
                    canvas.save()
                    canvas.translate(bx, by)
                    canvas.rotate(drawBrg.toFloat())
                    reusePath.reset()
                    val r = 15.5f * density
                    reusePath.moveTo(0f, -r - 7.5f * density)
                    reusePath.lineTo(-6f * density, -r + 1.5f * density)
                    reusePath.lineTo(6f * density, -r + 1.5f * density)
                    reusePath.close()
                    fillPaint.color = Color.rgb(253, 224, 71)
                    canvas.drawPath(reusePath, fillPaint)
                    strokePaint.color = Color.rgb(15, 23, 42)
                    strokePaint.strokeWidth = 1f * density
                    canvas.drawPath(reusePath, strokePaint)
                    canvas.restore()
                }

                // Crisp Vector Bus Marker Badge
                drawBusMarkerIcon(canvas, bx, by, bodyColor)

                // Distance + Speed pill underneath
                val distTxt = GeoMath.formatDist(bus.distM, bus.recemPassou)
                val labelTxt = if (showLinePrefix) "${bus.linha} • $distTxt • ${bus.velKmh}km/h" else "$distTxt • ${bus.velKmh}km/h"
                val tagBg = if (bus.emAlerta) Color.rgb(185, 28, 28) else Color.argb(232, 15, 23, 42)
                drawPill(canvas, bx, by + 23.5f * density, labelTxt, tagBg, borderCol, Color.WHITE, 9.5f)

                busHitAreas.add(RectF(bx - 30f * density, by - 24f * density, bx + 30f * density, by + 32f * density) to bus)
            }
        }

        // 5) Airplanes (Smooth 60 FPS Position + Live Trail + Rotated Vector Aircraft)
        if (showAir) {
            snap.flights.forEach { fl ->
                val vis = flightVisuals[fl.icao24]
                val drawLat = vis?.curLat ?: fl.lat
                val drawLon = vis?.curLon ?: fl.lon
                val drawTrk = vis?.curBearing ?: fl.track

                proj.toPixels(GeoPoint(drawLat, drawLon), reusePt)
                val px = reusePt.x.toFloat()
                val py = reusePt.y.toFloat()

                val planeCol = when {
                    fl.emAlerta -> Color.rgb(239, 68, 68)
                    fl.altM < 1800 -> Color.rgb(232, 121, 249)
                    fl.altM < 4000 -> Color.rgb(192, 132, 252)
                    else -> Color.rgb(56, 189, 248)
                }

                // Draw trail attached continuously to the live animated plane position
                if (fl.trail.isNotEmpty()) {
                    trailPaint.color = Color.argb(145, Color.red(planeCol), Color.green(planeCol), Color.blue(planeCol))
                    drawPolylineWithTail(canvas, proj, fl.trail, px, py, trailPaint)
                }

                if (px < -100 || px > canvas.width + 100 || py < -100 || py > canvas.height + 100) return@forEach

                if (fl.emAlerta) {
                    val pulseR = (16f + 12f * animPhase) * density
                    val pulseAlpha = ((1f - animPhase) * 140f).toInt().coerceIn(0, 255)
                    fillPaint.color = Color.argb(pulseAlpha, 217, 70, 239)
                    canvas.drawCircle(px, py, pulseR, fillPaint)
                }

                drawAirplaneVector(canvas, px, py, drawTrk.toFloat(), planeCol)

                val altTxt = if (fl.altM >= 1000) "${"%.1f".format(fl.altM / 1000.0)}km" else "${fl.altM}m"
                val tagBg = if (fl.emAlerta) Color.rgb(147, 51, 234) else Color.argb(232, 30, 12, 48)
                val tagBorder = if (fl.emAlerta) Color.rgb(253, 224, 71) else Color.rgb(192, 132, 252)
                drawPill(canvas, px, py + 20f * density, "${fl.callsign} • $altTxt", tagBg, tagBorder, Color.WHITE, 9.5f)

                flightHitAreas.add(RectF(px - 30f * density, py - 24f * density, px + 30f * density, py + 30f * density) to fl)
            }
        }

        // 6) Drones (OpenDroneID Remote ID: Rotating Quadcopter Icon + Label + Trail + Linked Pilot Marker)
        if (droneSnapshot.config.showOnMap && droneSnapshot.drones.isNotEmpty()) {
            droneSnapshot.drones.forEach { drone ->
                val dLat = drone.lat ?: return@forEach
                val dLon = drone.lon ?: return@forEach

                proj.toPixels(GeoPoint(dLat, dLon), reusePt)
                val dx = reusePt.x.toFloat()
                val dy = reusePt.y.toFloat()

                val droneCol = when {
                    drone.signalLost -> Color.rgb(148, 163, 184)
                    drone.inAlertRadius -> Color.rgb(16, 185, 129)
                    else -> Color.rgb(20, 184, 166)
                }

                // Draw recent trajectory trail
                if (drone.trail.isNotEmpty()) {
                    trailPaint.color = Color.argb(165, Color.red(droneCol), Color.green(droneCol), Color.blue(droneCol))
                    drawPolylineWithTail(canvas, proj, drone.trail, dx, dy, trailPaint)
                }

                // Draw pilot / takeoff marker + dashed link line to drone when transmitted
                if (drone.pilotLat != null && drone.pilotLon != null) {
                    proj.toPixels(GeoPoint(drone.pilotLat, drone.pilotLon), reusePt2)
                    val px = reusePt2.x.toFloat()
                    val py = reusePt2.y.toFloat()
                    canvas.drawLine(px, py, dx, dy, pilotLinkPaint)
                    drawPilotMarker(canvas, px, py, drone.pilotLocationTypeLabel)
                }

                if (dx < -120 || dx > canvas.width + 120 || dy < -120 || dy > canvas.height + 120) return@forEach

                if (drone.inAlertRadius && !drone.signalLost) {
                    val pulseR = (17f + 13f * animPhase) * density
                    val pulseAlpha = ((1f - animPhase) * 145f).toInt().coerceIn(0, 255)
                    fillPaint.color = Color.argb(pulseAlpha, 16, 185, 129)
                    canvas.drawCircle(dx, dy, pulseR, fillPaint)
                }

                drawDroneVector(canvas, dx, dy, (drone.trackDeg ?: 0.0).toFloat(), droneCol)

                val distPart = drone.distM?.let { GeoMath.formatDist(it) } ?: "--"
                val altPart = drone.displayAltitudeM?.let { "alt ${it} m" } ?: "alt --"
                val spdPart = drone.speedMs?.let { "${"%.0f".format(it)} m/s" } ?: "--"
                val pillText = if (drone.signalLost) {
                    "Drone (sinal perdido) · $distPart"
                } else {
                    "Drone · $distPart · $altPart · $spdPart"
                }
                val tagBg = when {
                    drone.signalLost -> Color.argb(225, 51, 65, 85)
                    drone.inAlertRadius -> Color.rgb(6, 95, 70)
                    else -> Color.argb(232, 10, 36, 32)
                }
                val tagBorder = if (drone.signalLost) Color.rgb(148, 163, 184) else Color.rgb(52, 211, 153)
                drawPill(canvas, dx, dy + 22f * density, pillText, tagBg, tagBorder, Color.WHITE, 9.2f)

                droneHitAreas.add(RectF(dx - 34f * density, dy - 26f * density, dx + 34f * density, dy + 34f * density) to drone)
            }
        }
    }

    /**
     * Draws a crisp, rotating vector quadcopter drone icon with 4 rotor rings, X-frame arms,
     * fuselage body, and bright forward nose chevron indicating flight heading.
     */
    private fun drawDroneVector(canvas: Canvas, x: Float, y: Float, headingDeg: Float, color: Int) {
        val d = density
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(headingDeg)

        // Contrast shadow halo
        fillPaint.color = Color.argb(120, 2, 6, 23)
        canvas.drawCircle(0f, 0f, 15.5f * d, fillPaint)

        // X-frame arms
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 2.4f * d
        canvas.drawLine(-8.5f * d, -8.5f * d, 8.5f * d, 8.5f * d, strokePaint)
        canvas.drawLine(-8.5f * d, 8.5f * d, 8.5f * d, -8.5f * d, strokePaint)

        // 4 spinning rotor discs
        val rotorOffsets = arrayOf(-8.5f to -8.5f, 8.5f to -8.5f, -8.5f to 8.5f, 8.5f to 8.5f)
        for ((rx, ry) in rotorOffsets) {
            fillPaint.color = Color.argb(95, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(rx * d, ry * d, 4.8f * d, fillPaint)
            strokePaint.color = color
            strokePaint.strokeWidth = 1.6f * d
            canvas.drawCircle(rx * d, ry * d, 4.8f * d, strokePaint)
        }

        // Center body pod
        fillPaint.color = color
        reuseRect.set(-4.2f * d, -5.8f * d, 4.2f * d, 5.2f * d)
        canvas.drawRoundRect(reuseRect, 2.2f * d, 2.2f * d, fillPaint)
        strokePaint.color = Color.rgb(15, 23, 42)
        strokePaint.strokeWidth = 1.3f * d
        canvas.drawRoundRect(reuseRect, 2.2f * d, 2.2f * d, strokePaint)

        // Forward heading nose arrow
        reusePath.reset()
        reusePath.moveTo(0f, -11.5f * d)
        reusePath.lineTo(3.6f * d, -5.8f * d)
        reusePath.lineTo(-3.6f * d, -5.8f * d)
        reusePath.close()
        fillPaint.color = Color.rgb(253, 224, 71)
        canvas.drawPath(reusePath, fillPaint)

        canvas.restore()
    }

    /**
     * Draws a distinct diamond marker for the transmitted Pilot / Takeoff position.
     */
    private fun drawPilotMarker(canvas: Canvas, x: Float, y: Float, label: String) {
        val d = density
        val r = 7.5f * d
        reusePath.reset()
        reusePath.moveTo(x, y - r)
        reusePath.lineTo(x + r, y)
        reusePath.lineTo(x, y + r)
        reusePath.lineTo(x - r, y)
        reusePath.close()
        fillPaint.color = Color.rgb(245, 158, 11)
        canvas.drawPath(reusePath, fillPaint)
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 1.6f * d
        canvas.drawPath(reusePath, strokePaint)
        val tag = if (label.contains("Decolagem", ignoreCase = true)) "DECOLAGEM" else "PILOTO"
        drawPill(canvas, x, y - 15f * d, tag, Color.argb(225, 120, 53, 15), Color.rgb(251, 191, 36), Color.rgb(254, 243, 199), 8.2f)
    }

    /**
     * Draws a crisp, unmistakable high-DPI vector Bus icon inside a colored circular badge:
     * outer drop-shadow badge + white rim + bus body + destination bar + panoramic windshield +
     * glowing headlights + side mirrors + tires.
     */
    private fun drawBusMarkerIcon(canvas: Canvas, cx: Float, cy: Float, badgeColor: Int) {
        val d = density
        val rad = 14.5f * d

        // Subtle dark drop halo for map contrast
        fillPaint.color = Color.argb(115, 2, 6, 23)
        canvas.drawCircle(cx, cy + 1.5f * d, rad + 1.5f * d, fillPaint)

        // Colored circular badge + white rim
        fillPaint.color = badgeColor
        canvas.drawCircle(cx, cy, rad, fillPaint)
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 2.1f * d
        canvas.drawCircle(cx, cy, rad, strokePaint)

        // Side mirrors (left & right)
        fillPaint.color = Color.rgb(226, 232, 240)
        reuseRect.set(cx - 9.0f * d, cy - 3.6f * d, cx - 7.1f * d, cy - 0.6f * d)
        canvas.drawRoundRect(reuseRect, 0.8f * d, 0.8f * d, fillPaint)
        reuseRect.set(cx + 7.1f * d, cy - 3.6f * d, cx + 9.0f * d, cy - 0.6f * d)
        canvas.drawRoundRect(reuseRect, 0.8f * d, 0.8f * d, fillPaint)

        // Tires below bumper
        fillPaint.color = Color.rgb(15, 23, 42)
        reuseRect.set(cx - 6.0f * d, cy + 5.2f * d, cx - 3.2f * d, cy + 8.3f * d)
        canvas.drawRoundRect(reuseRect, 1.0f * d, 1.0f * d, fillPaint)
        reuseRect.set(cx + 3.2f * d, cy + 5.2f * d, cx + 6.0f * d, cy + 8.3f * d)
        canvas.drawRoundRect(reuseRect, 1.0f * d, 1.0f * d, fillPaint)

        // Main white bus body
        fillPaint.color = Color.WHITE
        reuseRect.set(cx - 7.2f * d, cy - 7.6f * d, cx + 7.2f * d, cy + 6.2f * d)
        canvas.drawRoundRect(reuseRect, 2.5f * d, 2.5f * d, fillPaint)

        // Top route LED strip
        fillPaint.color = Color.rgb(15, 23, 42)
        reuseRect.set(cx - 4.0f * d, cy - 6.4f * d, cx + 4.0f * d, cy - 4.9f * d)
        canvas.drawRoundRect(reuseRect, 0.7f * d, 0.7f * d, fillPaint)

        // Panoramic tinted windshield
        fillPaint.color = Color.rgb(15, 23, 42)
        reuseRect.set(cx - 5.8f * d, cy - 4.1f * d, cx + 5.8f * d, cy + 1.2f * d)
        canvas.drawRoundRect(reuseRect, 1.2f * d, 1.2f * d, fillPaint)

        // Subtle glass reflection diagonal glint on windshield
        strokePaint.color = Color.argb(135, 125, 211, 252)
        strokePaint.strokeWidth = 1.1f * d
        canvas.drawLine(cx - 4.2f * d, cy + 0.3f * d, cx - 1.4f * d, cy - 3.3f * d, strokePaint)
        canvas.drawLine(cx - 1.8f * d, cy + 0.3f * d, cx + 0.3f * d, cy - 2.4f * d, strokePaint)

        // Glowing warm-yellow headlights
        fillPaint.color = Color.rgb(253, 224, 71)
        canvas.drawCircle(cx - 4.3f * d, cy + 3.6f * d, 1.35f * d, fillPaint)
        canvas.drawCircle(cx + 4.3f * d, cy + 3.6f * d, 1.35f * d, fillPaint)

        // Front grille bar between headlights
        fillPaint.color = Color.rgb(148, 163, 184)
        reuseRect.set(cx - 2.1f * d, cy + 3.0f * d, cx + 2.1f * d, cy + 4.2f * d)
        canvas.drawRoundRect(reuseRect, 0.5f * d, 0.5f * d, fillPaint)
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

    private fun drawPolylineWithTail(
        canvas: Canvas,
        proj: org.osmdroid.views.Projection,
        pts: List<Pair<Double, Double>>,
        liveX: Float,
        liveY: Float,
        paint: Paint,
    ) {
        if (pts.isEmpty()) return
        reusePath.reset()
        pts.forEachIndexed { idx, (la, lo) ->
            proj.toPixels(GeoPoint(la, lo), reusePt)
            if (idx == 0) reusePath.moveTo(reusePt.x.toFloat(), reusePt.y.toFloat())
            else reusePath.lineTo(reusePt.x.toFloat(), reusePt.y.toFloat())
        }
        reusePath.lineTo(liveX, liveY)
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
        val s = density * 1.18f
        reusePath.reset()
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
        reuseRect.set(cx - w / 2f - padH, cy - halfH, cx + w / 2f + padH, cy + halfH)
        fillPaint.color = bgColor
        canvas.drawRoundRect(reuseRect, halfH, halfH, fillPaint)
        strokePaint.color = borderColor
        strokePaint.strokeWidth = 1.3f * density
        canvas.drawRoundRect(reuseRect, halfH, halfH, strokePaint)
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
        droneHitAreas.asReversed().firstOrNull { it.first.contains(x, y) }?.let {
            onDroneTapped(it.second)
            return true
        }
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
    droneSnapshot: DroneSnapshot = DroneSnapshot(),
    isVisible: Boolean,
    pinUnlocked: Boolean,
    cameraCommand: MapCameraCommand?,
    onBusSelected: (BusVehicle) -> Unit,
    onFlightSelected: (FlightItem) -> Unit,
    onDroneSelected: (DroneDetection) -> Unit = {},
    onHomePicked: (Double, Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnBus by rememberUpdatedState(onBusSelected)
    val latestOnFlight by rememberUpdatedState(onFlightSelected)
    val latestOnDrone by rememberUpdatedState(onDroneSelected)
    val latestOnHome by rememberUpdatedState(onHomePicked)
    val latestIsVisible by rememberUpdatedState(isVisible)

    var lastAppliedStyle by remember { mutableStateOf<MapTileStyle?>(null) }
    var lastAppliedCommand by remember { mutableStateOf<MapCameraCommand?>(null) }
    var overlayRef by remember { mutableStateOf<RadarCanvasOverlay?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    // 60 FPS VSync animation loop: runs ONLY while Map tab is actively visible
    LaunchedEffect(isVisible, overlayRef, mapViewRef) {
        if (!isVisible) return@LaunchedEffect
        val ov = overlayRef ?: return@LaunchedEffect
        val mv = mapViewRef ?: return@LaunchedEffect
        mv.invalidate()
        while (isActive) {
            withFrameNanos { frameNs ->
                if (ov.stepAnimation(frameNs)) {
                    mv.postInvalidateOnAnimation()
                }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val density = ctx.resources.displayMetrics.density
            val ov = RadarCanvasOverlay(
                density = density,
                onBusTapped = { latestOnBus(it) },
                onFlightTapped = { latestOnFlight(it) },
                onDroneTapped = { latestOnDrone(it) },
                onHomePicked = { la, lo -> latestOnHome(la, lo) },
            ).apply {
                syncTargets(snapshot)
                this.droneSnapshot = droneSnapshot
            }.also { overlayRef = it }

            MapView(ctx).apply {
                // CRITICAL: prevent osmdroid from permanently destroying tile providers & clearing overlays on transient detach!
                setDestroyMode(false)
                setUseDataConnection(true)
                setBackgroundColor(Color.rgb(11, 17, 32))
                overlayManager.tilesOverlay.loadingBackgroundColor = Color.rgb(11, 17, 32)
                overlayManager.tilesOverlay.loadingLineColor = Color.rgb(30, 41, 59)

                applyMapStyle(this, snapshot.config.mapStyle, forceTileSource = true)
                lastAppliedStyle = snapshot.config.mapStyle
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 7.0
                maxZoomLevel = 19.5
                controller.setZoom(15.5)
                controller.setCenter(GeoPoint(snapshot.config.homeLat, snapshot.config.homeLon))
                overlays.add(ov)

                // Block stray touches if hidden behind another tab without touching View.visibility
                setOnTouchListener { _, _ -> !latestIsVisible }
            }.also { mapViewRef = it }
        },
        update = { mapView ->
            if (lastAppliedStyle != snapshot.config.mapStyle) {
                applyMapStyle(mapView, snapshot.config.mapStyle)
                lastAppliedStyle = snapshot.config.mapStyle
            }

            overlayRef?.let { ov ->
                ov.syncTargets(snapshot)
                ov.droneSnapshot = droneSnapshot
                ov.pinUnlocked = pinUnlocked
                ov.onBusTapped = { latestOnBus(it) }
                ov.onFlightTapped = { latestOnFlight(it) }
                ov.onDroneTapped = { latestOnDrone(it) }
                ov.onHomePicked = { la, lo -> latestOnHome(la, lo) }
            }

            if (isVisible && cameraCommand != null && cameraCommand != lastAppliedCommand) {
                val cmd = cameraCommand
                lastAppliedCommand = cmd
                mapView.post {
                    runCatching {
                        if (mapView.width <= 0 || mapView.height <= 0) return@runCatching
                        mapView.controller.stopAnimation(false)
                        when (cmd) {
                            is MapCameraCommand.CenterZoom -> {
                                mapView.controller.animateTo(
                                    GeoPoint(cmd.lat, cmd.lon),
                                    cmd.zoom,
                                    350L,
                                )
                            }
                            is MapCameraCommand.FitAirAlertCircle -> {
                                val rMeters = cmd.radiusM.coerceAtLeast(1500).toDouble()
                                val dLat = (rMeters / 111320.0) * 1.15
                                val dLon = (rMeters / (111320.0 * max(0.2, cos(Math.toRadians(cmd.lat))))) * 1.15
                                val box = org.osmdroid.util.BoundingBox(
                                    cmd.lat + dLat,
                                    cmd.lon + dLon,
                                    cmd.lat - dLat,
                                    cmd.lon - dLon,
                                )
                                mapView.zoomToBoundingBox(box, true, 48, 12.2, 350L)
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
                                    mapView.zoomToBoundingBox(box.increaseByScale(1.2f), true, 60, maxZ, 350L)
                                } else {
                                    mapView.controller.animateTo(pts.first(), if (mode == OledMode.SO_AVIOES) 10.5 else 15.0, 350L)
                                }
                            }
                        }
                    }
                }
            }

            if (isVisible) {
                mapView.invalidate()
            }
        },
        onRelease = { mapView ->
            runCatching { mapView.onPause() }
            runCatching { mapView.onDetach() }
        },
    )
}
