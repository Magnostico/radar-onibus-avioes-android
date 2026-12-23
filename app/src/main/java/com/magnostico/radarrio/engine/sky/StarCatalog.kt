package com.magnostico.radarrio.engine.sky

import com.magnostico.radarrio.data.DroneDetection
import com.magnostico.radarrio.data.FlightItem
import com.magnostico.radarrio.engine.GeoMath
import kotlin.math.*

/**
 * Curated embedded catalog of bright navigation stars and classic constellations
 * covering both Southern and Northern hemispheres for the real-time "Aponte o Celular" sky finder,
 * unified with Moon, Planets, Satellites/ISS, ADS-B Airplanes, and Remote ID Drones.
 */
object StarCatalog {

    data class StarSpec(
        val id: String,
        val namePt: String,
        val constellation: String,
        val raHours: Double,   // J2000 Right Ascension (0..24 h)
        val decDeg: Double,    // J2000 Declination (-90..+90 deg)
        val mag: Double,       // Visual magnitude
        val colorHex: Long,    // Approximate spectral tint (ARGB)
    )

    data class ConstellationSpec(
        val code: String,
        val namePt: String,
        val edges: List<Pair<String, String>>,
    )

    enum class SkyPointKind {
        MOON, PLANET, SATELLITE, AIRCRAFT, DRONE, STAR, CONSTELLATION, SUN,
    }

    data class SkyPointTarget(
        val id: String,
        val label: String,
        val subtitle: String,
        val kind: SkyPointKind,
        val azimuthDeg: Double,
        val altitudeDeg: Double,
        val mag: Double?,
        val colorHex: Long,
        val compactTag: String = "",
    )

    data class SkyConstellationLine(
        val constellationName: String,
        val az1: Double,
        val alt1: Double,
        val az2: Double,
        val alt2: Double,
    )

    data class SkyDomeState(
        val targets: List<SkyPointTarget>,
        val constellationLines: List<SkyConstellationLine>,
    )

    // Spectral tints
    private const val BLUE_WHITE = 0xFFBAE6FDL
    private const val PURE_WHITE = 0xFFF8FAFC
    private const val WARM_YELLOW = 0xFFFEF08AL
    private const val ORANGE_RED = 0xFFFB923CL

    val STARS: List<StarSpec> = listOf(
        // Cruzeiro do Sul (Crux)
        StarSpec("acrux", "Acrux", "CRU", 12.443, -63.099, 0.76, BLUE_WHITE),
        StarSpec("mimosa", "Mimosa", "CRU", 12.795, -59.689, 1.25, BLUE_WHITE),
        StarSpec("gacrux", "Gacrux", "CRU", 12.519, -57.113, 1.64, ORANGE_RED),
        StarSpec("imai", "Imai", "CRU", 12.252, -58.749, 2.79, BLUE_WHITE),

        // Centauro
        StarSpec("rigil_kent", "Alfa Centauri", "CEN", 14.660, -60.834, -0.27, WARM_YELLOW),
        StarSpec("hadar", "Hadar", "CEN", 14.064, -60.373, 0.61, BLUE_WHITE),
        StarSpec("menkent", "Menkent", "CEN", 14.111, -36.370, 2.06, ORANGE_RED),

        // Cão Maior
        StarSpec("sirius", "Sirius", "CMA", 6.752, -16.716, -1.46, BLUE_WHITE),
        StarSpec("adhara", "Adhara", "CMA", 6.977, -28.972, 1.50, BLUE_WHITE),
        StarSpec("wezen", "Wezen", "CMA", 7.140, -26.393, 1.83, WARM_YELLOW),
        StarSpec("mirzam", "Mirzam", "CMA", 6.378, -17.956, 1.98, BLUE_WHITE),
        StarSpec("aludra", "Aludra", "CMA", 7.402, -29.303, 2.45, BLUE_WHITE),

        // Órion (incluindo Três Marias)
        StarSpec("betelgeuse", "Betelgeuse", "ORI", 5.919, 7.407, 0.45, ORANGE_RED),
        StarSpec("rigel", "Rigel", "ORI", 5.242, -8.202, 0.13, BLUE_WHITE),
        StarSpec("bellatrix", "Bellatrix", "ORI", 5.419, 6.350, 1.64, BLUE_WHITE),
        StarSpec("alnilam", "Alnilam", "ORI", 5.604, -1.202, 1.69, BLUE_WHITE),
        StarSpec("alnitak", "Alnitak", "ORI", 5.679, -1.943, 1.77, BLUE_WHITE),
        StarSpec("mintaka", "Mintaka", "ORI", 5.533, -0.299, 2.23, BLUE_WHITE),
        StarSpec("saiph", "Saiph", "ORI", 5.796, -9.670, 2.09, BLUE_WHITE),

        // Escorpião
        StarSpec("antares", "Antares", "SCO", 16.490, -26.432, 0.96, ORANGE_RED),
        StarSpec("shaula", "Shaula", "SCO", 17.560, -37.104, 1.62, BLUE_WHITE),
        StarSpec("sargas", "Sargas", "SCO", 17.622, -42.998, 1.86, WARM_YELLOW),
        StarSpec("dschubba", "Dschubba", "SCO", 16.006, -22.622, 2.29, BLUE_WHITE),
        StarSpec("acrab", "Acrab", "SCO", 16.091, -19.805, 2.62, BLUE_WHITE),
        StarSpec("larawag", "Larawag", "SCO", 16.836, -34.293, 2.29, ORANGE_RED),

        // Touro
        StarSpec("aldebaran", "Aldebaran", "TAU", 4.599, 16.509, 0.86, ORANGE_RED),
        StarSpec("elnath", "Elnath", "TAU", 5.438, 28.608, 1.65, BLUE_WHITE),
        StarSpec("alcyone", "Plêiades", "TAU", 3.791, 24.105, 2.87, BLUE_WHITE),
        StarSpec("tianguan", "Zeta Tauri", "TAU", 5.627, 21.143, 3.00, BLUE_WHITE),

        // Gêmeos
        StarSpec("pollux", "Pollux", "GEM", 7.755, 28.026, 1.14, ORANGE_RED),
        StarSpec("castor", "Castor", "GEM", 7.577, 31.888, 1.58, PURE_WHITE),
        StarSpec("alhena", "Alhena", "GEM", 6.629, 16.399, 1.93, PURE_WHITE),
        StarSpec("tejat", "Tejat", "GEM", 6.383, 22.514, 2.87, ORANGE_RED),

        // Leão
        StarSpec("regulus", "Regulus", "LEO", 10.139, 11.967, 1.36, BLUE_WHITE),
        StarSpec("denebola", "Denebola", "LEO", 11.818, 14.572, 2.14, PURE_WHITE),
        StarSpec("algieba", "Algieba", "LEO", 10.333, 19.842, 2.08, ORANGE_RED),
        StarSpec("zosma", "Zosma", "LEO", 11.235, 20.524, 2.56, PURE_WHITE),

        // Carina & outras estrelas de 1ª grandeza
        StarSpec("canopus", "Canopus", "CAR", 6.399, -52.696, -0.74, PURE_WHITE),
        StarSpec("achernar", "Achernar", "ERI", 1.629, -57.237, 0.46, BLUE_WHITE),
        StarSpec("procyon", "Procyon", "CMI", 7.655, 5.225, 0.34, WARM_YELLOW),
        StarSpec("arcturus", "Arcturus", "BOO", 14.261, 19.182, -0.05, ORANGE_RED),
        StarSpec("vega", "Vega", "LYR", 18.616, 38.784, 0.03, BLUE_WHITE),
        StarSpec("capella", "Capella", "AUR", 5.278, 45.998, 0.08, WARM_YELLOW),
        StarSpec("altair", "Altair", "AQL", 19.846, 8.868, 0.76, PURE_WHITE),
        StarSpec("spica", "Spica", "VIR", 13.420, -11.161, 0.97, BLUE_WHITE),
        StarSpec("fomalhaut", "Fomalhaut", "PSA", 22.961, -29.622, 1.16, PURE_WHITE),
        StarSpec("deneb", "Deneb", "CYG", 20.690, 45.280, 1.25, BLUE_WHITE),
        StarSpec("polaris", "Polaris", "UMI", 2.530, 89.264, 1.98, WARM_YELLOW),

        // Ursa Maior (Big Dipper)
        StarSpec("dubhe", "Dubhe", "UMA", 11.062, 61.751, 1.79, ORANGE_RED),
        StarSpec("merak", "Merak", "UMA", 11.031, 56.382, 2.37, PURE_WHITE),
        StarSpec("phecda", "Phecda", "UMA", 11.897, 53.695, 2.44, PURE_WHITE),
        StarSpec("alioth", "Alioth", "UMA", 12.900, 55.960, 1.77, PURE_WHITE),
        StarSpec("alkaid", "Alkaid", "UMA", 13.792, 49.313, 1.86, BLUE_WHITE),

        // Cassiopeia
        StarSpec("schedar", "Schedar", "CAS", 0.675, 56.537, 2.24, ORANGE_RED),
        StarSpec("caph", "Caph", "CAS", 0.153, 59.150, 2.28, WARM_YELLOW),
        StarSpec("gamma_cas", "Gamma Cas", "CAS", 0.945, 60.717, 2.15, BLUE_WHITE),
        StarSpec("ruchbah", "Ruchbah", "CAS", 1.430, 60.235, 2.68, PURE_WHITE),
    )

    val CONSTELLATIONS: List<ConstellationSpec> = listOf(
        ConstellationSpec(
            "CRU", "Cruzeiro do Sul",
            listOf("acrux" to "gacrux", "mimosa" to "imai"),
        ),
        ConstellationSpec(
            "CEN", "Centauro",
            listOf("rigil_kent" to "hadar", "hadar" to "menkent"),
        ),
        ConstellationSpec(
            "ORI", "Órion",
            listOf(
                "betelgeuse" to "bellatrix",
                "betelgeuse" to "alnitak",
                "bellatrix" to "mintaka",
                "mintaka" to "alnilam",
                "alnilam" to "alnitak",
                "mintaka" to "rigel",
                "alnitak" to "saiph",
                "rigel" to "saiph",
            ),
        ),
        ConstellationSpec(
            "CMA", "Cão Maior",
            listOf("sirius" to "mirzam", "sirius" to "wezen", "wezen" to "adhara", "wezen" to "aludra"),
        ),
        ConstellationSpec(
            "SCO", "Escorpião",
            listOf(
                "acrab" to "dschubba",
                "dschubba" to "antares",
                "antares" to "larawag",
                "larawag" to "sargas",
                "sargas" to "shaula",
            ),
        ),
        ConstellationSpec(
            "TAU", "Touro",
            listOf("alcyone" to "aldebaran", "aldebaran" to "elnath", "aldebaran" to "tianguan"),
        ),
        ConstellationSpec(
            "GEM", "Gêmeos",
            listOf("castor" to "pollux", "castor" to "tejat", "pollux" to "alhena"),
        ),
        ConstellationSpec(
            "LEO", "Leão",
            listOf("regulus" to "algieba", "algieba" to "zosma", "zosma" to "denebola", "regulus" to "denebola"),
        ),
        ConstellationSpec(
            "UMA", "Ursa Maior",
            listOf("dubhe" to "merak", "merak" to "phecda", "phecda" to "alioth", "alioth" to "alkaid"),
        ),
        ConstellationSpec(
            "CAS", "Cassiopeia",
            listOf("caph" to "schedar", "schedar" to "gamma_cas", "gamma_cas" to "ruchbah"),
        ),
    )

    fun computeSkyDome(
        epochMs: Long,
        latDeg: Double,
        lonDeg: Double,
        satellites: List<Sgp4Propagator.TleRecord> = emptyList(),
        flights: List<FlightItem> = emptyList(),
        drones: List<DroneDetection> = emptyList(),
    ): SkyDomeState {
        val jd = SkyEphemeris.epochMsToJd(epochMs)
        val targets = mutableListOf<SkyPointTarget>()

        // 1) Sun
        val sunH = SkyEphemeris.sunHorizontal(epochMs, latDeg, lonDeg)
        targets.add(
            SkyPointTarget(
                id = "sun",
                label = "☀ Sol",
                subtitle = "Estrela (nunca olhe diretamente com binóculo/telescópio)",
                kind = SkyPointKind.SUN,
                azimuthDeg = sunH.azimuthDeg,
                altitudeDeg = sunH.altitudeDeg,
                mag = -26.7,
                colorHex = 0xFFFACC15L,
            )
        )

        // 2) Moon
        val (mEph, mHor) = SkyEphemeris.moonHorizontal(epochMs, latDeg, lonDeg)
        targets.add(
            SkyPointTarget(
                id = "moon",
                label = "🌙 Lua (${mEph.illuminationPct}%)",
                subtitle = "${mEph.phaseNamePt} • ${"%,.0f".format(mEph.distanceKm)} km",
                kind = SkyPointKind.MOON,
                azimuthDeg = mHor.azimuthDeg,
                altitudeDeg = mHor.altitudeDeg,
                mag = -12.0,
                colorHex = 0xFFFDE68AL,
            )
        )

        // 3) Planets
        for (spec in SkyEphemeris.PLANETS) {
            val inst = SkyEphemeris.planetPosition(spec, jd)
            val h = SkyEphemeris.equatorialToHorizontal(inst.raDeg, inst.decDeg, jd, latDeg, lonDeg)
            val color = when (spec.id) {
                "mars" -> 0xFFF97316L
                "venus" -> 0xFFFEF9C3L
                "jupiter" -> 0xFFFDE047L
                "saturn" -> 0xFFF59E0BL
                "uranus" -> 0xFF38BDF8L
                "neptune" -> 0xFF60A5FAL
                else -> 0xFFE2E8F0L
            }
            targets.add(
                SkyPointTarget(
                    id = "planet_${spec.id}",
                    label = "${spec.symbol} ${spec.namePt}",
                    subtitle = "Planeta • mag ${"%.1f".format(inst.magnitude)} • ${spec.recommendedInstrument.label}",
                    kind = SkyPointKind.PLANET,
                    azimuthDeg = h.azimuthDeg,
                    altitudeDeg = h.altitudeDeg,
                    mag = inst.magnitude,
                    colorHex = color,
                )
            )
        }

        // 4) Live satellites (Cyan/Sky-Blue diamond — distinct from Emerald Drones & Magenta Airplanes)
        for (sat in satellites) {
            val pos = Sgp4Propagator.observeAt(sat, epochMs, latDeg, lonDeg) ?: continue
            val isPriority = sat.category in setOf("ISS", "TIANGONG", "HUBBLE")
            if (pos.elevationDeg >= 2.0 || isPriority) {
                targets.add(
                    SkyPointTarget(
                        id = "sat_${sat.noradId}",
                        label = "🛰 ${sat.displayName}",
                        subtitle = if (pos.sunlit) "Satélite iluminado • ${pos.altitudeKm.roundToInt()} km alt"
                        else "Satélite na sombra • ${pos.altitudeKm.roundToInt()} km alt",
                        kind = SkyPointKind.SATELLITE,
                        azimuthDeg = pos.azimuthDeg,
                        altitudeDeg = pos.elevationDeg,
                        mag = pos.estimatedMag,
                        colorHex = if (pos.sunlit) 0xFF38BDF8L else 0xFF94A3B8L,
                        compactTag = sat.name.take(10),
                    )
                )
            }
        }

        // 4.5) Live ADS-B Airplanes (Magenta jet silhouette — up to 15 closest above horizon within 60 km)
        flights
            .filter { it.distM <= 60_000.0 && it.elevDeg >= 1 }
            .sortedBy { it.distM }
            .take(15)
            .forEach { fl ->
                val az = GeoMath.calcBearing(latDeg, lonDeg, fl.lat, fl.lon)
                val distStr = GeoMath.formatDist(fl.distM)
                val altStr = if (fl.altM >= 1000) "${"%.1f".format(fl.altM / 1000.0)} km" else "${fl.altM} m"
                targets.add(
                    SkyPointTarget(
                        id = "flight_${fl.icao24}",
                        label = "✈ ${fl.callsign}",
                        subtitle = "Avião • $distStr • alt $altStr • ${fl.modelo.ifBlank { fl.airline }}",
                        kind = SkyPointKind.AIRCRAFT,
                        azimuthDeg = az,
                        altitudeDeg = fl.elevDeg.toDouble(),
                        mag = null,
                        colorHex = if (fl.emAlerta) 0xFFEF4444L else 0xFFE879F9L,
                        compactTag = "${fl.callsign} · $distStr · $altStr",
                    )
                )
            }

        // 4.6) Live OpenDroneID Drones (Emerald quadcopter icon — distinct from Airplanes & Satellites!)
        drones.forEach { drone ->
            val dLat = drone.lat ?: return@forEach
            val dLon = drone.lon ?: return@forEach
            val az = drone.bearingDeg ?: GeoMath.calcBearing(latDeg, lonDeg, dLat, dLon)
            val altDeg = drone.elevDeg?.toDouble() ?: 5.0
            val distStr = drone.distM?.let { GeoMath.formatDist(it) } ?: "--"
            val altStr = drone.displayAltitudeM?.let { "alt ${it} m" } ?: "alt --"
            val spdStr = drone.speedMs?.let { " · ${"%.0f".format(it)} m/s" } ?: ""
            targets.add(
                SkyPointTarget(
                    id = "drone_${drone.id}",
                    label = "🛸 ${drone.displayLabel}",
                    subtitle = "Drone • $distStr • $altStr$spdStr" + if (drone.signalLost) " (sinal perdido)" else "",
                    kind = SkyPointKind.DRONE,
                    azimuthDeg = az,
                    altitudeDeg = altDeg,
                    mag = null,
                    colorHex = if (drone.signalLost) 0xFF94A3B8L else 0xFF10B981L,
                    compactTag = "Drone · $distStr · $altStr",
                )
            )
        }

        // 5) Bright stars
        val starHorizById = HashMap<String, SkyEphemeris.HorizontalPos>(STARS.size)
        for (star in STARS) {
            val h = SkyEphemeris.equatorialToHorizontal(star.raHours * 15.0, star.decDeg, jd, latDeg, lonDeg)
            starHorizById[star.id] = h
            targets.add(
                SkyPointTarget(
                    id = "star_${star.id}",
                    label = "★ ${star.namePt}",
                    subtitle = "Estrela (${star.constellation}) • mag ${"%.1f".format(star.mag)}",
                    kind = SkyPointKind.STAR,
                    azimuthDeg = h.azimuthDeg,
                    altitudeDeg = h.altitudeDeg,
                    mag = star.mag,
                    colorHex = star.colorHex,
                )
            )
        }

        // 6) Constellation stick lines & centroids
        val lines = mutableListOf<SkyConstellationLine>()
        for (c in CONSTELLATIONS) {
            var sumX = 0.0
            var sumY = 0.0
            var sumZ = 0.0
            var count = 0
            val seen = HashSet<String>()

            for ((a, b) in c.edges) {
                val ha = starHorizById[a] ?: continue
                val hb = starHorizById[b] ?: continue
                if (ha.altitudeDeg > -10.0 || hb.altitudeDeg > -10.0) {
                    lines.add(SkyConstellationLine(c.namePt, ha.azimuthDeg, ha.altitudeDeg, hb.azimuthDeg, hb.altitudeDeg))
                }
                for (sid in listOf(a, b)) {
                    if (seen.add(sid)) {
                        val hh = starHorizById[sid] ?: continue
                        val altR = Math.toRadians(hh.altitudeDeg)
                        val azR = Math.toRadians(hh.azimuthDeg)
                        sumX += cos(altR) * sin(azR)
                        sumY += cos(altR) * cos(azR)
                        sumZ += sin(altR)
                        count++
                    }
                }
            }
            if (count > 0) {
                val norm = sqrt(sumX * sumX + sumY * sumY + sumZ * sumZ).coerceAtLeast(1e-6)
                val centAlt = Math.toDegrees(asin((sumZ / norm).coerceIn(-1.0, 1.0)))
                val centAz = SkyEphemeris.norm360(Math.toDegrees(atan2(sumX, sumY)))
                targets.add(
                    SkyPointTarget(
                        id = "const_${c.code}",
                        label = "✦ ${c.namePt}",
                        subtitle = "Constelação • ${GeoMath.compassDir(centAz).second}",
                        kind = SkyPointKind.CONSTELLATION,
                        azimuthDeg = centAz,
                        altitudeDeg = centAlt,
                        mag = null,
                        colorHex = 0xFFC084FCL,
                    )
                )
            }
        }

        return SkyDomeState(targets = targets, constellationLines = lines)
    }

    data class GuidanceDelta(
        val deltaAzDeg: Double,   // positive = turn right (clockwise), negative = turn left
        val deltaAltDeg: Double,  // positive = tilt up, negative = tilt down
        val angularDistDeg: Double,
        val screenAngleRad: Double,
        val onTarget: Boolean,
        val instructionPt: String,
    )

    /**
     * Computes shortest compass turn & elevation tilt from current pointing [(lookAz, lookAlt)]
     * to a target [(targetAz, targetAlt)], properly wrapping around 0°/360° North.
     */
    fun computeGuidance(
        lookAzDeg: Double,
        lookAltDeg: Double,
        targetAzDeg: Double,
        targetAltDeg: Double,
    ): GuidanceDelta {
        val dAz = ((targetAzDeg - lookAzDeg + 540.0) % 360.0) - 180.0
        val dAlt = targetAltDeg - lookAltDeg
        val sep = SkyEphemeris.angularSeparationDeg(lookAltDeg, lookAzDeg, targetAltDeg, targetAzDeg)
        val onTarget = sep <= 6.5 && targetAltDeg >= 0.0

        // Screen direction angle: +X right = +dAz, +Y down = -dAlt
        val horizScale = cos(Math.toRadians(lookAltDeg.coerceIn(-75.0, 75.0))).coerceAtLeast(0.25)
        val screenAngle = atan2(-dAlt, dAz * horizScale)

        val instr = when {
            targetAltDeg < 0.0 -> "Abaixo do horizonte (${targetAltDeg.roundToInt()}°) — aguarde nascer"
            onTarget -> "🎯 Alvo na mira!"
            else -> buildList {
                val absAz = abs(dAz).roundToInt()
                val absAlt = abs(dAlt).roundToInt()
                if (absAz >= 5) {
                    add(if (dAz > 0) "→ Vire ${absAz}° à direita" else "← Vire ${absAz}° à esquerda")
                }
                if (absAlt >= 4) {
                    add(if (dAlt > 0) "↑ Suba ${absAlt}°" else "↓ Desça ${absAlt}°")
                }
            }.ifEmpty { listOf("Ajuste fino (${sep.roundToInt()}°)") }.joinToString(" • ")
        }

        return GuidanceDelta(
            deltaAzDeg = dAz,
            deltaAltDeg = dAlt,
            angularDistDeg = sep,
            screenAngleRad = screenAngle,
            onTarget = onTarget,
            instructionPt = instr,
        )
    }
}
