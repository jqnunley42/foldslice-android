package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val NORMALIZATION_EPSILON: Double = 1e-12
private const val DEFAULT_BOUNDS_TOLERANCE_MM: Double = 1e-4
private const val DEG_TO_RAD: Double = PI / 180.0
private const val PERCENT_TO_UNIT: Double = 0.01
private const val MATRIX_4X4_SIZE: Int = 16
private const val TRIANGLE_VERTEX_DIVISOR: Double = 3.0

@Serializable
data class Vec2(
    val x: Double,
    val y: Double,
) {
    val lengthSquared: Double
        get() = x * x + y * y

    val length: Double
        get() = sqrt(lengthSquared)

    val isFinite: Boolean
        get() = x.isFinite() && y.isFinite()

    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    operator fun times(scalar: Double): Vec2 = Vec2(x * scalar, y * scalar)

    operator fun div(scalar: Double): Vec2 = Vec2(x / scalar, y / scalar)

    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    fun dot(other: Vec2): Double = x * other.x + y * other.y

    fun cross(other: Vec2): Double = x * other.y - y * other.x

    fun distanceSquaredTo(other: Vec2): Double = (this - other).lengthSquared

    fun distanceTo(other: Vec2): Double = (this - other).length

    fun normalized(): Vec2 {
        val len = length
        return if (len <= NORMALIZATION_EPSILON) ZERO else Vec2(x / len, y / len)
    }

    companion object {
        val ZERO: Vec2 = Vec2(0.0, 0.0)
    }
}

@Serializable
data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    val lengthSquared: Double
        get() = x * x + y * y + z * z

    val length: Double
        get() = sqrt(lengthSquared)

    val isFinite: Boolean
        get() = x.isFinite() && y.isFinite() && z.isFinite()

    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scalar: Double): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    operator fun div(scalar: Double): Vec3 = Vec3(x / scalar, y / scalar, z / scalar)

    operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)

    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3): Vec3 =
        Vec3(
            x = y * other.z - z * other.y,
            y = z * other.x - x * other.z,
            z = x * other.y - y * other.x,
        )

    fun distanceSquaredTo(other: Vec3): Double = (this - other).lengthSquared

    fun distanceTo(other: Vec3): Double = (this - other).length

    fun normalized(): Vec3 {
        val len = length
        return if (len <= NORMALIZATION_EPSILON) ZERO else Vec3(x / len, y / len, z / len)
    }

    fun toVec2(): Vec2 = Vec2(x, y)

    companion object {
        val ZERO: Vec3 = Vec3(0.0, 0.0, 0.0)
        val UNIT_X: Vec3 = Vec3(1.0, 0.0, 0.0)
        val UNIT_Y: Vec3 = Vec3(0.0, 1.0, 0.0)
        val UNIT_Z: Vec3 = Vec3(0.0, 0.0, 1.0)
    }
}

@Serializable
data class BoundingBox3(
    val min: Vec3,
    val max: Vec3,
) {
    val sizeX: Double
        get() = (max.x - min.x).coerceAtLeast(0.0)

    val sizeY: Double
        get() = (max.y - min.y).coerceAtLeast(0.0)

    val sizeZ: Double
        get() = (max.z - min.z).coerceAtLeast(0.0)

    val size: Vec3
        get() = Vec3(sizeX, sizeY, sizeZ)

    val center: Vec3
        get() =
            Vec3(
                x = (min.x + max.x) * 0.5,
                y = (min.y + max.y) * 0.5,
                z = (min.z + max.z) * 0.5,
            )

    fun isWithin(
        widthMm: Double,
        depthMm: Double,
        heightMm: Double,
        offsetXMm: Double = 0.0,
        toleranceMm: Double = DEFAULT_BOUNDS_TOLERANCE_MM,
    ): Boolean =
        min.x >= offsetXMm - toleranceMm &&
            max.x <= offsetXMm + widthMm + toleranceMm &&
            min.y >= -toleranceMm &&
            max.y <= depthMm + toleranceMm &&
            min.z >= -toleranceMm &&
            max.z <= heightMm + toleranceMm

    fun isWithin(
        container: BoundingBox3,
        toleranceMm: Double = DEFAULT_BOUNDS_TOLERANCE_MM,
    ): Boolean =
        min.x >= container.min.x - toleranceMm &&
            max.x <= container.max.x + toleranceMm &&
            min.y >= container.min.y - toleranceMm &&
            max.y <= container.max.y + toleranceMm &&
            min.z >= container.min.z - toleranceMm &&
            max.z <= container.max.z + toleranceMm

    fun isWithin(
        printer: PrinterPreset,
        hotendMode: HotendMode = if (printer.isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
        toleranceMm: Double = DEFAULT_BOUNDS_TOLERANCE_MM,
    ): Boolean = isWithin(printer.effectivePrintableBounds(hotendMode), toleranceMm)

    fun contains(
        point: Vec3,
        toleranceMm: Double = DEFAULT_BOUNDS_TOLERANCE_MM,
    ): Boolean =
        point.x in (min.x - toleranceMm)..(max.x + toleranceMm) &&
            point.y in (min.y - toleranceMm)..(max.y + toleranceMm) &&
            point.z in (min.z - toleranceMm)..(max.z + toleranceMm)

    fun union(other: BoundingBox3): BoundingBox3 =
        BoundingBox3(
            min =
                Vec3(
                    x = minOf(min.x, other.min.x),
                    y = minOf(min.y, other.min.y),
                    z = minOf(min.z, other.min.z),
                ),
            max =
                Vec3(
                    x = maxOf(max.x, other.max.x),
                    y = maxOf(max.y, other.max.y),
                    z = maxOf(max.z, other.max.z),
                ),
        )

    companion object {
        val EMPTY: BoundingBox3 = BoundingBox3(Vec3.ZERO, Vec3.ZERO)

        fun fromPoints(points: Iterable<Vec3>): BoundingBox3 {
            val iterator = points.iterator()
            if (!iterator.hasNext()) {
                return EMPTY
            }
            val first = iterator.next()
            var minX = first.x
            var minY = first.y
            var minZ = first.z
            var maxX = first.x
            var maxY = first.y
            var maxZ = first.z
            while (iterator.hasNext()) {
                val p = iterator.next()
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.z < minZ) minZ = p.z
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
                if (p.z > maxZ) maxZ = p.z
            }
            return BoundingBox3(
                min = Vec3(minX, minY, minZ),
                max = Vec3(maxX, maxY, maxZ),
            )
        }
    }
}

@Serializable
data class Triangle(
    val v0: Vec3,
    val v1: Vec3,
    val v2: Vec3,
    val normal: Vec3 = computeUnitNormal(v0, v1, v2),
) {
    val unitNormal: Vec3
        get() = computeUnitNormal(v0, v1, v2)

    val area: Double
        get() = (v1 - v0).cross(v2 - v0).length * 0.5

    val minZ: Double
        get() = minOf(v0.z, v1.z, v2.z)

    val maxZ: Double
        get() = maxOf(v0.z, v1.z, v2.z)

    val centroid: Vec3
        get() =
            Vec3(
                x = (v0.x + v1.x + v2.x) / TRIANGLE_VERTEX_DIVISOR,
                y = (v0.y + v1.y + v2.y) / TRIANGLE_VERTEX_DIVISOR,
                z = (v0.z + v1.z + v2.z) / TRIANGLE_VERTEX_DIVISOR,
            )

    companion object {
        fun computeUnitNormal(
            v0: Vec3,
            v1: Vec3,
            v2: Vec3,
        ): Vec3 = (v1 - v0).cross(v2 - v0).normalized()
    }
}

@Serializable
data class Mesh3D(
    val name: String,
    val triangles: List<Triangle>,
) {
    val triangleCount: Int
        get() = triangles.size

    val bounds: BoundingBox3 by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (triangles.isEmpty()) {
            BoundingBox3.EMPTY
        } else {
            val first = triangles[0].v0
            var minX = first.x
            var minY = first.y
            var minZ = first.z
            var maxX = first.x
            var maxY = first.y
            var maxZ = first.z
            for (tri in triangles) {
                for (vertex in arrayOf(tri.v0, tri.v1, tri.v2)) {
                    if (vertex.x < minX) minX = vertex.x
                    if (vertex.y < minY) minY = vertex.y
                    if (vertex.z < minZ) minZ = vertex.z
                    if (vertex.x > maxX) maxX = vertex.x
                    if (vertex.y > maxY) maxY = vertex.y
                    if (vertex.z > maxZ) maxZ = vertex.z
                }
            }
            BoundingBox3(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
        }
    }
}

@Serializable
data class Transform3D(
    val translationX: Double = 0.0,
    val translationY: Double = 0.0,
    val translationZ: Double = 0.0,
    val rotationXDeg: Double = 0.0,
    val rotationYDeg: Double = 0.0,
    val rotationZDeg: Double = 0.0,
    val scaleXPercent: Double = 100.0,
    val scaleYPercent: Double = 100.0,
    val scaleZPercent: Double = 100.0,
) {
    /**
     * Returns the row-major 4x4 affine transformation matrix `M = T * Rz * Ry * Rx * S`.
     */
    fun toMatrix4x4(): DoubleArray {
        val sx = scaleXPercent * PERCENT_TO_UNIT
        val sy = scaleYPercent * PERCENT_TO_UNIT
        val sz = scaleZPercent * PERCENT_TO_UNIT

        val rx = rotationXDeg * DEG_TO_RAD
        val ry = rotationYDeg * DEG_TO_RAD
        val rz = rotationZDeg * DEG_TO_RAD

        val cx = cos(rx)
        val sinX = sin(rx)
        val cy = cos(ry)
        val sinY = sin(ry)
        val cz = cos(rz)
        val sinZ = sin(rz)

        val r00 = cz * cy
        val r01 = cz * sinY * sinX - sinZ * cx
        val r02 = cz * sinY * cx + sinZ * sinX

        val r10 = sinZ * cy
        val r11 = sinZ * sinY * sinX + cz * cx
        val r12 = sinZ * sinY * cx - cz * sinX

        val r20 = -sinY
        val r21 = cy * sinX
        val r22 = cy * cx

        return doubleArrayOf(
            r00 * sx,
            r01 * sy,
            r02 * sz,
            translationX,
            r10 * sx,
            r11 * sy,
            r12 * sz,
            translationY,
            r20 * sx,
            r21 * sy,
            r22 * sz,
            translationZ,
            0.0,
            0.0,
            0.0,
            1.0,
        )
    }

    /**
     * Returns a column-major 4x4 float matrix suitable for OpenGL ES / graphics shaders.
     */
    fun toColumnMajorFloatMatrix(): FloatArray {
        val rowMajor = toMatrix4x4()
        val out = FloatArray(MATRIX_4X4_SIZE)
        for (row in 0 until 4) {
            for (col in 0 until 4) {
                out[col * 4 + row] = rowMajor[row * 4 + col].toFloat()
            }
        }
        return out
    }

    fun applyTo(point: Vec3): Vec3 {
        val m = toMatrix4x4()
        return applyMatrix(m, point)
    }

    fun applyToMesh(mesh: Mesh3D): Mesh3D {
        if (this == IDENTITY) {
            return mesh
        }
        val m = toMatrix4x4()
        val flipWinding = (scaleXPercent * scaleYPercent * scaleZPercent) < 0.0
        val transformed = ArrayList<Triangle>(mesh.triangles.size)
        for (tri in mesh.triangles) {
            val tv0 = applyMatrix(m, tri.v0)
            val tv1 = applyMatrix(m, tri.v1)
            val tv2 = applyMatrix(m, tri.v2)
            if (flipWinding) {
                transformed += Triangle(v0 = tv0, v1 = tv2, v2 = tv1)
            } else {
                transformed += Triangle(v0 = tv0, v1 = tv1, v2 = tv2)
            }
        }
        return Mesh3D(name = mesh.name, triangles = transformed)
    }

    private fun applyMatrix(
        m: DoubleArray,
        p: Vec3,
    ): Vec3 =
        Vec3(
            x = m[0] * p.x + m[1] * p.y + m[2] * p.z + m[3],
            y = m[4] * p.x + m[5] * p.y + m[6] * p.z + m[7],
            z = m[8] * p.x + m[9] * p.y + m[10] * p.z + m[11],
        )

    companion object {
        val IDENTITY: Transform3D = Transform3D()
    }
}

@Serializable
data class PlateObject(
    val id: String,
    val name: String,
    val mesh: Mesh3D,
    val transform: Transform3D = Transform3D.IDENTITY,
    val amsSlot1Based: Int = 1,
    val hotendIndex: Int = 0,
) {
    fun transformedMesh(): Mesh3D = transform.applyToMesh(mesh)

    fun worldBounds(): BoundingBox3 = transformedMesh().bounds
}

object DemoMeshes {
    private const val CUBE_HALF_XY_MM: Double = 10.0
    private const val CUBE_HEIGHT_MM: Double = 20.0

    private const val ARCH_HALF_OUTER_WIDTH_MM: Double = 25.0
    private const val ARCH_HALF_DEPTH_MM: Double = 8.0
    private const val ARCH_TOTAL_HEIGHT_MM: Double = 30.0
    private const val ARCH_INNER_BASE_HALF_X_MM: Double = 19.5

    private const val CYLINDER_OUTER_RADIUS_MM: Double = 15.0
    private const val CYLINDER_INNER_RADIUS_MM: Double = 10.0
    private const val CYLINDER_HEIGHT_MM: Double = 30.0
    private const val CYLINDER_SEGMENTS: Int = 32

    /**
     * Watertight 12-triangle 20x20x20mm calibration cube resting on `Z = [0..20]`
     * and centered in XY on `[-10..10] x [-10..10]`.
     */
    fun calibrationCube20mm(): Mesh3D {
        val v0 = Vec3(-CUBE_HALF_XY_MM, -CUBE_HALF_XY_MM, 0.0)
        val v1 = Vec3(CUBE_HALF_XY_MM, -CUBE_HALF_XY_MM, 0.0)
        val v2 = Vec3(CUBE_HALF_XY_MM, CUBE_HALF_XY_MM, 0.0)
        val v3 = Vec3(-CUBE_HALF_XY_MM, CUBE_HALF_XY_MM, 0.0)
        val v4 = Vec3(-CUBE_HALF_XY_MM, -CUBE_HALF_XY_MM, CUBE_HEIGHT_MM)
        val v5 = Vec3(CUBE_HALF_XY_MM, -CUBE_HALF_XY_MM, CUBE_HEIGHT_MM)
        val v6 = Vec3(CUBE_HALF_XY_MM, CUBE_HALF_XY_MM, CUBE_HEIGHT_MM)
        val v7 = Vec3(-CUBE_HALF_XY_MM, CUBE_HALF_XY_MM, CUBE_HEIGHT_MM)

        val triangles =
            listOf(
                // Bottom (Z = 0, normal -Z)
                Triangle(v0, v3, v2),
                Triangle(v0, v2, v1),
                // Top (Z = 20, normal +Z)
                Triangle(v4, v5, v6),
                Triangle(v4, v6, v7),
                // Front (Y = -10, normal -Y)
                Triangle(v0, v1, v5),
                Triangle(v0, v5, v4),
                // Back (Y = +10, normal +Y)
                Triangle(v2, v3, v7),
                Triangle(v2, v7, v6),
                // Left (X = -10, normal -X)
                Triangle(v3, v0, v4),
                Triangle(v3, v4, v7),
                // Right (X = +10, normal +X)
                Triangle(v1, v2, v6),
                Triangle(v1, v6, v5),
            )
        return Mesh3D(name = "Calibration Cube 20mm", triangles = triangles)
    }

    /**
     * Watertight manifold overhang & bridge test arch resting on `Z = [0..30]`
     * with downward-facing overhang slopes at 30°, 45°, 55°, and 65° from vertical
     * plus a central flat horizontal bridge ceiling.
     */
    fun overhangTestArch(): Mesh3D {
        val stepAnglesDeg = doubleArrayOf(0.0, 30.0, 45.0, 55.0, 65.0)
        val stepHeightsMm = doubleArrayOf(8.0, 5.0, 4.5, 3.0, 2.0)

        val zLevels = DoubleArray(stepAnglesDeg.size + 1)
        val leftInnerX = DoubleArray(stepAnglesDeg.size + 1)
        zLevels[0] = 0.0
        leftInnerX[0] = -ARCH_INNER_BASE_HALF_X_MM

        for (i in stepAnglesDeg.indices) {
            val dz = stepHeightsMm[i]
            val dx = dz * tan(stepAnglesDeg[i] * DEG_TO_RAD)
            zLevels[i + 1] = zLevels[i] + dz
            leftInnerX[i + 1] = leftInnerX[i] + dx
        }

        val rightInnerX = DoubleArray(leftInnerX.size) { idx -> -leftInnerX[idx] }
        val apexZ = zLevels.last()
        val apexLeftX = leftInnerX.last()
        val apexRightX = rightInnerX.last()

        val quads2D = mutableListOf<Quad2XZ>()
        for (i in stepAnglesDeg.indices) {
            // Left pillar & arch leg quad
            quads2D +=
                Quad2XZ(
                    bl = Vec2(-ARCH_HALF_OUTER_WIDTH_MM, zLevels[i]),
                    br = Vec2(leftInnerX[i], zLevels[i]),
                    tr = Vec2(leftInnerX[i + 1], zLevels[i + 1]),
                    tl = Vec2(-ARCH_HALF_OUTER_WIDTH_MM, zLevels[i + 1]),
                )
            // Right pillar & arch leg quad
            quads2D +=
                Quad2XZ(
                    bl = Vec2(rightInnerX[i], zLevels[i]),
                    br = Vec2(ARCH_HALF_OUTER_WIDTH_MM, zLevels[i]),
                    tr = Vec2(ARCH_HALF_OUTER_WIDTH_MM, zLevels[i + 1]),
                    tl = Vec2(rightInnerX[i + 1], zLevels[i + 1]),
                )
        }

        // Top lintel & central bridge beam subdivided cleanly at apexLeftX and apexRightX
        val beamXs = doubleArrayOf(-ARCH_HALF_OUTER_WIDTH_MM, apexLeftX, apexRightX, ARCH_HALF_OUTER_WIDTH_MM)
        for (i in 0 until 3) {
            quads2D +=
                Quad2XZ(
                    bl = Vec2(beamXs[i], apexZ),
                    br = Vec2(beamXs[i + 1], apexZ),
                    tr = Vec2(beamXs[i + 1], ARCH_TOTAL_HEIGHT_MM),
                    tl = Vec2(beamXs[i], ARCH_TOTAL_HEIGHT_MM),
                )
        }

        return extrudeQuadsAlongY(
            name = "Overhang Test Arch (30-65 deg)",
            quads = quads2D,
            yMin = -ARCH_HALF_DEPTH_MM,
            yMax = ARCH_HALF_DEPTH_MM,
        )
    }

    /**
     * Watertight manifold hollow cylinder resting on `Z = [0..30]`
     * with 30mm outer diameter and 20mm inner bore (5mm wall thickness).
     */
    fun hollowCylinder(): Mesh3D {
        val outerBot = Array(CYLINDER_SEGMENTS) { i -> cylinderPoint(CYLINDER_OUTER_RADIUS_MM, i, 0.0) }
        val outerTop = Array(CYLINDER_SEGMENTS) { i -> cylinderPoint(CYLINDER_OUTER_RADIUS_MM, i, CYLINDER_HEIGHT_MM) }
        val innerBot = Array(CYLINDER_SEGMENTS) { i -> cylinderPoint(CYLINDER_INNER_RADIUS_MM, i, 0.0) }
        val innerTop = Array(CYLINDER_SEGMENTS) { i -> cylinderPoint(CYLINDER_INNER_RADIUS_MM, i, CYLINDER_HEIGHT_MM) }

        val triangles = ArrayList<Triangle>(CYLINDER_SEGMENTS * 8)
        for (i in 0 until CYLINDER_SEGMENTS) {
            val next = (i + 1) % CYLINDER_SEGMENTS
            // Outer cylindrical wall (normal +r)
            triangles += Triangle(outerBot[i], outerBot[next], outerTop[next])
            triangles += Triangle(outerBot[i], outerTop[next], outerTop[i])
            // Top annular cap (Z = H, normal +Z)
            triangles += Triangle(outerTop[i], outerTop[next], innerTop[next])
            triangles += Triangle(outerTop[i], innerTop[next], innerTop[i])
            // Inner cylindrical bore (normal -r, outward from solid material)
            triangles += Triangle(innerTop[i], innerTop[next], innerBot[next])
            triangles += Triangle(innerTop[i], innerBot[next], innerBot[i])
            // Bottom annular cap (Z = 0, normal -Z)
            triangles += Triangle(outerBot[next], outerBot[i], innerBot[i])
            triangles += Triangle(outerBot[next], innerBot[i], innerBot[next])
        }
        return Mesh3D(name = "Hollow Cylinder 30x20x30mm", triangles = triangles)
    }

    private fun cylinderPoint(
        radius: Double,
        index: Int,
        z: Double,
    ): Vec3 {
        val angle = 2.0 * PI * index.toDouble() / CYLINDER_SEGMENTS.toDouble()
        return Vec3(
            x = radius * cos(angle),
            y = radius * sin(angle),
            z = z,
        )
    }

    private data class Quad2XZ(
        val bl: Vec2,
        val br: Vec2,
        val tr: Vec2,
        val tl: Vec2,
    )

    private fun extrudeQuadsAlongY(
        name: String,
        quads: List<Quad2XZ>,
        yMin: Double,
        yMax: Double,
    ): Mesh3D {
        val directedEdges = mutableMapOf<Pair<Vec2, Vec2>, Int>()

        fun recordEdge(
            a: Vec2,
            b: Vec2,
        ) {
            val reverse = b to a
            val revCount = directedEdges[reverse]
            if (revCount != null && revCount > 0) {
                if (revCount == 1) directedEdges.remove(reverse) else directedEdges[reverse] = revCount - 1
            } else {
                val fwd = a to b
                directedEdges[fwd] = (directedEdges[fwd] ?: 0) + 1
            }
        }

        val triangles = mutableListOf<Triangle>()
        for (q in quads) {
            // Front face at yMin (normal -Y)
            val fBl = Vec3(q.bl.x, yMin, q.bl.y)
            val fBr = Vec3(q.br.x, yMin, q.br.y)
            val fTr = Vec3(q.tr.x, yMin, q.tr.y)
            val fTl = Vec3(q.tl.x, yMin, q.tl.y)
            triangles += Triangle(fBl, fBr, fTr)
            triangles += Triangle(fBl, fTr, fTl)

            // Back face at yMax (normal +Y)
            val bBl = Vec3(q.bl.x, yMax, q.bl.y)
            val bBr = Vec3(q.br.x, yMax, q.br.y)
            val bTr = Vec3(q.tr.x, yMax, q.tr.y)
            val bTl = Vec3(q.tl.x, yMax, q.tl.y)
            triangles += Triangle(bBl, bTl, bTr)
            triangles += Triangle(bBl, bTr, bBr)

            recordEdge(q.bl, q.br)
            recordEdge(q.br, q.tr)
            recordEdge(q.tr, q.tl)
            recordEdge(q.tl, q.bl)
        }

        // Extrude remaining exterior boundary edges along Y
        for ((edge, count) in directedEdges) {
            val (a, b) = edge
            val aFront = Vec3(a.x, yMin, a.y)
            val bFront = Vec3(b.x, yMin, b.y)
            val aBack = Vec3(a.x, yMax, a.y)
            val bBack = Vec3(b.x, yMax, b.y)
            repeat(count) {
                triangles += Triangle(bFront, aFront, aBack)
                triangles += Triangle(bFront, aBack, bBack)
            }
        }

        return Mesh3D(name = name, triangles = triangles)
    }
}
