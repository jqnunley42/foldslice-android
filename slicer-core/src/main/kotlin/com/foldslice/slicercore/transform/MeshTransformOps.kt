package com.foldslice.slicercore.transform

import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

private const val DEG_TO_RAD: Double = PI / 180.0
private const val RAD_TO_DEG: Double = 180.0 / PI
private const val NORMAL_EPS: Double = 1e-9
private const val GIMBAL_SIN_THRESHOLD: Double = 1.0 - 1e-7
private const val ALIGN_DOT_EPS: Double = 1e-12
private const val SUPPORT_PLANE_TOLERANCE_MM: Double = 0.05
private const val NORMAL_QUANT_SCALE: Double = 200.0
private const val PLANE_OFFSET_QUANT_SCALE: Double = 10.0
private const val MATRIX_3X3_SIZE: Int = 9
private const val MAT_R20: Int = 6
private const val MAT_R21: Int = 7
private const val MAT_R22: Int = 8
private const val FULL_CIRCLE_DEG: Double = 360.0
private const val HALF_CIRCLE_DEG: Double = 180.0
private const val OPPOSITE_AXIS_DOT_LIMIT: Double = 0.9

enum class RotationAxis {
    X,
    Y,
    Z,
}

object MeshTransformOps {
    private val DOWN_NORMAL: Vec3 = Vec3(0.0, 0.0, -1.0)

    fun translate(obj: PlateObject, dx: Double, dy: Double, dz: Double): PlateObject {
        requireFinite(dx, "dx")
        requireFinite(dy, "dy")
        requireFinite(dz, "dz")
        return obj.copy(
            transform =
            obj.transform.copy(
                translationX = obj.transform.translationX + dx,
                translationY = obj.transform.translationY + dy,
                translationZ = obj.transform.translationZ + dz,
            ),
        )
    }

    fun rotate90(obj: PlateObject, axis: RotationAxis, clockwise: Boolean = false): PlateObject {
        val deltaDeg = if (clockwise) -90.0 else 90.0
        val deltaRot =
            when (axis) {
                RotationAxis.X -> rotationMatrixX(deltaDeg * DEG_TO_RAD)
                RotationAxis.Y -> rotationMatrixY(deltaDeg * DEG_TO_RAD)
                RotationAxis.Z -> rotationMatrixZ(deltaDeg * DEG_TO_RAD)
            }
        val currentRot = eulerToRotationMatrix(obj.transform)
        val combined = multiply3x3(deltaRot, currentRot)
        val (rx, ry, rz) = rotationMatrixToEulerDeg(combined)
        val oldCenter = obj.worldBounds().center
        val rotated =
            obj.copy(
                transform =
                obj.transform.copy(
                    rotationXDeg = rx,
                    rotationYDeg = ry,
                    rotationZDeg = rz,
                ),
            )
        val newCenter = rotated.worldBounds().center
        return rotated.copy(
            transform =
            rotated.transform.copy(
                translationX = rotated.transform.translationX + (oldCenter.x - newCenter.x),
                translationY = rotated.transform.translationY + (oldCenter.y - newCenter.y),
                translationZ = rotated.transform.translationZ + (oldCenter.z - newCenter.z),
            ),
        )
    }

    fun setAxisRotationDeg(obj: PlateObject, axis: RotationAxis, degrees: Double): PlateObject {
        requireFinite(degrees, "degrees")
        val normalized = normalizeDeg(degrees)
        val oldCenter = obj.worldBounds().center
        val updatedTransform =
            when (axis) {
                RotationAxis.X -> obj.transform.copy(rotationXDeg = normalized)
                RotationAxis.Y -> obj.transform.copy(rotationYDeg = normalized)
                RotationAxis.Z -> obj.transform.copy(rotationZDeg = normalized)
            }
        val rotated = obj.copy(transform = updatedTransform)
        val newCenter = rotated.worldBounds().center
        return rotated.copy(
            transform =
            rotated.transform.copy(
                translationX = rotated.transform.translationX + (oldCenter.x - newCenter.x),
                translationY = rotated.transform.translationY + (oldCenter.y - newCenter.y),
                translationZ = rotated.transform.translationZ + (oldCenter.z - newCenter.z),
            ),
        )
    }

    fun scalePercent(obj: PlateObject, sxPercent: Double, syPercent: Double = sxPercent, szPercent: Double = sxPercent): PlateObject {
        if (!sxPercent.isFinite() || !syPercent.isFinite() || !szPercent.isFinite()) {
            throw SlicerException.InvalidGeometry("Scale percentages must be finite.")
        }
        if (abs(sxPercent) < NORMAL_EPS || abs(syPercent) < NORMAL_EPS || abs(szPercent) < NORMAL_EPS) {
            throw SlicerException.InvalidGeometry("Scale percentages cannot be zero.")
        }
        return obj.copy(
            transform =
            obj.transform.copy(
                scaleXPercent = sxPercent,
                scaleYPercent = syPercent,
                scaleZPercent = szPercent,
            ),
        )
    }

    fun dropToBed(obj: PlateObject): PlateObject {
        if (obj.mesh.triangles.isEmpty()) {
            return obj
        }
        val minZ = obj.worldBounds().min.z
        return obj.copy(
            transform =
            obj.transform.copy(
                translationZ = obj.transform.translationZ - minZ,
            ),
        )
    }

    fun centerOnPlate(
        obj: PlateObject,
        printer: PrinterPreset,
        hotendMode: HotendMode = if (printer.isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
    ): PlateObject {
        val bounds = obj.worldBounds()
        val plateBounds = printer.effectivePrintableBounds(hotendMode)
        return obj.copy(
            transform =
            obj.transform.copy(
                translationX = obj.transform.translationX + (plateBounds.center.x - bounds.center.x),
                translationY = obj.transform.translationY + (plateBounds.center.y - bounds.center.y),
            ),
        )
    }

    /**
     * Rotates [obj] using Rodrigues rotation so the selected world-space triangle's outward normal
     * aligns exactly with `(0, 0, -1)`, then drops the object so `worldBounds().min.z == 0.0`.
     *
     * Because `Transform3D.toMatrix4x4()` computes `M = T * R * S`, world-space edges are
     * `R * (S * e_local)`, so the orthogonal rotation `R` commutes outside the cross product:
     * `n_world = R * normalize((S * e1) x (S * e2))`. Pre-multiplying `R` by `alignMatrix`
     * therefore maps `n_world` exactly to `(0, 0, -1)` even under non-uniform or reflected scale.
     */
    fun layFlatOnFace(obj: PlateObject, triangleIndex: Int): PlateObject {
        if (triangleIndex !in obj.mesh.triangles.indices) {
            throw SlicerException.InvalidGeometry(
                "Triangle index $triangleIndex is out of bounds (0..${obj.mesh.triangles.lastIndex}).",
            )
        }
        val worldMesh = obj.transformedMesh()
        val worldNormal = worldMesh.triangles[triangleIndex].unitNormal
        if (worldNormal.length < NORMAL_EPS) {
            throw SlicerException.InvalidGeometry("Selected triangle $triangleIndex is degenerate.")
        }

        val oldCenter = worldMesh.bounds.center
        val alignMatrix = rodriguesRotationMatrix(fromUnit = worldNormal, toUnit = DOWN_NORMAL)
        val currentRot = eulerToRotationMatrix(obj.transform)
        val combinedRot = multiply3x3(alignMatrix, currentRot)
        val (rx, ry, rz) = rotationMatrixToEulerDeg(combinedRot)

        val rotated =
            obj.copy(
                transform =
                obj.transform.copy(
                    rotationXDeg = rx,
                    rotationYDeg = ry,
                    rotationZDeg = rz,
                ),
            )
        val newCenter = rotated.worldBounds().center
        val recentered =
            rotated.copy(
                transform =
                rotated.transform.copy(
                    translationX = rotated.transform.translationX + (oldCenter.x - newCenter.x),
                    translationY = rotated.transform.translationY + (oldCenter.y - newCenter.y),
                ),
            )
        return dropToBed(recentered)
    }

    /**
     * Selects the largest-area coplanar supporting face patch on [obj] and lays it flat on `Z = 0`.
     */
    fun autoLayFlat(obj: PlateObject): PlateObject {
        val worldTriangles = obj.transformedMesh().triangles
        if (worldTriangles.isEmpty()) {
            return obj
        }

        val groups = linkedMapOf<PlaneKey, MutableList<Int>>()
        val groupAreas = mutableMapOf<PlaneKey, Double>()
        for (i in worldTriangles.indices) {
            val tri = worldTriangles[i]
            val n = tri.unitNormal
            if (n.length < NORMAL_EPS || tri.area < NORMAL_EPS) {
                continue
            }
            val offset = n.dot(tri.centroid)
            val key =
                PlaneKey(
                    nx = (n.x * NORMAL_QUANT_SCALE).roundToLong(),
                    ny = (n.y * NORMAL_QUANT_SCALE).roundToLong(),
                    nz = (n.z * NORMAL_QUANT_SCALE).roundToLong(),
                    d = (offset * PLANE_OFFSET_QUANT_SCALE).roundToLong(),
                )
            groups.getOrPut(key) { mutableListOf() }.add(i)
            groupAreas[key] = (groupAreas[key] ?: 0.0) + tri.area
        }

        if (groups.isEmpty()) {
            return dropToBed(obj)
        }

        val sampledVertices = collectUniqueVertices(worldTriangles)
        // Sort descending by patch area so the first supporting face found is guaranteed optimal.
        val sortedGroups = groups.entries.sortedByDescending { groupAreas[it.key] ?: 0.0 }
        val fallbackIndex = sortedGroups.first().value.first()
        var chosenIndex = fallbackIndex

        for ((_, indices) in sortedGroups) {
            val repIndex = indices.first()
            val repTri = worldTriangles[repIndex]
            val n = repTri.unitNormal
            val planeD = n.dot(repTri.centroid)
            val isSupportingFace = sampledVertices.all { v -> n.dot(v) <= planeD + SUPPORT_PLANE_TOLERANCE_MM }
            if (isSupportingFace) {
                chosenIndex = repIndex
                break
            }
        }

        return layFlatOnFace(obj, chosenIndex)
    }

    private fun collectUniqueVertices(triangles: List<com.foldslice.slicercore.model.Triangle>): List<Vec3> {
        val unique = LinkedHashSet<Vec3>(triangles.size * 2)
        for (tri in triangles) {
            unique += tri.v0
            unique += tri.v1
            unique += tri.v2
        }
        return unique.toList()
    }

    private fun rodriguesRotationMatrix(fromUnit: Vec3, toUnit: Vec3): DoubleArray {
        val dot = fromUnit.dot(toUnit).coerceIn(-1.0, 1.0)
        if (dot > 1.0 - ALIGN_DOT_EPS) {
            return identity3x3()
        }
        if (dot < -1.0 + ALIGN_DOT_EPS) {
            val ref = if (abs(fromUnit.x) < OPPOSITE_AXIS_DOT_LIMIT) Vec3.UNIT_X else Vec3.UNIT_Y
            val axis = fromUnit.cross(ref).normalized()
            return axisAngleMatrix(axis, PI)
        }
        val v = fromUnit.cross(toUnit)
        val k =
            doubleArrayOf(
                0.0,
                -v.z,
                v.y,
                v.z,
                0.0,
                -v.x,
                -v.y,
                v.x,
                0.0,
            )
        val k2 = multiply3x3(k, k)
        val factor = 1.0 / (1.0 + dot)
        val id = identity3x3()
        return DoubleArray(MATRIX_3X3_SIZE) { idx -> id[idx] + k[idx] + k2[idx] * factor }
    }

    private fun axisAngleMatrix(axis: Vec3, angleRad: Double): DoubleArray {
        val c = cos(angleRad)
        val s = sin(angleRad)
        val t = 1.0 - c
        val x = axis.x
        val y = axis.y
        val z = axis.z
        return doubleArrayOf(
            t * x * x + c,
            t * x * y - s * z,
            t * x * z + s * y,
            t * x * y + s * z,
            t * y * y + c,
            t * y * z - s * x,
            t * x * z - s * y,
            t * y * z + s * x,
            t * z * z + c,
        )
    }

    private fun eulerToRotationMatrix(t: Transform3D): DoubleArray {
        val rx = rotationMatrixX(t.rotationXDeg * DEG_TO_RAD)
        val ry = rotationMatrixY(t.rotationYDeg * DEG_TO_RAD)
        val rz = rotationMatrixZ(t.rotationZDeg * DEG_TO_RAD)
        return multiply3x3(multiply3x3(rz, ry), rx)
    }

    private fun rotationMatrixX(rad: Double): DoubleArray {
        val c = cos(rad)
        val s = sin(rad)
        return doubleArrayOf(
            1.0,
            0.0,
            0.0,
            0.0,
            c,
            -s,
            0.0,
            s,
            c,
        )
    }

    private fun rotationMatrixY(rad: Double): DoubleArray {
        val c = cos(rad)
        val s = sin(rad)
        return doubleArrayOf(
            c,
            0.0,
            s,
            0.0,
            1.0,
            0.0,
            -s,
            0.0,
            c,
        )
    }

    private fun rotationMatrixZ(rad: Double): DoubleArray {
        val c = cos(rad)
        val s = sin(rad)
        return doubleArrayOf(
            c,
            -s,
            0.0,
            s,
            c,
            0.0,
            0.0,
            0.0,
            1.0,
        )
    }

    private fun multiply3x3(a: DoubleArray, b: DoubleArray): DoubleArray {
        val out = DoubleArray(MATRIX_3X3_SIZE)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                out[row * 3 + col] =
                    a[row * 3] * b[col] +
                    a[row * 3 + 1] * b[3 + col] +
                    a[row * 3 + 2] * b[6 + col]
            }
        }
        return out
    }

    private fun identity3x3(): DoubleArray = doubleArrayOf(
        1.0,
        0.0,
        0.0,
        0.0,
        1.0,
        0.0,
        0.0,
        0.0,
        1.0,
    )

    /**
     * Extracts Euler XYZ angles in degrees for `R = Rz * Ry * Rx`, matching [Transform3D.toMatrix4x4].
     */
    private fun rotationMatrixToEulerDeg(r: DoubleArray): Triple<Double, Double, Double> {
        val sinY = (-r[MAT_R20]).coerceIn(-1.0, 1.0)
        val rx: Double
        val ry: Double
        val rz: Double
        if (abs(sinY) < GIMBAL_SIN_THRESHOLD) {
            ry = asin(sinY)
            rx = atan2(r[MAT_R21], r[MAT_R22])
            rz = atan2(r[3], r[0])
        } else {
            ry = if (sinY > 0.0) PI * 0.5 else -PI * 0.5
            rz = 0.0
            rx = if (sinY > 0.0) atan2(r[1], r[4]) else atan2(-r[1], r[4])
        }
        return Triple(normalizeDeg(rx * RAD_TO_DEG), normalizeDeg(ry * RAD_TO_DEG), normalizeDeg(rz * RAD_TO_DEG))
    }

    private fun normalizeDeg(angleDeg: Double): Double {
        var normalized = angleDeg % FULL_CIRCLE_DEG
        if (normalized > HALF_CIRCLE_DEG) {
            normalized -= FULL_CIRCLE_DEG
        } else if (normalized <= -HALF_CIRCLE_DEG) {
            normalized += FULL_CIRCLE_DEG
        }
        return if (abs(normalized) < NORMAL_EPS) 0.0 else normalized
    }

    private fun requireFinite(value: Double, name: String) {
        if (!value.isFinite()) {
            throw SlicerException.InvalidGeometry("Transform parameter '$name' must be finite, got $value.")
        }
    }

    private data class PlaneKey(val nx: Long, val ny: Long, val nz: Long, val d: Long)
}
