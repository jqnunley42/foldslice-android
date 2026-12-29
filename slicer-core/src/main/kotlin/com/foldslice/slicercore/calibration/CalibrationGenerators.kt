package com.foldslice.slicercore.calibration

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.model.Vec3
import com.foldslice.slicercore.slice.PlanarSlicer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val MIN_SAFE_NOZZLE_TEMP_C: Int = 170
private const val PA_BAND_HEIGHT_MM: Double = 2.0
private const val PA_BASE_OFFSET_LAYERS: Int = 2
private const val PA_WALL_THICKNESS_MM: Double = 2.4
private const val PA_LEG_LENGTH_MM: Double = 32.0
private const val FLOW_BAND_HEIGHT_MM: Double = 2.0
private const val FLOW_BASE_OFFSET_LAYERS: Int = 2
private const val FLOW_STADIUM_LENGTH_MM: Double = 56.0
private const val FLOW_STADIUM_RADIUS_MM: Double = 10.0
private const val FLOW_WALL_THICKNESS_MM: Double = 2.0
private const val FLOW_STADIUM_ARC_SEGMENTS: Int = 12
private const val TEMP_BAND_HEIGHT_MM: Double = 5.0
private const val TEMP_BASE_WIDTH_MM: Double = 30.0
private const val TEMP_BASE_DEPTH_MM: Double = 14.0
private const val TEMP_DEFAULT_STEP_C: Int = 5
private const val TEMP_MIN_SPEED_CAP_MM_PER_S: Double = 300.0
private const val MIN_TOWER_HEIGHT_MM: Double = 6.0
private const val EAR_CLIP_EPS: Double = 1e-9

enum class CalibrationTestType {
    PRESSURE_ADVANCE,
    VOLUMETRIC_FLOW,
    TEMPERATURE_TOWER,
}

data class CalibrationArtifact(val testType: CalibrationTestType, val name: String, val mesh: Mesh3D, val config: SlicerConfig)

/**
 * Parametric on-device calibration generators emitting watertight closed-manifold test towers
 * paired with clamped per-layer `SlicerConfig` overrides.
 */
object CalibrationGenerators {
    fun pressureAdvanceTower(
        baseConfig: SlicerConfig,
        startK: Double = 0.0,
        endK: Double = 0.08,
        stepK: Double = 0.005,
    ): CalibrationArtifact {
        val safeStart = startK.coerceAtLeast(0.0)
        val safeEnd = endK.coerceAtLeast(safeStart)
        val safeStep = abs(stepK).coerceAtLeast(0.001)
        val bandCount = (((safeEnd - safeStart) / safeStep).roundToInt() + 1).coerceAtLeast(2)
        val totalHeight = (bandCount * PA_BAND_HEIGHT_MM).coerceAtLeast(MIN_TOWER_HEIGHT_MM)

        val lHalf = PA_LEG_LENGTH_MM * 0.5
        val t = PA_WALL_THICKNESS_MM
        val lProfile =
            listOf(
                Vec2(-lHalf, -lHalf),
                Vec2(lHalf, -lHalf),
                Vec2(lHalf, -lHalf + t),
                Vec2(-lHalf + t, -lHalf + t),
                Vec2(-lHalf + t, lHalf),
                Vec2(-lHalf, lHalf),
            )
        val mesh = extrudeSimplePolygonCcw("PA Calibration Tower", lProfile, totalHeight)

        val testConfig =
            baseConfig.copy(
                wallLoops = 2,
                topShellLayers = 0,
                infillDensityPercent = 0,
                layerTempOverridesC = emptyMap(),
                layerMaxVolumetricOverridesMm3PerS = emptyMap(),
            )
        val schedule = PlanarSlicer.buildLayerSchedule(totalHeight, testConfig)
        val paOverrides = linkedMapOf<Int, Double>()
        for (spec in schedule) {
            if (spec.index < PA_BASE_OFFSET_LAYERS) {
                paOverrides[spec.index] = safeStart
            } else {
                val bandIdx = ((spec.zTopMm / PA_BAND_HEIGHT_MM).toInt()).coerceIn(0, bandCount - 1)
                val kVal = (safeStart + bandIdx * safeStep).coerceAtMost(safeEnd)
                paOverrides[spec.index] = kVal
            }
        }
        return CalibrationArtifact(
            testType = CalibrationTestType.PRESSURE_ADVANCE,
            name = "Pressure Advance Tower",
            mesh = mesh,
            config = testConfig.copy(layerPaOverridesK = paOverrides, pressureAdvanceK = safeStart),
        )
    }

    fun volumetricFlowTower(
        baseConfig: SlicerConfig,
        startFlowMm3PerS: Double = 5.0,
        endFlowMm3PerS: Double = 30.0,
        stepMm3PerS: Double = 2.5,
    ): CalibrationArtifact {
        val safeStart = startFlowMm3PerS.coerceAtLeast(1.0)
        val safeEnd = endFlowMm3PerS.coerceAtLeast(safeStart)
        val safeStep = abs(stepMm3PerS).coerceAtLeast(0.5)
        val bandCount = (((safeEnd - safeStart) / safeStep).roundToInt() + 1).coerceAtLeast(2)
        val totalHeight = (bandCount * FLOW_BAND_HEIGHT_MM).coerceAtLeast(MIN_TOWER_HEIGHT_MM)

        val outerRing = buildStadiumPolygon(FLOW_STADIUM_LENGTH_MM, FLOW_STADIUM_RADIUS_MM, FLOW_STADIUM_ARC_SEGMENTS)
        val innerRing =
            buildStadiumPolygon(
                totalLengthMm = FLOW_STADIUM_LENGTH_MM - 2.0 * FLOW_WALL_THICKNESS_MM,
                radiusMm = (FLOW_STADIUM_RADIUS_MM - FLOW_WALL_THICKNESS_MM).coerceAtLeast(2.0),
                arcSegments = FLOW_STADIUM_ARC_SEGMENTS,
            )
        val mesh = extrudeAnnularRings("Volumetric Flow Tower", outerRing, innerRing, totalHeight)

        val testConfig =
            baseConfig.copy(
                wallLoops = 2,
                topShellLayers = 0,
                infillDensityPercent = 0,
                maxVolumetricFlowMm3PerS = maxOf(baseConfig.maxVolumetricFlowMm3PerS, safeEnd),
                outerWallSpeedMmPerS = maxOf(baseConfig.outerWallSpeedMmPerS, TEMP_MIN_SPEED_CAP_MM_PER_S),
                innerWallSpeedMmPerS = maxOf(baseConfig.innerWallSpeedMmPerS, TEMP_MIN_SPEED_CAP_MM_PER_S),
                layerTempOverridesC = emptyMap(),
                layerPaOverridesK = emptyMap(),
            )
        val schedule = PlanarSlicer.buildLayerSchedule(totalHeight, testConfig)
        val flowOverrides = linkedMapOf<Int, Double>()
        for (spec in schedule) {
            if (spec.index < FLOW_BASE_OFFSET_LAYERS) {
                flowOverrides[spec.index] = safeStart
            } else {
                val bandIdx = ((spec.zTopMm / FLOW_BAND_HEIGHT_MM).toInt()).coerceIn(0, bandCount - 1)
                val flow = (safeStart + bandIdx * safeStep).coerceAtMost(safeEnd)
                flowOverrides[spec.index] = flow
            }
        }
        return CalibrationArtifact(
            testType = CalibrationTestType.VOLUMETRIC_FLOW,
            name = "Volumetric Flow Tower",
            mesh = mesh,
            config = testConfig.copy(layerMaxVolumetricOverridesMm3PerS = flowOverrides),
        )
    }

    fun temperatureTower(baseConfig: SlicerConfig, startTempC: Int, endTempC: Int, stepC: Int = TEMP_DEFAULT_STEP_C): CalibrationArtifact {
        val printer = baseConfig.resolvedPrinter()
        val minAllowed = MIN_SAFE_NOZZLE_TEMP_C.coerceAtMost(printer.maxNozzleTempC)
        val maxAllowed = printer.maxNozzleTempC
        val clampedStart = startTempC.coerceIn(minAllowed, maxAllowed)
        val clampedEnd = endTempC.coerceIn(minAllowed, maxAllowed)
        val safeStep = abs(stepC).coerceAtLeast(1)

        val bandTemps = buildTempBandSequence(clampedStart, clampedEnd, safeStep, minAllowed, maxAllowed)
        val bandCount = bandTemps.size
        val totalHeight = (bandCount * TEMP_BAND_HEIGHT_MM).coerceAtLeast(MIN_TOWER_HEIGHT_MM)
        val mesh = buildSteppedTemperatureTowerMesh(bandCount)

        val testConfig =
            baseConfig.copy(
                nozzleTempFirstLayerC = bandTemps.first(),
                nozzleTempOtherLayersC = bandTemps.first(),
                layerPaOverridesK = emptyMap(),
                layerMaxVolumetricOverridesMm3PerS = emptyMap(),
            )
        val schedule = PlanarSlicer.buildLayerSchedule(totalHeight, testConfig)
        val tempOverrides = linkedMapOf<Int, Int>()
        for (spec in schedule) {
            val bandIdx = (spec.zPlaneMm / TEMP_BAND_HEIGHT_MM).toInt().coerceIn(0, bandCount - 1)
            tempOverrides[spec.index] = bandTemps[bandIdx].coerceIn(minAllowed, maxAllowed)
        }
        return CalibrationArtifact(
            testType = CalibrationTestType.TEMPERATURE_TOWER,
            name = "Temperature Tower (${bandTemps.first()}-${bandTemps.last()} C)",
            mesh = mesh,
            config = testConfig.copy(layerTempOverridesC = tempOverrides),
        )
    }

    private fun buildTempBandSequence(startTempC: Int, endTempC: Int, stepC: Int, minAllowed: Int, maxAllowed: Int): List<Int> {
        val temps = mutableListOf<Int>()
        if (startTempC == endTempC) {
            temps += startTempC.coerceIn(minAllowed, maxAllowed)
            return temps
        }
        val dir = if (endTempC > startTempC) 1 else -1
        var cur = startTempC
        while (if (dir > 0) cur <= endTempC else cur >= endTempC) {
            temps += cur.coerceIn(minAllowed, maxAllowed)
            cur += dir * stepC
        }
        val finalClamped = endTempC.coerceIn(minAllowed, maxAllowed)
        if (temps.last() != finalClamped) {
            temps += finalClamped
        }
        return temps
    }

    private fun buildSteppedTemperatureTowerMesh(bandCount: Int): Mesh3D {
        val halfW = TEMP_BASE_WIDTH_MM * 0.5
        val halfD = TEMP_BASE_DEPTH_MM * 0.5
        val triangles = mutableListOf<Triangle>()
        val insetMm = 1.2
        val bandH = TEMP_BAND_HEIGHT_MM

        fun ringAt(inset: Double, z: Double): Array<Vec3> {
            val w = halfW - inset
            val d = halfD - inset
            return arrayOf(
                Vec3(-w, -d, z),
                Vec3(w, -d, z),
                Vec3(w, d, z),
                Vec3(-w, d, z),
            )
        }

        fun connectRings(lower: Array<Vec3>, upper: Array<Vec3>) {
            for (k in 0 until 4) {
                val next = (k + 1) % 4
                triangles += Triangle(lower[k], lower[next], upper[next])
                triangles += Triangle(lower[k], upper[next], upper[k])
            }
        }

        val baseRing = ringAt(inset = 0.0, z = 0.0)
        // Bottom cap (normal -Z)
        triangles += Triangle(baseRing[0], baseRing[3], baseRing[2])
        triangles += Triangle(baseRing[0], baseRing[2], baseRing[1])

        var prevTop = baseRing
        for (i in 0 until bandCount) {
            val inset = if (i % 2 == 1) insetMm else 0.0
            val z0 = i * bandH
            val z1 = (i + 1) * bandH
            val bot = ringAt(inset, z0)
            val top = ringAt(inset, z1)
            if (i > 0) {
                // Non-degenerate sloped/stepped transition ring keeps every edge shared exactly twice.
                connectRings(prevTop, bot)
            }
            connectRings(bot, top)
            prevTop = top
        }

        // Top cap (normal +Z)
        triangles += Triangle(prevTop[0], prevTop[1], prevTop[2])
        triangles += Triangle(prevTop[0], prevTop[2], prevTop[3])
        return Mesh3D(name = "Temperature Tower", triangles = triangles)
    }

    private fun buildStadiumPolygon(totalLengthMm: Double, radiusMm: Double, arcSegments: Int): List<Vec2> {
        val halfStraight = ((totalLengthMm - 2.0 * radiusMm) * 0.5).coerceAtLeast(1.0)
        val pts = mutableListOf<Vec2>()
        // Right semicircle: -PI/2 .. +PI/2
        for (i in 0..arcSegments) {
            val ang = -PI * 0.5 + PI * (i.toDouble() / arcSegments.toDouble())
            pts += Vec2(halfStraight + radiusMm * cos(ang), radiusMm * sin(ang))
        }
        // Left semicircle: +PI/2 .. +3*PI/2
        for (i in 0..arcSegments) {
            val ang = PI * 0.5 + PI * (i.toDouble() / arcSegments.toDouble())
            pts += Vec2(-halfStraight + radiusMm * cos(ang), radiusMm * sin(ang))
        }
        return pts
    }

    /**
     * Extrudes a CCW L-shaped polygon (convex decomposition into two rectangles sharing no T-junctions)
     * into a strictly watertight closed manifold resting on `Z = [0..heightMm]`.
     */
    private fun extrudeSimplePolygonCcw(name: String, profile: List<Vec2>, heightMm: Double): Mesh3D {
        // Specialized exact cap triangulation for the 6-vertex L-shape (split into 3 non-overlapping quads/tris with shared edges)
        val n = profile.size
        val bot = profile.map { Vec3(it.x, it.y, 0.0) }
        val top = profile.map { Vec3(it.x, it.y, heightMm) }
        val triangles = mutableListOf<Triangle>()

        for (i in 0 until n) {
            val next = (i + 1) % n
            triangles += Triangle(bot[i], bot[next], top[next])
            triangles += Triangle(bot[i], top[next], top[i])
        }

        // Ear-clipping triangulation guarantees zero T-junctions and exact manifold edge pairing
        val capIndices = earClipCcw(profile)
        for (i in capIndices.indices step 3) {
            val a = capIndices[i]
            val b = capIndices[i + 1]
            val c = capIndices[i + 2]
            triangles += Triangle(top[a], top[b], top[c])
            triangles += Triangle(bot[a], bot[c], bot[b])
        }
        return Mesh3D(name = name, triangles = triangles)
    }

    private fun extrudeAnnularRings(name: String, outerCcw: List<Vec2>, innerCcw: List<Vec2>, heightMm: Double): Mesh3D {
        require(outerCcw.size == innerCcw.size && outerCcw.size >= 3)
        val n = outerCcw.size
        val oBot = outerCcw.map { Vec3(it.x, it.y, 0.0) }
        val oTop = outerCcw.map { Vec3(it.x, it.y, heightMm) }
        val iBot = innerCcw.map { Vec3(it.x, it.y, 0.0) }
        val iTop = innerCcw.map { Vec3(it.x, it.y, heightMm) }
        val triangles = ArrayList<Triangle>(n * 8)

        for (i in 0 until n) {
            val next = (i + 1) % n
            triangles += Triangle(oBot[i], oBot[next], oTop[next])
            triangles += Triangle(oBot[i], oTop[next], oTop[i])
            triangles += Triangle(oTop[i], oTop[next], iTop[next])
            triangles += Triangle(oTop[i], iTop[next], iTop[i])
            triangles += Triangle(iTop[i], iTop[next], iBot[next])
            triangles += Triangle(iTop[i], iBot[next], iBot[i])
            triangles += Triangle(oBot[next], oBot[i], iBot[i])
            triangles += Triangle(oBot[next], iBot[i], iBot[next])
        }
        return Mesh3D(name = name, triangles = triangles)
    }

    private fun earClipCcw(poly: List<Vec2>): IntArray {
        val remaining = poly.indices.toMutableList()
        val out = mutableListOf<Int>()
        var guard = poly.size * poly.size
        var keepRunning = true
        while (keepRunning && remaining.size > 3 && guard > 0) {
            guard -= 1
            val earIdx = findEarIndex(remaining, poly)
            if (earIdx < 0) {
                keepRunning = false
            } else {
                val iPrev = remaining[(earIdx + remaining.size - 1) % remaining.size]
                val iCurr = remaining[earIdx]
                val iNext = remaining[(earIdx + 1) % remaining.size]
                out += iPrev
                out += iCurr
                out += iNext
                remaining.removeAt(earIdx)
            }
        }
        if (remaining.size == 3) {
            out += remaining[0]
            out += remaining[1]
            out += remaining[2]
        }
        return out.toIntArray()
    }

    private fun findEarIndex(remaining: List<Int>, poly: List<Vec2>): Int {
        for (k in remaining.indices) {
            val iPrev = remaining[(k + remaining.size - 1) % remaining.size]
            val iCurr = remaining[k]
            val iNext = remaining[(k + 1) % remaining.size]
            val a = poly[iPrev]
            val b = poly[iCurr]
            val c = poly[iNext]
            val isConvex = (b - a).cross(c - a) > EAR_CLIP_EPS
            if (isConvex && isEmptyEarTriangle(remaining, poly, iPrev, iCurr, iNext)) {
                return k
            }
        }
        return -1
    }

    private fun isEmptyEarTriangle(remaining: List<Int>, poly: List<Vec2>, iPrev: Int, iCurr: Int, iNext: Int): Boolean {
        val a = poly[iPrev]
        val b = poly[iCurr]
        val c = poly[iNext]
        return remaining.none { idx ->
            val isOtherVertex = idx != iPrev && idx != iCurr && idx != iNext
            isOtherVertex && pointInTriangle(poly[idx], a, b, c)
        }
    }

    private fun pointInTriangle(p: Vec2, a: Vec2, b: Vec2, c: Vec2): Boolean {
        val c1 = (b - a).cross(p - a)
        val c2 = (c - b).cross(p - b)
        val c3 = (a - c).cross(p - c)
        return c1 >= -EAR_CLIP_EPS && c2 >= -EAR_CLIP_EPS && c3 >= -EAR_CLIP_EPS
    }
}
