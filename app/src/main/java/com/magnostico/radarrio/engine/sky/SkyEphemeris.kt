package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.*
import com.magnostico.radarrio.engine.GeoMath
import java.time.Instant
import java.time.ZoneId
import kotlin.math.*

/**
 * Pure-Kotlin local astronomical ephemeris engine (zero network required, works at any latitude/longitude).
 *
 * Algorithms:
 * - Sun: Jean Meeus Ch. 25 solar coordinates + atmospheric refraction (~0.01 deg accuracy).
 * - Moon: Jean Meeus Ch. 47 truncated ELP-2000/82 series + topocentric parallax (~0.1 deg accuracy).
 * - Planets (Mercury..Neptune): JPL Standish Table 2a Keplerian elements (1800-2050 AD) with
 *   outer-planet perturbation terms + visual magnitude model.
 */
object SkyEphemeris {

    private const val DEG2RAD = PI / 180.0
    private const val RAD2DEG = 180.0 / PI
    private const val AU_KM = 149_597_870.7
    private const val EARTH_RADIUS_KM = 6378.137
    private const val SYNODIC_MONTH_DAYS = 29.530588853

    data class EquatorialPos(
        val raDeg: Double,     // 0..360 deg
        val decDeg: Double,    // -90..+90 deg
        val distAu: Double,
        val eclLonDeg: Double = 0.0,
        val eclLatDeg: Double = 0.0,
    )

    data class HorizontalPos(
        val azimuthDeg: Double,   // 0=N, 90=E, 180=S, 270=W
        val altitudeDeg: Double,  // apparent altitude (with refraction)
        val geometricAltDeg: Double,
    )

    data class MoonEphemeris(
        val raDeg: Double,
        val decDeg: Double,
        val eclLonDeg: Double,
        val eclLatDeg: Double,
        val distanceKm: Double,
        val phaseAngleDeg: Double,
        val phaseFraction: Double,
        val illuminationPct: Int,
        val ageDays: Double,
        val phaseNamePt: String,
        val isSupermoon: Boolean,
    )

    data class PlanetSpec(
        val id: String,
        val namePt: String,
        val symbol: String,
        val recommendedInstrument: RecommendedInstrument,
        // JPL Standish 1800-2050 AD Table 2a: a0, da, e0, de, i0, di, L0, dL, wBar0, dwBar, omega0, dOmega
        val a0: Double, val da: Double,
        val e0: Double, val de: Double,
        val i0: Double, val di: Double,
        val l0: Double, val dl: Double,
        val w0: Double, val dw: Double,
        val o0: Double, val doDeg: Double,
        // Extra outer-planet mean-anomaly terms (b, c, s, f)
        val b: Double = 0.0, val c: Double = 0.0, val s: Double = 0.0, val f: Double = 0.0,
    )

    private val EARTH_ELEMENTS = PlanetSpec(
        id = "earth", namePt = "Terra", symbol = "🌍",
        recommendedInstrument = RecommendedInstrument.INFO_ONLY,
        a0 = 1.00000261, da = 0.00000562,
        e0 = 0.01671123, de = -0.00004392,
        i0 = -0.00001531, di = -0.01294668,
        l0 = 100.46457166, dl = 35999.37244981,
        w0 = 102.93768193, dw = 0.32327364,
        o0 = 0.0, doDeg = 0.0,
    )

    val PLANETS: List<PlanetSpec> = listOf(
        PlanetSpec(
            id = "mercury", namePt = "Mercúrio", symbol = "☿",
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            a0 = 0.38709927, da = 0.00000037,
            e0 = 0.20563593, de = 0.00001906,
            i0 = 7.00497902, di = -0.00594749,
            l0 = 252.25032350, dl = 149472.67411175,
            w0 = 77.45779628, dw = 0.16047689,
            o0 = 48.33076593, doDeg = -0.12534081,
        ),
        PlanetSpec(
            id = "venus", namePt = "Vênus", symbol = "♀",
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            a0 = 0.72333566, da = 0.00000390,
            e0 = 0.00677672, de = -0.00004107,
            i0 = 3.39467605, di = -0.00078890,
            l0 = 181.97909950, dl = 58517.81538729,
            w0 = 131.60246718, dw = 0.00268329,
            o0 = 76.67984255, doDeg = -0.27769418,
        ),
        PlanetSpec(
            id = "mars", namePt = "Marte", symbol = "♂",
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            a0 = 1.52371034, da = 0.00001847,
            e0 = 0.09339410, de = 0.00007882,
            i0 = 1.84969142, di = -0.00813131,
            l0 = -4.55343205, dl = 19140.30268499,
            w0 = -23.94362959, dw = 0.44441088,
            o0 = 49.55953891, doDeg = -0.29257343,
        ),
        PlanetSpec(
            id = "jupiter", namePt = "Júpiter", symbol = "♃",
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            a0 = 5.20288700, da = -0.00011607,
            e0 = 0.04838624, de = -0.00013253,
            i0 = 1.30439695, di = -0.00183714,
            l0 = 34.39644051, dl = 3034.74612775,
            w0 = 14.72847983, dw = 0.21252668,
            o0 = 100.47390909, doDeg = 0.20469106,
            b = -0.00012452, c = 0.06064060, s = -0.35635438, f = 38.35125000,
        ),
        PlanetSpec(
            id = "saturn", namePt = "Saturno", symbol = "♄",
            recommendedInstrument = RecommendedInstrument.NAKED_EYE,
            a0 = 9.53667594, da = -0.00125060,
            e0 = 0.05386179, de = -0.00050991,
            i0 = 2.48599187, di = 0.00193609,
            l0 = 49.95424423, dl = 1222.49362201,
            w0 = 92.59887831, dw = -0.41897216,
            o0 = 113.66242448, doDeg = -0.28867794,
            b = 0.00025899, c = -0.13434469, s = 0.87320147, f = 38.35125000,
        ),
        PlanetSpec(
            id = "uranus", namePt = "Urano", symbol = "⛢",
            recommendedInstrument = RecommendedInstrument.BINOCULARS,
            a0 = 19.18916464, da = -0.00196176,
            e0 = 0.04725744, de = -0.00004397,
            i0 = 0.77263783, di = -0.00242939,
            l0 = 313.23810451, dl = 428.48202785,
            w0 = 170.95427630, dw = 0.40805281,
            o0 = 74.01692503, doDeg = 0.04240589,
            b = 0.00058331, c = -0.97731848, s = 0.17689245, f = 7.67025000,
        ),
        PlanetSpec(
            id = "neptune", namePt = "Netuno", symbol = "♆",
            recommendedInstrument = RecommendedInstrument.TELESCOPE,
            a0 = 30.06992276, da = 0.00026291,
            e0 = 0.00859048, de = 0.00005105,
            i0 = 1.77004347, di = 0.00035372,
            l0 = -55.12002969, dl = 218.45945325,
            w0 = 44.96476227, dw = -0.32241464,
            o0 = 131.78422574, doDeg = -0.00508664,
            b = -0.00041348, c = 0.68346318, s = -0.10162547, f = 7.67025000,
        ),
    )

    fun norm360(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    fun epochMsToJd(epochMs: Long): Double = epochMs / 86_400_000.0 + 2440587.5

    fun jdToCenturies(jd: Double): Double = (jd - 2451545.0) / 36525.0

    fun gmstDeg(jd: Double): Double {
        val t = jdToCenturies(jd)
        return norm360(
            280.46061837 +
                360.98564736629 * (jd - 2451545.0) +
                0.000387933 * t * t -
                (t * t * t) / 38_710_000.0
        )
    }

    fun obliquityDeg(jd: Double): Double {
        val t = jdToCenturies(jd)
        return 23.4392911 - 0.013004167 * t - 1.638889e-7 * t * t + 5.036111e-7 * t * t * t
    }

    fun atmosphericRefractionDeg(geometricAltDeg: Double): Double {
        if (geometricAltDeg < -1.5) return 0.0
        val arg = (geometricAltDeg + 10.3 / (geometricAltDeg + 5.11)) * DEG2RAD
        val rArcmin = 1.02 / tan(arg)
        return max(0.0, rArcmin / 60.0)
    }

    fun equatorialToHorizontal(
        raDeg: Double,
        decDeg: Double,
        jd: Double,
        latDeg: Double,
        lonDeg: Double,
        applyRefraction: Boolean = true,
        topocentricParallaxDeg: Double = 0.0,
    ): HorizontalPos {
        val lst = norm360(gmstDeg(jd) + lonDeg)
        val haRad = norm360(lst - raDeg) * DEG2RAD
        val latRad = latDeg * DEG2RAD
        val decRad = decDeg * DEG2RAD

        val sinAlt = sin(latRad) * sin(decRad) + cos(latRad) * cos(decRad) * cos(haRad)
        var geomAltDeg = asin(sinAlt.coerceIn(-1.0, 1.0)) * RAD2DEG

        if (topocentricParallaxDeg > 0.0) {
            geomAltDeg -= topocentricParallaxDeg * cos(geomAltDeg * DEG2RAD)
        }

        val y = -cos(decRad) * sin(haRad)
        val x = sin(decRad) * cos(latRad) - cos(decRad) * sin(latRad) * cos(haRad)
        val azDeg = norm360(atan2(y, x) * RAD2DEG)
        val apparentAlt = if (applyRefraction) geomAltDeg + atmosphericRefractionDeg(geomAltDeg) else geomAltDeg
        return HorizontalPos(azimuthDeg = azDeg, altitudeDeg = apparentAlt, geometricAltDeg = geomAltDeg)
    }

    fun angularSeparationDeg(alt1Deg: Double, az1Deg: Double, alt2Deg: Double, az2Deg: Double): Double {
        val a1 = alt1Deg * DEG2RAD
        val a2 = alt2Deg * DEG2RAD
        val dAz = (az1Deg - az2Deg) * DEG2RAD
        val cosSep = sin(a1) * sin(a2) + cos(a1) * cos(a2) * cos(dAz)
        return acos(cosSep.coerceIn(-1.0, 1.0)) * RAD2DEG
    }

    fun sunEquatorial(jd: Double): EquatorialPos {
        val t = jdToCenturies(jd)
        val l0 = norm360(280.46646 + 36000.76983 * t + 0.0003032 * t * t)
        val m = norm360(357.52911 + 35999.05029 * t - 0.0001537 * t * t)
        val mRad = m * DEG2RAD
        val c = (1.914602 - 0.004817 * t - 0.000014 * t * t) * sin(mRad) +
            (0.019993 - 0.000101 * t) * sin(2.0 * mRad) +
            0.000289 * sin(3.0 * mRad)
        val trueLon = norm360(l0 + c)
        val omega = (125.04 - 1934.136 * t) * DEG2RAD
        val appLon = norm360(trueLon - 0.00569 - 0.00478 * sin(omega))
        val e = 0.016708634 - 0.000042037 * t - 0.0000001267 * t * t
        val nu = (m + c) * DEG2RAD
        val distAu = 1.000001018 * (1.0 - e * e) / (1.0 + e * cos(nu))

        val eps = (obliquityDeg(jd) + 0.00256 * cos(omega)) * DEG2RAD
        val lam = appLon * DEG2RAD
        val ra = norm360(atan2(cos(eps) * sin(lam), cos(lam)) * RAD2DEG)
        val dec = asin((sin(eps) * sin(lam)).coerceIn(-1.0, 1.0)) * RAD2DEG
        return EquatorialPos(raDeg = ra, decDeg = dec, distAu = distAu, eclLonDeg = appLon, eclLatDeg = 0.0)
    }

    fun sunHorizontal(epochMs: Long, latDeg: Double, lonDeg: Double): HorizontalPos {
        val jd = epochMsToJd(epochMs)
        val eq = sunEquatorial(jd)
        return equatorialToHorizontal(eq.raDeg, eq.decDeg, jd, latDeg, lonDeg, applyRefraction = true)
    }

    fun moonEphemeris(jd: Double): MoonEphemeris {
        val t = jdToCenturies(jd)
        val t2 = t * t
        val t3 = t2 * t
        val t4 = t3 * t

        val lp = norm360(218.3164477 + 481267.88123421 * t - 0.0015786 * t2 + t3 / 538841.0 - t4 / 65194000.0)
        val d = norm360(297.8501921 + 445267.1114034 * t - 0.0018819 * t2 + t3 / 545868.0 - t4 / 113065000.0)
        val m = norm360(357.5291092 + 35999.0502909 * t - 0.0001536 * t2 + t3 / 24490000.0)
        val mp = norm360(134.9633964 + 477198.8675055 * t + 0.0087414 * t2 + t3 / 69699.0 - t4 / 14712000.0)
        val f = norm360(93.2720950 + 483202.0175233 * t - 0.0036539 * t2 - t3 / 3526000.0 + t4 / 863310000.0)

        val e = 1.0 - 0.002516 * t - 0.0000074 * t2
        val e2 = e * e
        val a1 = norm360(119.75 + 131.849 * t) * DEG2RAD
        val a2 = norm360(53.09 + 479264.290 * t) * DEG2RAD
        val a3 = norm360(313.45 + 481266.484 * t) * DEG2RAD

        val dR = d * DEG2RAD
        val mR = m * DEG2RAD
        val mpR = mp * DEG2RAD
        val fR = f * DEG2RAD

        // Top terms from Meeus Table 47.A (longitude in 1e-6 deg, distance in 1e-3 km)
        var sumL = 0.0
        var sumR = 0.0
        fun termLR(cd: Int, cm: Int, cmp: Int, cf: Int, lCoeff: Double, rCoeff: Double) {
            val arg = cd * dR + cm * mR + cmp * mpR + cf * fR
            val eFactor = when (abs(cm)) {
                1 -> e
                2 -> e2
                else -> 1.0
            }
            if (lCoeff != 0.0) sumL += lCoeff * eFactor * sin(arg)
            if (rCoeff != 0.0) sumR += rCoeff * eFactor * cos(arg)
        }

        termLR(0, 0, 1, 0, 6288774.0, -20905355.0)
        termLR(2, 0, -1, 0, 1274027.0, -3699111.0)
        termLR(2, 0, 0, 0, 658314.0, -2955968.0)
        termLR(0, 0, 2, 0, 213618.0, -569925.0)
        termLR(0, 1, 0, 0, -185116.0, 48888.0)
        termLR(0, 0, 0, 2, -114332.0, -3149.0)
        termLR(2, 0, -2, 0, 58793.0, 246158.0)
        termLR(2, -1, -1, 0, 57066.0, -152138.0)
        termLR(2, 0, 1, 0, 53322.0, -170733.0)
        termLR(2, -1, 0, 0, 45758.0, -204586.0)
        termLR(0, 1, -1, 0, -40923.0, -129620.0)
        termLR(1, 0, 0, 0, -34720.0, 108743.0)
        termLR(0, 1, 1, 0, -30383.0, 104755.0)
        termLR(2, 0, 0, -2, 15327.0, 10321.0)
        termLR(0, 0, 1, 2, -12528.0, 0.0)
        termLR(0, 0, 1, -2, 10980.0, 79661.0)
        termLR(4, 0, -1, 0, 10675.0, -34782.0)
        termLR(0, 0, 3, 0, 10034.0, -23210.0)
        termLR(4, 0, -2, 0, 8548.0, -21636.0)
        termLR(2, 1, -1, 0, -7888.0, 24208.0)
        termLR(2, 1, 0, 0, -6766.0, 30824.0)
        termLR(1, 0, -1, 0, -5163.0, -8379.0)
        termLR(1, 1, 0, 0, 4987.0, -16675.0)
        termLR(2, -1, 1, 0, 4036.0, -12831.0)
        termLR(2, 0, 2, 0, 3994.0, -10445.0)
        sumL += 3958.0 * sin(a1) + 1962.0 * sin((lp - f) * DEG2RAD) + 318.0 * sin(a2)

        // Top terms from Meeus Table 47.B (latitude in 1e-6 deg)
        var sumB = 0.0
        fun termB(cd: Int, cm: Int, cmp: Int, cf: Int, bCoeff: Double) {
            val arg = cd * dR + cm * mR + cmp * mpR + cf * fR
            val eFactor = when (abs(cm)) {
                1 -> e
                2 -> e2
                else -> 1.0
            }
            sumB += bCoeff * eFactor * sin(arg)
        }
        termB(0, 0, 0, 1, 5128122.0)
        termB(0, 0, 1, 1, 280602.0)
        termB(0, 0, 1, -1, 277693.0)
        termB(2, 0, 0, -1, 173237.0)
        termB(2, 0, -1, 1, 55413.0)
        termB(2, 0, -1, -1, 46271.0)
        termB(2, 0, 0, 1, 32573.0)
        termB(0, 0, 2, 1, 17198.0)
        termB(2, 0, 1, -1, 9266.0)
        termB(0, 0, 2, -1, 8822.0)
        termB(2, -1, 0, -1, 8216.0)
        termB(2, 0, -2, -1, 4324.0)
        sumB += -2235.0 * sin(lp * DEG2RAD) + 382.0 * sin(a3) +
            175.0 * sin(a1 - fR) + 175.0 * sin(a1 + fR) +
            127.0 * sin((lp - mp) * DEG2RAD) - 115.0 * sin((lp + mp) * DEG2RAD)

        val eclLon = norm360(lp + sumL / 1_000_000.0)
        val eclLat = sumB / 1_000_000.0
        val distKm = 385000.56 + sumR / 1000.0

        val eps = obliquityDeg(jd) * DEG2RAD
        val lam = eclLon * DEG2RAD
        val bet = eclLat * DEG2RAD
        val ra = norm360(atan2(sin(lam) * cos(eps) - tan(bet) * sin(eps), cos(lam)) * RAD2DEG)
        val dec = asin((sin(bet) * cos(eps) + cos(bet) * sin(eps) * sin(lam)).coerceIn(-1.0, 1.0)) * RAD2DEG

        val sun = sunEquatorial(jd)
        val sunDistKm = sun.distAu * AU_KM
        val cosPsi = sin(sun.decDeg * DEG2RAD) * sin(dec * DEG2RAD) +
            cos(sun.decDeg * DEG2RAD) * cos(dec * DEG2RAD) * cos((sun.raDeg - ra) * DEG2RAD)
        val psi = acos(cosPsi.coerceIn(-1.0, 1.0))
        val phaseAngleRad = atan2(sunDistKm * sin(psi), distKm - sunDistKm * cos(psi))
        val phaseAngleDeg = phaseAngleRad * RAD2DEG
        val illumFrac = ((1.0 + cos(phaseAngleRad)) / 2.0).coerceIn(0.0, 1.0)
        val illumPct = (illumFrac * 100.0).roundToInt().coerceIn(0, 100)

        val eclPhaseDeg = norm360(eclLon - sun.eclLonDeg)
        val ageDays = (eclPhaseDeg / 360.0) * SYNODIC_MONTH_DAYS
        val phaseName = moonPhaseNamePt(eclPhaseDeg)
        val isSupermoon = illumPct >= 95 && distKm <= 363_000.0

        return MoonEphemeris(
            raDeg = ra,
            decDeg = dec,
            eclLonDeg = eclLon,
            eclLatDeg = eclLat,
            distanceKm = distKm,
            phaseAngleDeg = phaseAngleDeg,
            phaseFraction = eclPhaseDeg / 360.0,
            illuminationPct = illumPct,
            ageDays = ageDays,
            phaseNamePt = phaseName,
            isSupermoon = isSupermoon,
        )
    }

    fun moonPhaseNamePt(eclPhaseDeg: Double): String {
        val p = norm360(eclPhaseDeg)
        return when {
            p < 11.25 || p >= 348.75 -> "Lua Nova"
            p < 78.75 -> "Lua Crescente"
            p < 101.25 -> "Quarto Crescente"
            p < 168.75 -> "Crescente Gibosa"
            p < 191.25 -> "Lua Cheia"
            p < 258.75 -> "Minguante Gibosa"
            p < 281.25 -> "Quarto Minguante"
            else -> "Lua Minguante"
        }
    }

    fun moonHorizontal(epochMs: Long, latDeg: Double, lonDeg: Double): Pair<MoonEphemeris, HorizontalPos> {
        val jd = epochMsToJd(epochMs)
        val m = moonEphemeris(jd)
        val parallaxDeg = asin((EARTH_RADIUS_KM / m.distanceKm).coerceIn(0.0, 1.0)) * RAD2DEG
        val horiz = equatorialToHorizontal(
            raDeg = m.raDeg,
            decDeg = m.decDeg,
            jd = jd,
            latDeg = latDeg,
            lonDeg = lonDeg,
            applyRefraction = true,
            topocentricParallaxDeg = parallaxDeg,
        )
        return m to horiz
    }

    private fun heliocentricEclipticXyz(spec: PlanetSpec, t: Double): Triple<Double, Double, Double> {
        val a = spec.a0 + spec.da * t
        val e = spec.e0 + spec.de * t
        val iRad = (spec.i0 + spec.di * t) * DEG2RAD
        val l = spec.l0 + spec.dl * t
        val wBar = spec.w0 + spec.dw * t
        val oRad = (spec.o0 + spec.doDeg * t) * DEG2RAD
        val wRad = (wBar - (spec.o0 + spec.doDeg * t)) * DEG2RAD

        var mDeg = l - wBar +
            spec.b * t * t +
            spec.c * cos(spec.f * t * DEG2RAD) +
            spec.s * sin(spec.f * t * DEG2RAD)
        mDeg = ((mDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        val mRad = mDeg * DEG2RAD

        // Solve Kepler's equation E - e*sin(E) = M via Newton-Raphson
        var bigE = mRad + e * sin(mRad)
        for (iter in 0 until 8) {
            val fVal = bigE - e * sin(bigE) - mRad
            val fPrime = 1.0 - e * cos(bigE)
            val delta = fVal / fPrime
            bigE -= delta
            if (abs(delta) < 1e-9) break
        }

        val xp = a * (cos(bigE) - e)
        val yp = a * sqrt(max(0.0, 1.0 - e * e)) * sin(bigE)

        val cosO = cos(oRad)
        val sinO = sin(oRad)
        val cosW = cos(wRad)
        val sinW = sin(wRad)
        val cosI = cos(iRad)
        val sinI = sin(iRad)

        val x = (cosW * cosO - sinW * sinO * cosI) * xp + (-sinW * cosO - cosW * sinO * cosI) * yp
        val y = (cosW * sinO + sinW * cosO * cosI) * xp + (-sinW * sinO + cosW * cosO * cosI) * yp
        val z = (sinW * sinI) * xp + (cosW * sinI) * yp
        return Triple(x, y, z)
    }

    data class PlanetInstant(
        val raDeg: Double,
        val decDeg: Double,
        val distAu: Double,
        val helioAu: Double,
        val elongationDeg: Double,
        val magnitude: Double,
    )

    fun planetPosition(spec: PlanetSpec, jd: Double): PlanetInstant {
        val t = jdToCenturies(jd)
        val (px, py, pz) = heliocentricEclipticXyz(spec, t)
        val (ex, ey, ez) = heliocentricEclipticXyz(EARTH_ELEMENTS, t)

        val dx = px - ex
        val dy = py - ey
        val dz = pz - ez

        val delta = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-6)
        val r = sqrt(px * px + py * py + pz * pz).coerceAtLeast(1e-6)
        val re = sqrt(ex * ex + ey * ey + ez * ez).coerceAtLeast(1e-6)

        val eps = obliquityDeg(jd) * DEG2RAD
        val xEq = dx
        val yEq = dy * cos(eps) - dz * sin(eps)
        val zEq = dy * sin(eps) + dz * cos(eps)

        val ra = norm360(atan2(yEq, xEq) * RAD2DEG)
        val dec = asin((zEq / delta).coerceIn(-1.0, 1.0)) * RAD2DEG

        val cosPhase = ((r * r + delta * delta - re * re) / (2.0 * r * delta)).coerceIn(-1.0, 1.0)
        val phaseDeg = acos(cosPhase) * RAD2DEG
        val cosElong = ((re * re + delta * delta - r * r) / (2.0 * re * delta)).coerceIn(-1.0, 1.0)
        val elongDeg = acos(cosElong) * RAD2DEG

        val mag = planetMagnitude(spec.id, r, delta, phaseDeg)
        return PlanetInstant(
            raDeg = ra,
            decDeg = dec,
            distAu = delta,
            helioAu = r,
            elongationDeg = elongDeg,
            magnitude = mag,
        )
    }

    private fun planetMagnitude(id: String, r: Double, delta: Double, phaseDeg: Double): Double {
        val dTerm = 5.0 * log10(max(1e-4, r * delta))
        val p = phaseDeg / 100.0
        return when (id) {
            "mercury" -> -0.60 + dTerm + 4.98 * p - 4.88 * p * p + 3.02 * p * p * p
            "venus" -> -4.40 + dTerm + 0.09 * p + 2.39 * p * p - 0.65 * p * p * p
            "mars" -> -1.52 + dTerm + 1.60 * p
            "jupiter" -> -9.40 + dTerm + 0.50 * p
            "saturn" -> -8.88 + dTerm + 4.40 * p - 0.35 // average ring contribution
            "uranus" -> -7.19 + dTerm + 0.28 * p
            "neptune" -> -6.87 + dTerm
            else -> 0.0
        }
    }

    /**
     * Computes Sun twilight & golden/blue hour schedule for the night starting on the local date
     * containing [nowMs] (if it's after midnight and before sunrise, uses the ongoing night).
     */
    fun computeSunTwilightForNight(
        nowMs: Long,
        latDeg: Double,
        lonDeg: Double,
        zoneId: ZoneId,
    ): SunTwilightInfo {
        val nowSun = sunHorizontal(nowMs, latDeg, lonDeg)
        val localNow = Instant.ofEpochMilli(nowMs).atZone(zoneId)

        // Anchor the solar window at local 12:00 of the relevant observing day
        val anchorDate = if (localNow.hour < 6) localNow.toLocalDate().minusDays(1) else localNow.toLocalDate()
        val noonStartMs = anchorDate.atTime(12, 0).atZone(zoneId).toInstant().toEpochMilli()
        val morningStartMs = anchorDate.atTime(0, 0).atZone(zoneId).toInstant().toEpochMilli()
        val noonEndMs = noonStartMs + 24L * 3600_000L

        fun sunGeomAlt(t: Long): Double = sunHorizontal(t, latDeg, lonDeg).geometricAltDeg

        val sunriseToday = findCrossing(morningStartMs, noonStartMs, -0.833, rising = true, ::sunGeomAlt)
        val goldenStart = findCrossing(noonStartMs, noonStartMs + 12L * 3600_000L, 6.0, rising = false, ::sunGeomAlt)
        val sunset = findCrossing(noonStartMs, noonStartMs + 14L * 3600_000L, -0.833, rising = false, ::sunGeomAlt)
        val blueStart = findCrossing(noonStartMs, noonStartMs + 14L * 3600_000L, -4.0, rising = false, ::sunGeomAlt)
        val civilDusk = findCrossing(noonStartMs, noonStartMs + 15L * 3600_000L, -6.0, rising = false, ::sunGeomAlt)
        val nauticalDusk = findCrossing(noonStartMs, noonStartMs + 16L * 3600_000L, -12.0, rising = false, ::sunGeomAlt)
        val astroDusk = findCrossing(noonStartMs, noonStartMs + 16L * 3600_000L, -18.0, rising = false, ::sunGeomAlt)

        val midnightApprox = noonStartMs + 12L * 3600_000L
        val astroDawn = findCrossing(midnightApprox - 2L * 3600_000L, noonEndMs, -18.0, rising = true, ::sunGeomAlt)
        val nauticalDawn = findCrossing(midnightApprox - 2L * 3600_000L, noonEndMs, -12.0, rising = true, ::sunGeomAlt)
        val civilDawn = findCrossing(midnightApprox, noonEndMs, -6.0, rising = true, ::sunGeomAlt)
        val nextSunrise = findCrossing(midnightApprox, noonEndMs, -0.833, rising = true, ::sunGeomAlt)

        val darknessLabel = when {
            nowSun.geometricAltDeg > 0.0 -> "Dia (Sol acima do horizonte)"
            nowSun.geometricAltDeg > -6.0 -> "Crepúsculo civil"
            nowSun.geometricAltDeg > -12.0 -> "Crepúsculo náutico"
            nowSun.geometricAltDeg > -18.0 -> "Crepúsculo astronômico"
            else -> "Noite astronômica (céu escuro)"
        }

        return SunTwilightInfo(
            sunriseMs = sunriseToday,
            sunsetMs = sunset,
            goldenHourStartMs = goldenStart,
            goldenHourEndMs = sunset,
            blueHourStartMs = blueStart,
            blueHourEndMs = civilDusk,
            civilDuskMs = civilDusk,
            nauticalDuskMs = nauticalDusk,
            astroDuskMs = astroDusk,
            astroDawnMs = astroDawn,
            nauticalDawnMs = nauticalDawn,
            civilDawnMs = civilDawn,
            nextSunriseMs = nextSunrise,
            currentSunAltDeg = nowSun.altitudeDeg,
            currentSunAzDeg = nowSun.azimuthDeg,
            skyDarknessLabel = darknessLabel,
        )
    }

    fun computeMoonForNight(
        nowMs: Long,
        latDeg: Double,
        lonDeg: Double,
        sun: SunTwilightInfo,
        weather: SkyWeatherForecast,
        instrument: SkyInstrument,
        zoneId: ZoneId,
    ): MoonInfo {
        val (mNow, hNow) = moonHorizontal(nowMs, latDeg, lonDeg)
        val (sigla, dirNome) = GeoMath.compassDir(hNow.azimuthDeg)

        val nightStart = (sun.sunsetMs ?: (nowMs - 2L * 3600_000L)) - 2L * 3600_000L
        val nightEnd = (sun.nextSunriseMs ?: (nightStart + 14L * 3600_000L)) + 2L * 3600_000L

        fun moonAlt(t: Long): Double = moonHorizontal(t, latDeg, lonDeg).second.altitudeDeg
        val riseMs = findCrossing(nightStart, nightEnd, 0.0, rising = true, ::moonAlt)
        val setMs = findCrossing(nightStart, nightEnd, 0.0, rising = false, ::moonAlt)

        val trajectory = mutableListOf<SkyTrackPoint>()
        var bestMs = nowMs
        var bestAlt = -90.0
        var bestAz = hNow.azimuthDeg
        var bestSunAlt = sun.currentSunAltDeg
        var bestScoreVal = -1.0

        val stepMs = 20L * 60_000L
        var t = nightStart
        while (t <= nightEnd) {
            val (_, h) = moonHorizontal(t, latDeg, lonDeg)
            val sAlt = sunHorizontal(t, latDeg, lonDeg).geometricAltDeg
            val w = weather.atEpochMs(t)
            trajectory.add(SkyTrackPoint(t, h.altitudeDeg, h.azimuthDeg, sAlt, w?.cloudCoverPct))
            if (h.altitudeDeg > 0.0 && sAlt <= -2.0) {
                val sc = VisibilityScorer.score(
                    objectName = "Lua",
                    eventMs = t,
                    zoneId = zoneId,
                    sunAltDeg = sAlt,
                    objectAltDeg = h.altitudeDeg,
                    objectAzDeg = h.azimuthDeg,
                    magnitude = -12.7 + (1.0 - mNow.illuminationPct / 100.0) * 5.0,
                    instrument = instrument,
                    moonIllumPct = mNow.illuminationPct,
                    moonAltDeg = h.altitudeDeg,
                    moonAngularSepDeg = 0.0,
                    cloudCoverPct = w?.cloudCoverPct,
                    precipProbPct = w?.precipProbPct,
                    isMoonSelf = true,
                )
                if (sc.score > bestScoreVal || (sc.score == bestScoreVal && h.altitudeDeg > bestAlt)) {
                    bestScoreVal = sc.score
                    bestMs = t
                    bestAlt = h.altitudeDeg
                    bestAz = h.azimuthDeg
                    bestSunAlt = sAlt
                }
            }
            t += stepMs
        }

        val evalMs = if (bestScoreVal >= 0.0) bestMs else nowMs
        val (_, evalH) = moonHorizontal(evalMs, latDeg, lonDeg)
        val evalSunAlt = if (bestScoreVal >= 0.0) bestSunAlt else sun.currentSunAltDeg
        val evalW = weather.atEpochMs(evalMs)
        val moonVis = VisibilityScorer.score(
            objectName = mNow.phaseNamePt,
            eventMs = evalMs,
            zoneId = zoneId,
            sunAltDeg = evalSunAlt,
            objectAltDeg = evalH.altitudeDeg,
            objectAzDeg = evalH.azimuthDeg,
            magnitude = -12.7 + (1.0 - mNow.illuminationPct / 100.0) * 5.0,
            instrument = instrument,
            moonIllumPct = mNow.illuminationPct,
            moonAltDeg = evalH.altitudeDeg,
            moonAngularSepDeg = 0.0,
            cloudCoverPct = evalW?.cloudCoverPct,
            precipProbPct = evalW?.precipProbPct,
            isMoonSelf = true,
        )

        return MoonInfo(
            phaseAngleDeg = mNow.phaseAngleDeg,
            phaseFraction = mNow.phaseFraction,
            illuminationPct = mNow.illuminationPct,
            ageDays = mNow.ageDays,
            phaseNamePt = mNow.phaseNamePt,
            isSupermoon = mNow.isSupermoon,
            distanceKm = mNow.distanceKm,
            altitudeDeg = hNow.altitudeDeg,
            azimuthDeg = hNow.azimuthDeg,
            compassSigla = sigla,
            compassName = dirNome,
            riseMs = riseMs,
            setMs = setMs,
            bestMs = if (bestScoreVal >= 0.0) bestMs else null,
            maxAltDeg = if (bestAlt > -80.0) bestAlt else hNow.altitudeDeg,
            visibility = moonVis,
            trajectory = trajectory,
        )
    }

    fun computePlanetsForNight(
        nowMs: Long,
        latDeg: Double,
        lonDeg: Double,
        sun: SunTwilightInfo,
        weather: SkyWeatherForecast,
        instrument: SkyInstrument,
        zoneId: ZoneId,
    ): List<PlanetInfo> {
        val jdNow = epochMsToJd(nowMs)
        val nightStart = sun.sunsetMs ?: (nowMs - 2L * 3600_000L)
        val nightEnd = sun.nextSunriseMs ?: (nightStart + 12L * 3600_000L)
        val scanStart = nightStart - 60L * 60_000L
        val scanEnd = nightEnd + 60L * 60_000L
        val stepMs = 20L * 60_000L

        // Precompute Sun & Moon horizontal positions on the 20-min grid once for all 7 planets
        val gridTimes = mutableListOf<Long>()
        val gridSunAlt = mutableListOf<Double>()
        val gridMoonAlt = mutableListOf<Double>()
        val gridMoonAz = mutableListOf<Double>()
        val gridMoonIllum = mutableListOf<Int>()
        var t = scanStart
        while (t <= scanEnd) {
            gridTimes.add(t)
            gridSunAlt.add(sunHorizontal(t, latDeg, lonDeg).geometricAltDeg)
            val (me, mh) = moonHorizontal(t, latDeg, lonDeg)
            gridMoonAlt.add(mh.altitudeDeg)
            gridMoonAz.add(mh.azimuthDeg)
            gridMoonIllum.add(me.illuminationPct)
            t += stepMs
        }

        return PLANETS.map { spec ->
            val pNow = planetPosition(spec, jdNow)
            val hNow = equatorialToHorizontal(pNow.raDeg, pNow.decDeg, jdNow, latDeg, lonDeg)
            val (sigla, dirNome) = GeoMath.compassDir(hNow.azimuthDeg)

            // Planet RA/Dec moves < 0.05 deg in 12 hours; use mid-night RA/Dec for fast rise/set + trajectory
            val midJd = epochMsToJd((scanStart + scanEnd) / 2L)
            val pMid = planetPosition(spec, midJd)

            fun planetAltAt(epochMs: Long): Double =
                equatorialToHorizontal(pMid.raDeg, pMid.decDeg, epochMsToJd(epochMs), latDeg, lonDeg).altitudeDeg

            val riseMs = findCrossing(scanStart, scanEnd, 0.0, rising = true, ::planetAltAt)
            val setMs = findCrossing(scanStart, scanEnd, 0.0, rising = false, ::planetAltAt)

            val trajectory = ArrayList<SkyTrackPoint>(gridTimes.size)
            var bestScore: VisibilityScore? = null
            var bestMs: Long? = null
            var bestAlt = -90.0
            var bestAz = hNow.azimuthDeg
            var windowStart: Long? = null
            var windowEnd: Long? = null

            for (i in gridTimes.indices) {
                val ts = gridTimes[i]
                val h = equatorialToHorizontal(pMid.raDeg, pMid.decDeg, epochMsToJd(ts), latDeg, lonDeg)
                val sAlt = gridSunAlt[i]
                val w = weather.atEpochMs(ts)
                trajectory.add(SkyTrackPoint(ts, h.altitudeDeg, h.azimuthDeg, sAlt, w?.cloudCoverPct))

                if (sAlt <= -5.0 && h.altitudeDeg >= 8.0) {
                    if (windowStart == null) windowStart = ts
                    windowEnd = ts
                }

                if (sAlt <= -3.0 && h.altitudeDeg > 0.0) {
                    val moonSep = angularSeparationDeg(h.altitudeDeg, h.azimuthDeg, gridMoonAlt[i], gridMoonAz[i])
                    val sc = VisibilityScorer.score(
                        objectName = spec.namePt,
                        eventMs = ts,
                        zoneId = zoneId,
                        sunAltDeg = sAlt,
                        objectAltDeg = h.altitudeDeg,
                        objectAzDeg = h.azimuthDeg,
                        magnitude = pMid.magnitude,
                        instrument = instrument,
                        moonIllumPct = gridMoonIllum[i],
                        moonAltDeg = gridMoonAlt[i],
                        moonAngularSepDeg = moonSep,
                        cloudCoverPct = w?.cloudCoverPct,
                        precipProbPct = w?.precipProbPct,
                    )
                    if (bestScore == null || sc.score > bestScore.score ||
                        (sc.score == bestScore.score && h.altitudeDeg > bestAlt)
                    ) {
                        bestScore = sc
                        bestMs = ts
                        bestAlt = h.altitudeDeg
                        bestAz = h.azimuthDeg
                    }
                }
            }

            val finalScore = bestScore ?: VisibilityScorer.score(
                objectName = spec.namePt,
                eventMs = nowMs,
                zoneId = zoneId,
                sunAltDeg = sun.currentSunAltDeg,
                objectAltDeg = hNow.altitudeDeg,
                objectAzDeg = hNow.azimuthDeg,
                magnitude = pNow.magnitude,
                instrument = instrument,
                moonIllumPct = gridMoonIllum.firstOrNull() ?: 0,
                moonAltDeg = gridMoonAlt.firstOrNull() ?: -10.0,
                moonAngularSepDeg = 90.0,
                cloudCoverPct = weather.atEpochMs(nowMs)?.cloudCoverPct,
                precipProbPct = weather.atEpochMs(nowMs)?.precipProbPct,
            )

            PlanetInfo(
                id = spec.id,
                namePt = spec.namePt,
                symbol = spec.symbol,
                currentAltDeg = hNow.altitudeDeg,
                currentAzDeg = hNow.azimuthDeg,
                compassSigla = sigla,
                compassName = dirNome,
                magnitude = pNow.magnitude,
                distanceAu = pNow.distAu,
                elongationDeg = pNow.elongationDeg,
                riseMs = riseMs,
                setMs = setMs,
                bestWindowStartMs = windowStart,
                bestWindowEndMs = windowEnd,
                bestPeakMs = bestMs,
                bestPeakAltDeg = if (bestAlt > -80.0) bestAlt else hNow.altitudeDeg,
                bestPeakAzDeg = bestAz,
                recommendedInstrument = spec.recommendedInstrument,
                visibility = finalScore,
                trajectory = trajectory,
            )
        }.sortedWith(
            compareByDescending<PlanetInfo> { it.visibility.score }
                .thenByDescending { it.bestPeakAltDeg }
        )
    }

    /**
     * Finds the first crossing of [thresholdDeg] between [startMs] and [endMs] using coarse scanning
     * followed by binary-search refinement to ~4 seconds precision.
     */
    fun findCrossing(
        startMs: Long,
        endMs: Long,
        thresholdDeg: Double,
        rising: Boolean,
        altitudeFn: (Long) -> Double,
    ): Long? {
        if (endMs <= startMs) return null
        val stepMs = 15L * 60_000L
        var prevT = startMs
        var prevVal = altitudeFn(prevT) - thresholdDeg
        var curT = startMs + stepMs
        while (curT <= endMs) {
            val curVal = altitudeFn(curT) - thresholdDeg
            val crossed = if (rising) (prevVal < 0.0 && curVal >= 0.0) else (prevVal > 0.0 && curVal <= 0.0)
            if (crossed) {
                var lo = prevT
                var hi = curT
                var loVal = prevVal
                for (i in 0 until 12) {
                    val mid = (lo + hi) / 2L
                    val midVal = altitudeFn(mid) - thresholdDeg
                    val sameSide = (loVal < 0.0 && midVal < 0.0) || (loVal >= 0.0 && midVal >= 0.0)
                    if (sameSide) {
                        lo = mid
                        loVal = midVal
                    } else {
                        hi = mid
                    }
                }
                return (lo + hi) / 2L
            }
            prevT = curT
            prevVal = curVal
            curT += stepMs
        }
        return null
    }
}
