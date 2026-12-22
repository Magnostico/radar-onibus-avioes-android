package com.magnostico.radarrio.engine

import com.magnostico.radarrio.data.CorridorMapData
import com.magnostico.radarrio.data.CorridorMilestone
import org.json.JSONObject
import kotlin.math.*

data class CorridorPoint(val lat: Double, val lon: Double, val cumM: Double)

data class ProjectionResult(
    val s: Double,
    val perpM: Double,
    val plat: Double,
    val plon: Double,
    val bearing: Double,
)

/**
 * Two-lane map-matching along Av. Dom Helder Camara (rotas_371.json):
 *  - dir 0: Vindo do NorteShopping -> Centro
 *  - dir 1: Indo p/ NorteShopping -> Praca Seca
 */
class CorridorMap {
    private val tracks = mutableMapOf<Int, List<CorridorPoint>>()
    private val cumLists = mutableMapOf<Int, DoubleArray>()
    private val homeS = mutableMapOf<Int, Double>()
    private val homePt = mutableMapOf<Int, Pair<Double, Double>>()

    @Volatile
    var loaded: Boolean = false
        private set

    @Synchronized
    fun loadFromJson(jsonText: String) {
        try {
            val root = JSONObject(jsonText)
            for ((did, key) in listOf(0 to "dir_0", 1 to "dir_1")) {
                val dirObj = root.optJSONObject(key) ?: continue
                val ptsArr = dirObj.optJSONArray("pts") ?: continue
                if (ptsArr.length() >= 2) {
                    val list = ArrayList<CorridorPoint>(ptsArr.length())
                    val cums = DoubleArray(ptsArr.length())
                    for (i in 0 until ptsArr.length()) {
                        val p = ptsArr.getJSONArray(i)
                        val lat = p.getDouble(0)
                        val lon = p.getDouble(1)
                        val cum = p.getDouble(2)
                        list.add(CorridorPoint(lat, lon, cum))
                        cums[i] = cum
                    }
                    tracks[did] = list
                    cumLists[did] = cums
                }
            }
            loaded = tracks.containsKey(0) && tracks.containsKey(1)
        } catch (_: Exception) {
            loaded = false
        }
    }

    @Synchronized
    fun setHome(homeLat: Double, homeLon: Double) {
        homeS.clear()
        homePt.clear()
        if (!loaded) return
        for (did in listOf(0, 1)) {
            val proj = project(did, homeLat, homeLon)
            if (proj.perpM <= 300.0) {
                homeS[did] = proj.s
                homePt[did] = proj.plat to proj.plon
            }
        }
    }

    @Synchronized
    fun hasHomeOnCorridor(did: Int): Boolean =
        loaded && tracks.containsKey(did) && homeS.containsKey(did)

    @Synchronized
    fun getHomeS(did: Int): Double? = homeS[did]

    fun project(did: Int, lat: Double, lon: Double): ProjectionResult {
        val pts = tracks[did] ?: return ProjectionResult(0.0, 1e9, lat, lon, 0.0)
        val cosLat = cos(Math.toRadians(lat))
        val mLat = 111320.0
        val mLon = 111320.0 * cosLat

        var bestD = 1e18
        var bestRes = ProjectionResult(0.0, 1e9, lat, lon, 0.0)

        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val ax = (a.lon - lon) * mLon
            val ay = (a.lat - lat) * mLat
            val bx = (b.lon - lon) * mLon
            val by = (b.lat - lat) * mLat
            val dx = bx - ax
            val dy = by - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-6) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            val cx = ax + t * dx
            val cy = ay + t * dy
            val d = hypot(cx, cy)
            if (d < bestD) {
                bestD = d
                val s = a.cumM + t * (b.cumM - a.cumM)
                val plat = a.lat + t * (b.lat - a.lat)
                val plon = a.lon + t * (b.lon - a.lon)
                val brg = (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
                bestRes = ProjectionResult(s, d, plat, plon, brg)
            }
        }
        return bestRes
    }

    fun pointAt(did: Int, targetS: Double): Triple<Double, Double, Double> {
        val pts = tracks[did] ?: return Triple(0.0, 0.0, 0.0)
        val cums = cumLists[did] ?: return Triple(0.0, 0.0, 0.0)
        if (targetS <= cums[0]) {
            val brg = GeoMath.calcBearing(pts[0].lat, pts[0].lon, pts[1].lat, pts[1].lon)
            return Triple(pts[0].lat, pts[0].lon, brg)
        }
        if (targetS >= cums.last()) {
            val n = pts.size
            val brg = GeoMath.calcBearing(pts[n - 2].lat, pts[n - 2].lon, pts[n - 1].lat, pts[n - 1].lon)
            return Triple(pts[n - 1].lat, pts[n - 1].lon, brg)
        }

        var lo = 0
        var hi = cums.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (cums[mid] <= targetS) lo = mid else hi = mid - 1
        }
        val idx = lo.coerceIn(0, pts.size - 2)
        val a = pts[idx]
        val b = pts[idx + 1]
        val span = max(1e-6, b.cumM - a.cumM)
        val t = ((targetS - a.cumM) / span).coerceIn(0.0, 1.0)
        val lat = a.lat + t * (b.lat - a.lat)
        val lon = a.lon + t * (b.lon - a.lon)
        val brg = GeoMath.calcBearing(a.lat, a.lon, b.lat, b.lon)
        return Triple(lat, lon, brg)
    }

    fun totalLength(did: Int): Double = cumLists[did]?.lastOrNull() ?: 0.0

    @Synchronized
    fun exportForMap(): CorridorMapData {
        if (!loaded) return CorridorMapData(loaded = false)
        val m0 = mutableListOf<CorridorMilestone>()
        val m1 = mutableListOf<CorridorMilestone>()
        for ((did, targetList) in listOf(0 to m0, 1 to m1)) {
            val hs = homeS[did] ?: continue
            val total = totalLength(did)
            for (distBefore in listOf(300, 600, 1000)) {
                val sPos = hs - distBefore
                if (sPos in 0.0..total) {
                    val (la, lo, _) = pointAt(did, sPos)
                    targetList.add(CorridorMilestone(distBefore, la, lo))
                }
            }
        }
        val t0 = tracks[0]?.filterIndexed { idx, _ -> idx % 2 == 0 }?.map { it.lat to it.lon } ?: emptyList()
        val t1 = tracks[1]?.filterIndexed { idx, _ -> idx % 2 == 0 }?.map { it.lat to it.lon } ?: emptyList()
        return CorridorMapData(
            loaded = true,
            dir0Track = t0,
            dir1Track = t1,
            dir0Milestones = m0,
            dir1Milestones = m1,
        )
    }
}
