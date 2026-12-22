package com.magnostico.radarrio.engine

import kotlin.math.*

object GeoMath {
    private const val EARTH_RADIUS_M = 6371000.0

    val COMPASS_8 = listOf(
        "N" to "Norte",
        "NE" to "Nordeste",
        "L" to "Leste",
        "SE" to "Sudeste",
        "S" to "Sul",
        "SO" to "Sudoeste",
        "O" to "Oeste",
        "NO" to "Noroeste",
    )

    fun distMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2.0).pow(2) + cos(p1) * cos(p2) * sin(dl / 2.0).pow(2)
        return 2.0 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(max(0.0, 1.0 - a)))
    }

    fun calcBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun angleDiff(a: Double, b: Double): Double {
        val diff = ((a - b + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        return abs(diff)
    }

    fun advanceCoord(lat: Double, lon: Double, bearingDeg: Double, meters: Double): Pair<Double, Double> {
        val rad = Math.toRadians(bearingDeg)
        val dLat = (meters * cos(rad)) / 111320.0
        val dLon = (meters * sin(rad)) / (111320.0 * max(0.2, cos(Math.toRadians(lat))))
        return (lat + dLat) to (lon + dLon)
    }

    fun distanceSegmentPoint(
        latA: Double, lonA: Double,
        latB: Double, lonB: Double,
        latP: Double, lonP: Double,
    ): Pair<Double, Double> {
        val cosLat = cos(Math.toRadians(latP))
        val mLat = 111320.0
        val mLon = 111320.0 * cosLat

        val ax = (lonA - lonP) * mLon
        val ay = (latA - latP) * mLat
        val bx = (lonB - lonP) * mLon
        val by = (latB - latP) * mLat

        val dx = bx - ax
        val dy = by - ay
        val segLenSq = dx * dx + dy * dy
        if (segLenSq < 1e-6) {
            return hypot(ax, ay) to 0.0
        }

        val t = -(ax * dx + ay * dy) / segLenSq
        val tClamped = t.coerceIn(0.0, 1.0)
        val cx = ax + tClamped * dx
        val cy = ay + tClamped * dy
        return hypot(cx, cy) to t
    }

    fun compassDir(deg: Double): Pair<String, String> {
        val norm = ((deg % 360.0) + 360.0) % 360.0
        val idx = (((norm + 22.5) % 360.0) / 45.0).toInt().coerceIn(0, 7)
        return COMPASS_8[idx]
    }

    fun formatDist(meters: Double, showPlus: Boolean = false): String {
        if (meters < 0) return "---"
        val prefix = if (showPlus) "+" else ""
        return if (meters < 1000.0) {
            "$prefix${meters.roundToInt()} m"
        } else {
            "$prefix${"%.2f".format(meters / 1000.0)} km"
        }
    }
}
