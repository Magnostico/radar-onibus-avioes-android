package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.*

/**
 * Pure-Kotlin WGS-72 SGP4 near-Earth orbital propagator + 7-day visible satellite pass predictor.
 * Works generically for any observer latitude/longitude with zero external native dependencies.
 */
object Sgp4Propagator {

    private const val DEG2RAD = PI / 180.0
    private const val RAD2DEG = 180.0 / PI
    private const val TWO_PI = 2.0 * PI

    // WGS-72 SGP4 constants (Hoots & Roehrich / Vallado)
    private const val XKE = 0.0743669161331734132
    private const val XKMPER = 6378.135
    private const val AE = 1.0
    private const val XJ2 = 1.082616e-3
    private const val XJ3 = -2.53881e-6
    private const val XJ4 = -1.65597e-6
    private const val CK2 = 0.5 * XJ2 * AE * AE
    private const val CK4 = -0.375 * XJ4 * AE * AE * AE * AE
    private const val A3OVK2 = -XJ3 / CK2 * AE * AE * AE
    private const val QOMS2T = 1.8802791590152706e-9 // ((120 - 78) / XKMPER)^4
    private const val S_CONST = 1.0122292801892716   // 78 / XKMPER + 1

    // WGS-84 ellipsoid for observer geodetic -> ECEF
    private const val WGS84_A = 6378.137
    private const val WGS84_F = 1.0 / 298.257223563
    private const val WGS84_E2 = WGS84_F * (2.0 - WGS84_F)

    data class TleRecord(
        val name: String,
        val displayName: String,
        val noradId: Int,
        val intlDesignator: String,
        val category: String, // ISS | TIANGONG | HUBBLE | STARLINK | BRIGHT
        val stdMag: Double,
        val epochMs: Long,
        val epochJd: Double,
        val bstar: Double,
        val incloRad: Double,
        val nodeoRad: Double,
        val ecco: Double,
        val argpoRad: Double,
        val moRad: Double,
        val noRadPerMin: Double,
        val meanMotionRevPerDay: Double,
    )

    data class TopocentricSatPos(
        val azimuthDeg: Double,
        val elevationDeg: Double,
        val rangeKm: Double,
        val altitudeKm: Double,
        val sunlit: Boolean,
        val estimatedMag: Double,
    )

    data class Vec3(val x: Double, val y: Double, val z: Double)

    fun parseTles(
        rawText: String,
        defaultCategory: String = "BRIGHT",
    ): List<TleRecord> {
        val lines = rawText.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val result = mutableListOf<TleRecord>()
        var i = 0
        while (i < lines.size) {
            val l0 = lines[i].trim()
            if (!l0.startsWith("1 ") && !l0.startsWith("2 ") && i + 2 < lines.size &&
                lines[i + 1].startsWith("1 ") && lines[i + 2].startsWith("2 ")
            ) {
                parseSingleTle(l0, lines[i + 1], lines[i + 2], defaultCategory)?.let { result.add(it) }
                i += 3
            } else if (l0.startsWith("1 ") && i + 1 < lines.size && lines[i + 1].startsWith("2 ")) {
                parseSingleTle("SAT", lines[i], lines[i + 1], defaultCategory)?.let { result.add(it) }
                i += 2
            } else {
                i++
            }
        }
        return result
    }

    fun parseSingleTle(
        rawName: String,
        line1: String,
        line2: String,
        defaultCategory: String = "BRIGHT",
    ): TleRecord? {
        if (line1.length < 68 || line2.length < 63) return null
        if (!line1.startsWith("1 ") || !line2.startsWith("2 ")) return null
        return try {
            val noradId = line1.substring(2, 7).trim().toInt()
            val intlDesig = line1.substring(9, 17).trim()
            val yr2 = line1.substring(18, 20).trim().toInt()
            val year = if (yr2 < 57) 2000 + yr2 else 1900 + yr2
            val epochDay = line1.substring(20, 32).trim().toDouble()
            val bstar = parseTleExponent(line1.substring(53, 61))

            val incloDeg = line2.substring(8, 16).trim().toDouble()
            val nodeoDeg = line2.substring(17, 25).trim().toDouble()
            val ecco = ("0." + line2.substring(26, 33).trim()).toDouble()
            val argpoDeg = line2.substring(34, 42).trim().toDouble()
            val moDeg = line2.substring(43, 51).trim().toDouble()
            val meanMotionRev = line2.substring(52, 63).trim().toDouble()

            if (meanMotionRev < 5.0 || ecco < 0.0 || ecco >= 0.99) return null

            val jan1Ms = LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val epochMs = jan1Ms + ((epochDay - 1.0) * 86_400_000.0).toLong()
            val epochJd = SkyEphemeris.epochMsToJd(epochMs)

            val cleanName = rawName.trim()
            val (category, displayName, stdMag) = classifySatellite(noradId, cleanName, defaultCategory)

            TleRecord(
                name = cleanName,
                displayName = displayName,
                noradId = noradId,
                intlDesignator = intlDesig,
                category = category,
                stdMag = stdMag,
                epochMs = epochMs,
                epochJd = epochJd,
                bstar = bstar,
                incloRad = incloDeg * DEG2RAD,
                nodeoRad = nodeoDeg * DEG2RAD,
                ecco = ecco,
                argpoRad = argpoDeg * DEG2RAD,
                moRad = moDeg * DEG2RAD,
                noRadPerMin = meanMotionRev * TWO_PI / 1440.0,
                meanMotionRevPerDay = meanMotionRev,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTleExponent(s: String): Double {
        val t = s.trim()
        if (t.isEmpty() || t == "00000-0" || t == "00000+0") return 0.0
        val sign = if (t.startsWith("-")) -1.0 else 1.0
        val body = if (t.startsWith("-") || t.startsWith("+")) t.substring(1) else t
        val expIdx = max(body.lastIndexOf('-'), body.lastIndexOf('+'))
        return if (expIdx > 0) {
            val mant = ("0." + body.substring(0, expIdx).trim()).toDouble()
            val exp = body.substring(expIdx).trim().toInt()
            sign * mant * 10.0.pow(exp.toDouble())
        } else {
            sign * ("0.$body").toDouble()
        }
    }

    private fun classifySatellite(noradId: Int, name: String, defaultCat: String): Triple<String, String, Double> {
        val u = name.uppercase()
        return when {
            noradId == 25544 || u.startsWith("ISS (ZARYA)") ->
                Triple("ISS", "ISS (Estação Espacial)", -1.8)
            noradId == 48274 || u.contains("TIANHE") || u.contains("TIANGONG") ->
                Triple("TIANGONG", "Tiangong (Estação Chinesa)", -0.6)
            noradId == 20580 || u == "HST" || u.contains("HUBBLE") ->
                Triple("HUBBLE", "Telescópio Hubble", 1.4)
            defaultCat == "STARLINK" || u.startsWith("STARLINK") ->
                Triple("STARLINK", name, 2.2)
            else ->
                Triple("BRIGHT", name, 2.3)
        }
    }

    /**
     * Propagates near-Earth satellite to ECI TEME position (km) at [tsinceMin] minutes from TLE epoch.
     */
    fun propagateEciKm(sat: TleRecord, tsinceMin: Double): Vec3? {
        val xno = sat.noRadPerMin
        val eo = sat.ecco
        val xincl = sat.incloRad
        val xnodeo = sat.nodeoRad
        val omegao = sat.argpoRad
        val xmo = sat.moRad
        val bstar = sat.bstar

        // Recover original mean motion (xnodp) and semimajor axis (aodp)
        val a1 = (XKE / xno).pow(2.0 / 3.0)
        val cosio = cos(xincl)
        val theta2 = cosio * cosio
        val x3thm1 = 3.0 * theta2 - 1.0
        val eosq = eo * eo
        val betao2 = 1.0 - eosq
        val betao = sqrt(max(1e-12, betao2))
        val del1 = 1.5 * CK2 * x3thm1 / (a1 * a1 * betao * betao2)
        val ao = a1 * (1.0 - del1 * (0.5 * (2.0 / 3.0) + del1 * (1.0 + (134.0 / 81.0) * del1)))
        val delo = 1.5 * CK2 * x3thm1 / (ao * ao * betao * betao2)
        val xnodp = xno / (1.0 + delo)
        val aodp = ao / (1.0 - delo)

        val perigeeKm = (aodp * (1.0 - eo) - AE) * XKMPER
        if (perigeeKm < 80.0) return null // decayed

        val isimp = perigeeKm < 220.0
        var s4 = S_CONST
        var qoms24 = QOMS2T
        if (perigeeKm < 156.0) {
            s4 = if (perigeeKm < 98.0) 20.0 else perigeeKm - 78.0
            qoms24 = ((120.0 - s4) / XKMPER).pow(4.0)
            s4 = s4 / XKMPER + AE
        }

        val pinvsq = 1.0 / (aodp * aodp * betao2 * betao2)
        val tsi = 1.0 / (aodp - s4)
        val eta = aodp * eo * tsi
        val etasq = eta * eta
        val eeta = eo * eta
        val psisq = abs(1.0 - etasq)
        val coef = qoms24 * tsi.pow(4.0)
        val coef1 = coef / psisq.pow(3.5)
        val c2 = coef1 * xnodp * (
            aodp * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq)) +
                0.75 * CK2 * tsi / psisq * x3thm1 * (8.0 + 3.0 * etasq * (8.0 + etasq))
            )
        val c1 = bstar * c2
        val sinio = sin(xincl)
        val a3ovk2 = A3OVK2
        val c3 = if (eo > 1e-4) coef * tsi * a3ovk2 * xnodp * AE * sinio / eo else 0.0
        val x1mth2 = 1.0 - theta2
        val c4 = 2.0 * xnodp * coef1 * aodp * betao2 * (
            eta * (2.0 + 0.5 * etasq) + eo * (0.5 + 2.0 * etasq) -
                2.0 * CK2 * tsi / (aodp * psisq) * (
                    -3.0 * x3thm1 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                        0.75 * x1mth2 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * omegao)
                    )
            )
        val c5 = 2.0 * coef1 * aodp * betao2 * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq)

        val theta4 = theta2 * theta2
        val temp1 = 3.0 * CK2 * pinvsq * xnodp
        val temp2 = temp1 * CK2 * pinvsq
        val temp3 = 1.25 * CK4 * pinvsq * pinvsq * xnodp

        val xmdot = xnodp + 0.5 * temp1 * betao * x3thm1 +
            0.0625 * temp2 * betao * (13.0 - 78.0 * theta2 + 137.0 * theta4)
        val x1m5th = 1.0 - 5.0 * theta2
        val omgdot = -0.5 * temp1 * x1m5th +
            0.0625 * temp2 * (7.0 - 114.0 * theta2 + 395.0 * theta4) +
            temp3 * (3.0 - 36.0 * theta2 + 49.0 * theta4)
        val xhdot1 = -temp1 * cosio
        val xnodot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * theta2) +
            2.0 * temp3 * (3.0 - 7.0 * theta2)) * cosio

        val omgcof = bstar * c3 * cos(omegao)
        val xmcof = if (eo > 1e-4) -(2.0 / 3.0) * coef * bstar * AE / eeta else 0.0
        val xnodcf = 3.5 * betao2 * xhdot1 * c1
        val t2cof = 1.5 * c1
        val xlcof = if (abs(cosio + 1.0) > 1.5e-12) 0.125 * a3ovk2 * sinio * (3.0 + 5.0 * cosio) / (1.0 + cosio) else 0.0
        val aycof = 0.25 * a3ovk2 * sinio
        val delmo = (1.0 + eta * cos(xmo)).pow(3.0)
        val sinmo = sin(xmo)
        val x7thm1 = 7.0 * theta2 - 1.0

        var c1sq = 0.0
        var d2 = 0.0
        var d3 = 0.0
        var d4 = 0.0
        var t3cof = 0.0
        var t4cof = 0.0
        var t5cof = 0.0
        if (!isimp) {
            c1sq = c1 * c1
            d2 = 4.0 * aodp * tsi * c1sq
            val temp = d2 * tsi * c1 / 3.0
            d3 = (17.0 * aodp + s4) * temp
            d4 = 0.5 * temp * aodp * tsi * (221.0 * aodp + 31.0 * s4) * c1
            t3cof = d2 + 2.0 * c1sq
            t4cof = 0.25 * (3.0 * d3 + c1 * (12.0 * d2 + 10.0 * c1sq))
            t5cof = 0.2 * (3.0 * d4 + 12.0 * c1 * d3 + 6.0 * d2 * d2 + 15.0 * c1sq * (2.0 * d2 + c1sq))
        }

        // Secular gravity & atmospheric drag updates at tsinceMin
        val xmdf = xmo + xmdot * tsinceMin
        val omgadf = omegao + omgdot * tsinceMin
        val xnoddf = xnodeo + xnodot * tsinceMin
        var omega = omgadf
        var xmp = xmdf
        val tsq = tsinceMin * tsinceMin
        val xnode = xnoddf + xnodcf * tsq
        var tempa = 1.0 - c1 * tsinceMin
        var tempe = bstar * c4 * tsinceMin
        var templ = t2cof * tsq

        if (!isimp) {
            val delomg = omgcof * tsinceMin
            val delm = xmcof * ((1.0 + eta * cos(xmdf)).pow(3.0) - delmo)
            val temp = delomg + delm
            xmp = xmdf + temp
            omega = omgadf - temp
            val tcube = tsq * tsinceMin
            val tfour = tsinceMin * tcube
            tempa = tempa - d2 * tsq - d3 * tcube - d4 * tfour
            tempe += bstar * c5 * (sin(xmp) - sinmo)
            templ = templ + t3cof * tcube + tfour * (t4cof + tsinceMin * t5cof)
        }

        val a = aodp * tempa * tempa
        val e = (eo - tempe).coerceIn(1e-6, 0.999)
        val xl = xmp + omega + xnode + xnodp * templ
        val beta = sqrt(max(1e-12, 1.0 - e * e))
        val xn = XKE / a.pow(1.5)

        // Long-period periodics
        val axn = e * cos(omega)
        val tempLp = 1.0 / (a * beta * beta)
        val xll = tempLp * xlcof * axn
        val aynl = tempLp * aycof
        val xlt = xl + xll
        val ayn = e * sin(omega) + aynl

        // Solve Kepler's equation for (E + omega)
        val capu = ((xlt - xnode) % TWO_PI + TWO_PI) % TWO_PI
        var epw = capu
        var sinepw = 0.0
        var cosepw = 0.0
        for (iter in 0 until 10) {
            sinepw = sin(epw)
            cosepw = cos(epw)
            val fVal = capu - epw + axn * sinepw - ayn * cosepw
            val fDeriv = 1.0 - axn * cosepw - ayn * sinepw
            val delta = (fVal / fDeriv).coerceIn(-0.95, 0.95)
            epw += delta
            if (abs(delta) < 1e-10) break
        }

        val ecose = axn * cosepw + ayn * sinepw
        val esine = axn * sinepw - ayn * cosepw
        val elsq = axn * axn + ayn * ayn
        val pl = a * (1.0 - elsq)
        if (pl <= 0.0) return null
        val r = a * (1.0 - ecose)
        val temp1s = 1.0 / r
        val temp2s = a * temp1s
        val betal = sqrt(max(1e-12, 1.0 - elsq))
        val temp3s = 1.0 / (1.0 + betal)
        val cosu = temp2s * (cosepw - axn + ayn * esine * temp3s)
        val sinu = temp2s * (sinepw - ayn - axn * esine * temp3s)
        val u = atan2(sinu, cosu)
        val sin2u = 2.0 * sinu * cosu
        val cos2u = 2.0 * cosu * cosu - 1.0
        val tempP = 1.0 / pl
        val temp1p = CK2 * tempP
        val temp2p = temp1p * tempP

        // Short-period preliminaries
        val rk = r * (1.0 - 1.5 * temp2p * betal * x3thm1) + 0.5 * temp1p * x1mth2 * cos2u
        val uk = u - 0.25 * temp2p * x7thm1 * sin2u
        val xnodek = xnode + 1.5 * temp2p * cosio * sin2u
        val xinck = xincl + 1.5 * temp2p * cosio * sinio * cos2u

        // Orientation vectors -> ECI (km)
        val sinuk = sin(uk)
        val cosuk = cos(uk)
        val sinik = sin(xinck)
        val cosik = cos(xinck)
        val sinnok = sin(xnodek)
        val cosnok = cos(xnodek)

        val xmx = -sinnok * cosik
        val xmy = cosnok * cosik
        val ux = xmx * sinuk + cosnok * cosuk
        val uy = xmy * sinuk + sinnok * cosuk
        val uz = sinik * sinuk

        val rKm = rk * XKMPER
        return Vec3(rKm * ux, rKm * uy, rKm * uz)
    }

    fun observeAt(
        sat: TleRecord,
        epochMs: Long,
        latDeg: Double,
        lonDeg: Double,
        obsAltKm: Double = 0.05,
    ): TopocentricSatPos? {
        val tsinceMin = (epochMs - sat.epochMs) / 60_000.0
        val satEci = propagateEciKm(sat, tsinceMin) ?: return null
        val jd = SkyEphemeris.epochMsToJd(epochMs)
        val gmstRad = SkyEphemeris.gmstDeg(jd) * DEG2RAD

        val cosG = cos(gmstRad)
        val sinG = sin(gmstRad)
        val satX = satEci.x * cosG + satEci.y * sinG
        val satY = -satEci.x * sinG + satEci.y * cosG
        val satZ = satEci.z

        val latRad = latDeg * DEG2RAD
        val lonRad = lonDeg * DEG2RAD
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val sinLon = sin(lonRad)
        val cosLon = cos(lonRad)

        val nCurv = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
        val obsX = (nCurv + obsAltKm) * cosLat * cosLon
        val obsY = (nCurv + obsAltKm) * cosLat * sinLon
        val obsZ = (nCurv * (1.0 - WGS84_E2) + obsAltKm) * sinLat

        val rx = satX - obsX
        val ry = satY - obsY
        val rz = satZ - obsZ

        val south = sinLat * cosLon * rx + sinLat * sinLon * ry - cosLat * rz
        val east = -sinLon * rx + cosLon * ry
        val up = cosLat * cosLon * rx + cosLat * sinLon * ry + sinLat * rz

        val rangeKm = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1.0)
        val elevDeg = asin((up / rangeKm).coerceIn(-1.0, 1.0)) * RAD2DEG
        val azDeg = SkyEphemeris.norm360(atan2(east, -south) * RAD2DEG)
        val altKm = sqrt(satEci.x * satEci.x + satEci.y * satEci.y + satEci.z * satEci.z) - WGS84_A

        // Sun unit vector in ECI for shadow & phase magnitude check
        val sunEq = SkyEphemeris.sunEquatorial(jd)
        val sRa = sunEq.raDeg * DEG2RAD
        val sDec = sunEq.decDeg * DEG2RAD
        val sunUnit = Vec3(cos(sDec) * cos(sRa), cos(sDec) * sin(sRa), sin(sDec))

        val proj = satEci.x * sunUnit.x + satEci.y * sunUnit.y + satEci.z * sunUnit.z
        val sunlit = if (proj > 0.0) {
            true
        } else {
            val r2 = satEci.x * satEci.x + satEci.y * satEci.y + satEci.z * satEci.z
            val perpKm = sqrt(max(0.0, r2 - proj * proj))
            perpKm > WGS84_A * 0.996
        }

        // Observer ECI vector for solar phase angle
        val obsEciX = obsX * cosG - obsY * sinG
        val obsEciY = obsX * sinG + obsY * cosG
        val obsEciZ = obsZ
        val toObsX = (obsEciX - satEci.x) / rangeKm
        val toObsY = (obsEciY - satEci.y) / rangeKm
        val toObsZ = (obsEciZ - satEci.z) / rangeKm
        val cosPhase = (toObsX * sunUnit.x + toObsY * sunUnit.y + toObsZ * sunUnit.z).coerceIn(-1.0, 1.0)
        val phaseRad = acos(cosPhase)
        val phaseFn = max(0.04, (sin(phaseRad) + (PI - phaseRad) * cos(phaseRad)) / PI)
        val mag = (sat.stdMag + 5.0 * log10(rangeKm / 1000.0) - 2.5 * log10(phaseFn)).coerceIn(-4.5, 9.5)

        return TopocentricSatPos(
            azimuthDeg = azDeg,
            elevationDeg = elevDeg,
            rangeKm = rangeKm,
            altitudeKm = altKm,
            sunlit = sunlit,
            estimatedMag = mag,
        )
    }

    /**
     * Predicts visible (sunlit satellite + dark/twilight observer) passes over the next [daysAhead] days.
     */
    fun predictVisiblePasses(
        satellites: List<TleRecord>,
        startMs: Long,
        daysAhead: Int,
        latDeg: Double,
        lonDeg: Double,
        weather: SkyWeatherForecast,
        instrument: SkyInstrument,
        zoneId: ZoneId,
    ): List<SatellitePass> {
        if (satellites.isEmpty()) return emptyList()
        val endMs = startMs + daysAhead.coerceIn(1, 7) * 24L * 3600_000L

        // Precompute dark windows (sun altitude <= -4.5 deg) at 15-min intervals to skip daytime cleanly
        val darkWindows = mutableListOf<Pair<Long, Long>>()
        val coarseStepMs = 15L * 60_000L
        var winStart: Long? = null
        var t = startMs
        while (t <= endMs) {
            val sAlt = SkyEphemeris.sunHorizontal(t, latDeg, lonDeg).geometricAltDeg
            if (sAlt <= -4.5) {
                if (winStart == null) winStart = max(startMs, t - coarseStepMs)
            } else if (winStart != null) {
                darkWindows.add(winStart to min(endMs, t + coarseStepMs))
                winStart = null
            }
            t += coarseStepMs
        }
        if (winStart != null) darkWindows.add(winStart to endMs)

        val allPasses = mutableListOf<SatellitePass>()

        for (sat in satellites) {
            val isPriority = sat.category == "ISS" || sat.category == "TIANGONG" || sat.category == "HUBBLE" || sat.category == "STARLINK"
            val minPeakElev = if (isPriority) 12.0 else 24.0

            for ((wStart, wEnd) in darkWindows) {
                var cur = wStart
                while (cur <= wEnd) {
                    val p = observeAt(sat, cur, latDeg, lonDeg)
                    if (p != null && p.elevationDeg >= 10.0 && p.sunlit) {
                        val sAltHere = SkyEphemeris.sunHorizontal(cur, latDeg, lonDeg).geometricAltDeg
                        if (sAltHere <= -4.5) {
                            // Refine pass boundaries (5-second steps backwards & forwards)
                            var aos = cur
                            var back = cur - 5_000L
                            while (back >= wStart - 10L * 60_000L) {
                                val pb = observeAt(sat, back, latDeg, lonDeg) ?: break
                                if (pb.elevationDeg < 10.0 || !pb.sunlit) break
                                aos = back
                                back -= 5_000L
                            }

                            var los = cur
                            var fwd = cur + 5_000L
                            var maxElev = p.elevationDeg
                            var maxAz = p.azimuthDeg
                            var tca = cur
                            var bestMag = p.estimatedMag
                            var sunlitSamples = 0
                            var totalSamples = 0

                            while (fwd <= wEnd + 10L * 60_000L) {
                                val pf = observeAt(sat, fwd, latDeg, lonDeg) ?: break
                                if (pf.elevationDeg < 10.0 || !pf.sunlit) break
                                los = fwd
                                fwd += 5_000L
                            }

                            val durationSec = ((los - aos) / 1000L).toInt()
                            if (durationSec >= 35) {
                                // Build trajectory & exact peak
                                val traj = mutableListOf<SkyTrackPoint>()
                                val trajStep = max(10_000L, (los - aos) / 16L)
                                var sampleT = aos
                                while (sampleT <= los) {
                                    val sp = observeAt(sat, sampleT, latDeg, lonDeg)
                                    val sunAlt = SkyEphemeris.sunHorizontal(sampleT, latDeg, lonDeg).geometricAltDeg
                                    if (sp != null) {
                                        totalSamples++
                                        if (sp.sunlit) sunlitSamples++
                                        if (sp.elevationDeg > maxElev) {
                                            maxElev = sp.elevationDeg
                                            maxAz = sp.azimuthDeg
                                            tca = sampleT
                                            bestMag = sp.estimatedMag
                                        }
                                        val wh = weather.atEpochMs(sampleT)
                                        traj.add(SkyTrackPoint(sampleT, sp.elevationDeg, sp.azimuthDeg, sunAlt, wh?.cloudCoverPct))
                                    }
                                    sampleT += trajStep
                                }
                                if (traj.lastOrNull()?.epochMs != los) {
                                    observeAt(sat, los, latDeg, lonDeg)?.let { lp ->
                                        val sunAlt = SkyEphemeris.sunHorizontal(los, latDeg, lonDeg).geometricAltDeg
                                        traj.add(SkyTrackPoint(los, lp.elevationDeg, lp.azimuthDeg, sunAlt, weather.atEpochMs(los)?.cloudCoverPct))
                                    }
                                }

                                val sunAtPeak = SkyEphemeris.sunHorizontal(tca, latDeg, lonDeg).geometricAltDeg
                                if (maxElev >= minPeakElev && sunAtPeak <= -4.5) {
                                    val aosPos = observeAt(sat, aos, latDeg, lonDeg) ?: p
                                    val losPos = observeAt(sat, los, latDeg, lonDeg) ?: p
                                    val (moonEph, moonHor) = SkyEphemeris.moonHorizontal(tca, latDeg, lonDeg)
                                    val moonSep = SkyEphemeris.angularSeparationDeg(maxElev, maxAz, moonHor.altitudeDeg, moonHor.azimuthDeg)
                                    val wh = weather.atEpochMs(tca)

                                    val vis = VisibilityScorer.score(
                                        objectName = sat.displayName,
                                        eventMs = tca,
                                        zoneId = zoneId,
                                        sunAltDeg = sunAtPeak,
                                        objectAltDeg = maxElev,
                                        objectAzDeg = maxAz,
                                        magnitude = bestMag,
                                        instrument = instrument,
                                        moonIllumPct = moonEph.illuminationPct,
                                        moonAltDeg = moonHor.altitudeDeg,
                                        moonAngularSepDeg = moonSep,
                                        cloudCoverPct = wh?.cloudCoverPct,
                                        precipProbPct = wh?.precipProbPct,
                                    )
                                    val recInst = when {
                                        bestMag <= 4.5 -> RecommendedInstrument.NAKED_EYE
                                        bestMag <= 8.5 -> RecommendedInstrument.BINOCULARS
                                        else -> RecommendedInstrument.TELESCOPE
                                    }
                                    val passId = "sat_${sat.noradId}_${tca / 60_000L}"
                                    allPasses.add(
                                        SatellitePass(
                                            id = passId,
                                            noradId = sat.noradId,
                                            name = sat.name,
                                            displayName = sat.displayName,
                                            category = sat.category,
                                            aosMs = aos,
                                            tcaMs = tca,
                                            losMs = los,
                                            durationSec = durationSec,
                                            aosAzDeg = aosPos.azimuthDeg,
                                            maxElevDeg = maxElev,
                                            maxElevAzDeg = maxAz,
                                            losAzDeg = losPos.azimuthDeg,
                                            estimatedMag = bestMag,
                                            sunlitPct = if (totalSamples > 0) (sunlitSamples * 100 / totalSamples) else 100,
                                            recommendedInstrument = recInst,
                                            visibility = vis,
                                            trajectory = traj,
                                        )
                                    )
                                }
                            }
                            // Jump ahead past this pass (~45 min min before next LEO orbit!)
                            cur = los + 30L * 60_000L
                            continue
                        }
                    }
                    cur += 30_000L
                }
            }
        }

        return allPasses
            .sortedBy { it.aosMs }
            .distinctBy { "${it.noradId}_${it.tcaMs / 600_000L}" }
    }
}
