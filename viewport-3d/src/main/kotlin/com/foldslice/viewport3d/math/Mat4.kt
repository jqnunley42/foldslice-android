package com.foldslice.viewport3d.math

import com.foldslice.slicercore.model.Vec3
import kotlin.math.abs
import kotlin.math.tan

/**
 * Pure-Kotlin column-major 4x4 matrix math matching OpenGL ES 3.0 layout (`m[col * 4 + row]`).
 * Free of `android.opengl.Matrix` native static stubs so all camera, projection, and raycast
 * operations run identically on device and in pure-JVM JUnit tests.
 */
object Mat4 {
    const val MATRIX_SIZE: Int = 16
    const val MATRIX_3X3_SIZE: Int = 9

    private const val DIMENSION: Int = 4
    private const val AUGMENTED_COLS: Int = 8
    private const val SINGULAR_EPSILON: Double = 1e-12
    private const val HALF_ANGLE_FACTOR: Double = 0.5
    private const val PERSPECTIVE_NEAR_FAR_FACTOR: Double = 2.0
    private const val MIN_ASPECT_RATIO: Double = 1e-3

    private const val M13: Int = 7
    private const val M21: Int = 9
    private const val M23: Int = 11
    private const val M30: Int = 12
    private const val M31: Int = 13
    private const val M32: Int = 14
    private const val M33: Int = 15

    fun identity(): FloatArray {
        val m = FloatArray(MATRIX_SIZE)
        m[0] = 1.0f
        m[5] = 1.0f
        m[10] = 1.0f
        m[M33] = 1.0f
        return m
    }

    fun multiply(
        lhs: FloatArray,
        rhs: FloatArray,
    ): FloatArray {
        require(lhs.size == MATRIX_SIZE && rhs.size == MATRIX_SIZE) {
            "Expected 16-element 4x4 matrices."
        }
        val out = FloatArray(MATRIX_SIZE)
        for (col in 0 until DIMENSION) {
            val rhsColOffset = col * DIMENSION
            for (row in 0 until DIMENSION) {
                var sum = 0.0
                for (k in 0 until DIMENSION) {
                    sum += lhs[k * DIMENSION + row].toDouble() * rhs[rhsColOffset + k].toDouble()
                }
                out[rhsColOffset + row] = sum.toFloat()
            }
        }
        return out
    }

    /**
     * Builds an OpenGL clip-space (`z_ndc in [-1, 1]`) column-major perspective matrix.
     */
    fun perspective(
        fovYRad: Double,
        aspectRatio: Double,
        nearMm: Double,
        farMm: Double,
    ): FloatArray {
        require(fovYRad > 0.0 && fovYRad < Math.PI) { "fovYRad must be in (0, PI)." }
        require(nearMm > 0.0 && farMm > nearMm) { "Require 0 < nearMm < farMm." }

        val safeAspect = aspectRatio.coerceAtLeast(MIN_ASPECT_RATIO)
        val f = 1.0 / tan(fovYRad * HALF_ANGLE_FACTOR)
        val rangeInv = 1.0 / (nearMm - farMm)

        val out = FloatArray(MATRIX_SIZE)
        out[0] = (f / safeAspect).toFloat()
        out[5] = f.toFloat()
        out[10] = ((farMm + nearMm) * rangeInv).toFloat()
        out[M23] = -1.0f
        out[M32] = (PERSPECTIVE_NEAR_FAR_FACTOR * farMm * nearMm * rangeInv).toFloat()
        return out
    }

    /**
     * Builds a right-handed column-major view matrix looking from [eye] toward [target] with [worldUp].
     */
    fun lookAt(
        eye: Vec3,
        target: Vec3,
        worldUp: Vec3 = Vec3.UNIT_Z,
    ): FloatArray {
        val rawForward = target - eye
        val forward =
            if (rawForward.lengthSquared <= SINGULAR_EPSILON) {
                Vec3.UNIT_Y
            } else {
                rawForward.normalized()
            }

        var rightCandidate = forward.cross(worldUp)
        if (rightCandidate.lengthSquared <= SINGULAR_EPSILON) {
            val fallbackUp = if (abs(forward.y) < 0.9) Vec3.UNIT_Y else Vec3.UNIT_X
            rightCandidate = forward.cross(fallbackUp)
        }
        val right = rightCandidate.normalized()
        val up = right.cross(forward).normalized()

        val out = FloatArray(MATRIX_SIZE)
        // Column 0
        out[0] = right.x.toFloat()
        out[1] = up.x.toFloat()
        out[2] = (-forward.x).toFloat()
        out[3] = 0.0f
        // Column 1
        out[4] = right.y.toFloat()
        out[5] = up.y.toFloat()
        out[6] = (-forward.y).toFloat()
        out[M13] = 0.0f
        // Column 2
        out[8] = right.z.toFloat()
        out[M21] = up.z.toFloat()
        out[10] = (-forward.z).toFloat()
        out[M23] = 0.0f
        // Column 3
        out[M30] = (-right.dot(eye)).toFloat()
        out[M31] = (-up.dot(eye)).toFloat()
        out[M32] = forward.dot(eye).toFloat()
        out[M33] = 1.0f
        return out
    }

    /**
     * Inverts a column-major 4x4 matrix in 64-bit double precision via Gauss-Jordan elimination
     * with partial pivoting. Returns `null` if the matrix is singular or non-finite.
     */
    fun invertToDouble(m: FloatArray): DoubleArray? {
        if (m.size != MATRIX_SIZE || !isFiniteMatrix(m)) {
            return null
        }

        // Build row-major augmented 4x8 matrix [A | I]
        val aug = Array(DIMENSION) { DoubleArray(AUGMENTED_COLS) }
        for (row in 0 until DIMENSION) {
            for (col in 0 until DIMENSION) {
                aug[row][col] = m[col * DIMENSION + row].toDouble()
            }
            aug[row][DIMENSION + row] = 1.0
        }

        for (pivotCol in 0 until DIMENSION) {
            var bestRow = pivotCol
            var bestAbs = abs(aug[pivotCol][pivotCol])
            for (candidateRow in (pivotCol + 1) until DIMENSION) {
                val candidateAbs = abs(aug[candidateRow][pivotCol])
                if (candidateAbs > bestAbs) {
                    bestAbs = candidateAbs
                    bestRow = candidateRow
                }
            }
            if (bestAbs <= SINGULAR_EPSILON) {
                return null
            }
            if (bestRow != pivotCol) {
                val tmp = aug[pivotCol]
                aug[pivotCol] = aug[bestRow]
                aug[bestRow] = tmp
            }

            val pivotVal = aug[pivotCol][pivotCol]
            for (col in 0 until AUGMENTED_COLS) {
                aug[pivotCol][col] /= pivotVal
            }

            for (row in 0 until DIMENSION) {
                if (row != pivotCol) {
                    val factor = aug[row][pivotCol]
                    if (factor != 0.0) {
                        for (col in 0 until AUGMENTED_COLS) {
                            aug[row][col] -= factor * aug[pivotCol][col]
                        }
                    }
                }
            }
        }

        // Extract right half back into column-major 4x4 order
        val inv = DoubleArray(MATRIX_SIZE)
        for (col in 0 until DIMENSION) {
            for (row in 0 until DIMENSION) {
                inv[col * DIMENSION + row] = aug[row][DIMENSION + col]
            }
        }
        return inv
    }

    fun invert(m: FloatArray): FloatArray? {
        val invDouble = invertToDouble(m) ?: return null
        return FloatArray(MATRIX_SIZE) { idx -> invDouble[idx].toFloat() }
    }

    /**
     * Transforms an NDC clip point `(ndcX, ndcY, ndcZ, 1.0)` by a column-major 4x4 inverse
     * view-projection matrix and performs perspective division.
     */
    fun unprojectClipPoint(
        invViewProj: DoubleArray,
        ndcX: Double,
        ndcY: Double,
        ndcZ: Double,
    ): Vec3? {
        require(invViewProj.size == MATRIX_SIZE) { "Expected 16-element matrix." }
        val x = invViewProj[0] * ndcX + invViewProj[4] * ndcY + invViewProj[8] * ndcZ + invViewProj[12]
        val y = invViewProj[1] * ndcX + invViewProj[5] * ndcY + invViewProj[9] * ndcZ + invViewProj[13]
        val z = invViewProj[2] * ndcX + invViewProj[6] * ndcY + invViewProj[10] * ndcZ + invViewProj[14]
        val w = invViewProj[3] * ndcX + invViewProj[7] * ndcY + invViewProj[11] * ndcZ + invViewProj[15]
        if (!w.isFinite() || abs(w) <= SINGULAR_EPSILON) {
            return null
        }
        val invW = 1.0 / w
        val result = Vec3(x * invW, y * invW, z * invW)
        return if (result.isFinite) result else null
    }

    /**
     * Projects a 3D world point through a column-major 4x4 view-projection matrix into NDC `[-1..1]^3`.
     * Returns `null` if the point lies on or behind the camera `w <= 0` plane.
     */
    fun projectWorldToNdc(
        viewProj: FloatArray,
        world: Vec3,
    ): Vec3? {
        require(viewProj.size == MATRIX_SIZE) { "Expected 16-element matrix." }
        val x = viewProj[0] * world.x + viewProj[4] * world.y + viewProj[8] * world.z + viewProj[12]
        val y = viewProj[1] * world.x + viewProj[5] * world.y + viewProj[9] * world.z + viewProj[13]
        val z = viewProj[2] * world.x + viewProj[6] * world.y + viewProj[10] * world.z + viewProj[14]
        val w = viewProj[3] * world.x + viewProj[7] * world.y + viewProj[11] * world.z + viewProj[15]
        if (!w.isFinite() || w <= SINGULAR_EPSILON) {
            return null
        }
        val invW = 1.0 / w
        return Vec3(x * invW, y * invW, z * invW)
    }

    /**
     * Computes the column-major 3x3 inverse-transpose normal matrix `transpose(inverse(mat3(modelMatrix)))`
     * so surface normals remain exact even under non-uniform mesh scaling.
     */
    fun normalMatrix3x3(modelMatrix: FloatArray): FloatArray {
        require(modelMatrix.size == MATRIX_SIZE) { "Expected 16-element model matrix." }
        val a00 = modelMatrix[0].toDouble()
        val a10 = modelMatrix[1].toDouble()
        val a20 = modelMatrix[2].toDouble()
        val a01 = modelMatrix[4].toDouble()
        val a11 = modelMatrix[5].toDouble()
        val a21 = modelMatrix[6].toDouble()
        val a02 = modelMatrix[8].toDouble()
        val a12 = modelMatrix[9].toDouble()
        val a22 = modelMatrix[10].toDouble()

        val c00 = a11 * a22 - a12 * a21
        val c01 = -(a10 * a22 - a12 * a20)
        val c02 = a10 * a21 - a11 * a20

        val c10 = -(a01 * a22 - a02 * a21)
        val c11 = a00 * a22 - a02 * a20
        val c12 = -(a00 * a21 - a01 * a20)

        val c20 = a01 * a12 - a02 * a11
        val c21 = -(a00 * a12 - a02 * a10)
        val c22 = a00 * a11 - a01 * a10

        val det = a00 * c00 + a01 * c01 + a02 * c02
        if (!det.isFinite() || abs(det) <= SINGULAR_EPSILON) {
            return floatArrayOf(
                a00.toFloat(),
                a10.toFloat(),
                a20.toFloat(),
                a01.toFloat(),
                a11.toFloat(),
                a21.toFloat(),
                a02.toFloat(),
                a12.toFloat(),
                a22.toFloat(),
            )
        }

        // Inverse-transpose of A has entries cofactor(A)_{row, col} / det!
        val invDet = 1.0 / det
        return floatArrayOf(
            (c00 * invDet).toFloat(),
            (c10 * invDet).toFloat(),
            (c20 * invDet).toFloat(),
            (c01 * invDet).toFloat(),
            (c11 * invDet).toFloat(),
            (c21 * invDet).toFloat(),
            (c02 * invDet).toFloat(),
            (c12 * invDet).toFloat(),
            (c22 * invDet).toFloat(),
        )
    }

    fun isFiniteMatrix(m: FloatArray): Boolean = m.size == MATRIX_SIZE && m.all { it.isFinite() }
}
