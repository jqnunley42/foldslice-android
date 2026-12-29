package com.foldslice.viewport3d.math

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.model.Vec3
import kotlin.math.abs

data class Ray3D(val origin: Vec3, val direction: Vec3)

data class ObjectHit(val objectId: String, val triangleIndex: Int, val distanceMm: Double, val worldNormal: Vec3) {
    fun hitPoint(ray: Ray3D): Vec3 = ray.origin + ray.direction * distanceMm
}

/**
 * Pure-Kotlin screen-to-world ray unprojection and exact 3D mesh triangle picking
 * (fast world-AABB slab pre-filter + Möller–Trumbore ray-triangle intersection).
 *
 * Powers both single-tap object selection and **Lay Flat on Face** tap-face picking.
 */
object Raycaster {
    private const val NDC_SCALE: Double = 2.0
    private const val NDC_NEAR_Z: Double = -1.0
    private const val NDC_FAR_Z: Double = 1.0
    private const val AABB_SLAB_TOLERANCE_MM: Double = 1e-4
    private const val PARALLEL_EPSILON: Double = 1e-12
    private const val MOELLER_DET_EPSILON: Double = 1e-9
    private const val BARYCENTRIC_TOLERANCE: Double = 1e-7
    private const val MIN_HIT_DISTANCE_MM: Double = 1e-4
    private const val BOX_CORNER_COUNT: Int = 8

    /**
     * Unprojects Android touch coordinates (`touchX in [0..viewportWidth]`, `touchY in [0..viewportHeight]`
     * with top-left screen origin) through the inverse of [viewProjectionMatrix] into a normalized world [Ray3D].
     */
    fun screenToWorldRay(touchX: Float, touchY: Float, viewportWidth: Int, viewportHeight: Int, viewProjectionMatrix: FloatArray): Ray3D {
        val safeWidth = viewportWidth.coerceAtLeast(1).toDouble()
        val safeHeight = viewportHeight.coerceAtLeast(1).toDouble()

        val ndcX = (NDC_SCALE * touchX.toDouble() / safeWidth) - 1.0
        val ndcY = 1.0 - (NDC_SCALE * touchY.toDouble() / safeHeight)

        val invViewProj = Mat4.invertToDouble(viewProjectionMatrix)
        if (invViewProj == null) {
            return Ray3D(origin = Vec3.ZERO, direction = Vec3(0.0, 0.0, -1.0))
        }

        val nearPoint = Mat4.unprojectClipPoint(invViewProj, ndcX, ndcY, NDC_NEAR_Z)
        val farPoint = Mat4.unprojectClipPoint(invViewProj, ndcX, ndcY, NDC_FAR_Z)
        if (nearPoint == null || farPoint == null) {
            return Ray3D(origin = Vec3.ZERO, direction = Vec3(0.0, 0.0, -1.0))
        }

        val dir = (farPoint - nearPoint).normalized()
        return if (dir == Vec3.ZERO) {
            Ray3D(origin = nearPoint, direction = Vec3(0.0, 0.0, -1.0))
        } else {
            Ray3D(origin = nearPoint, direction = dir)
        }
    }

    /**
     * Intersects [ray] against all [objects], using a conservative world-AABB slab pre-filter
     * before evaluating exact Möller–Trumbore ray-triangle intersections on `obj.transformedMesh().triangles`.
     *
     * Returns the closest front-facing triangle hit across all objects, or `null` if no object is hit.
     */
    fun pickObject(ray: Ray3D, objects: List<PlateObject>): ObjectHit? {
        if (objects.isEmpty() || !ray.origin.isFinite || !ray.direction.isFinite) {
            return null
        }
        val unitRay =
            if (abs(ray.direction.lengthSquared - 1.0) > 1e-6) {
                val normalized = ray.direction.normalized()
                if (normalized == Vec3.ZERO) return null
                Ray3D(origin = ray.origin, direction = normalized)
            } else {
                ray
            }

        var bestHit: ObjectHit? = null
        var closestDistanceMm = Double.POSITIVE_INFINITY

        for (obj in objects) {
            val candidate = findClosestHitOnObject(unitRay, obj, closestDistanceMm)
            if (candidate != null) {
                closestDistanceMm = candidate.distanceMm
                bestHit = candidate
            }
        }

        return bestHit
    }

    /**
     * Intersects [ray] with the build-plate plane `Z = 0`.
     * Returns the exact `(x, y)` intersection when [ray] hits forward (`t > 0.0`),
     * or `null` if the ray is parallel to the plane, points away, starts on `Z = 0`, or is non-finite.
     */
    fun intersectPlatePlaneZ0(ray: Ray3D): Vec2? {
        if (!ray.origin.isFinite || !ray.direction.isFinite) {
            return null
        }
        if (abs(ray.direction.z) <= PARALLEL_EPSILON) {
            return null
        }
        val t = -ray.origin.z / ray.direction.z
        if (!t.isFinite() || t <= 0.0) {
            return null
        }
        val point =
            Vec2(
                x = ray.origin.x + ray.direction.x * t,
                y = ray.origin.y + ray.direction.y * t,
            )
        return if (point.isFinite) point else null
    }

    private fun findClosestHitOnObject(unitRay: Ray3D, obj: PlateObject, currentBestDistanceMm: Double): ObjectHit? {
        if (obj.mesh.triangles.isEmpty()) {
            return null
        }

        // Fast O(1) conservative world-AABB pre-filter from local bounds corners before transforming triangles
        val preFilterEntry = intersectAabbDistance(unitRay, conservativeWorldBounds(obj))
        if (preFilterEntry == null || preFilterEntry > currentBestDistanceMm) {
            return null
        }

        val worldMesh = obj.transformedMesh()
        val exactBoundsEntry = intersectAabbDistance(unitRay, worldMesh.bounds)
        if (exactBoundsEntry == null || exactBoundsEntry > currentBestDistanceMm) {
            return null
        }

        var closestDistanceMm = currentBestDistanceMm
        var bestHit: ObjectHit? = null
        val triangles = worldMesh.triangles
        for (triIndex in triangles.indices) {
            val tri = triangles[triIndex]
            val hitDist = intersectTriangleMoellerTrumbore(unitRay, tri, frontFacingOnly = true)
            if (hitDist != null && hitDist < closestDistanceMm) {
                closestDistanceMm = hitDist
                bestHit =
                    ObjectHit(
                        objectId = obj.id,
                        triangleIndex = triIndex,
                        distanceMm = hitDist,
                        worldNormal = tri.unitNormal,
                    )
            }
        }
        return bestHit
    }

    /**
     * Slab-method ray-AABB intersection test. Returns the non-negative entry distance along [ray]
     * (`0.0` when [ray.origin] starts inside [bounds]), or `null` if [ray] misses [bounds].
     */
    fun intersectAabbDistance(ray: Ray3D, bounds: BoundingBox3): Double? {
        var tMin = 0.0
        var tMax = Double.POSITIVE_INFINITY

        val minX = bounds.min.x - AABB_SLAB_TOLERANCE_MM
        val maxX = bounds.max.x + AABB_SLAB_TOLERANCE_MM
        val slabX = intersectAxisSlab(ray.origin.x, ray.direction.x, minX, maxX, tMin, tMax) ?: return null
        tMin = slabX.first
        tMax = slabX.second

        val minY = bounds.min.y - AABB_SLAB_TOLERANCE_MM
        val maxY = bounds.max.y + AABB_SLAB_TOLERANCE_MM
        val slabY = intersectAxisSlab(ray.origin.y, ray.direction.y, minY, maxY, tMin, tMax) ?: return null
        tMin = slabY.first
        tMax = slabY.second

        val minZ = bounds.min.z - AABB_SLAB_TOLERANCE_MM
        val maxZ = bounds.max.z + AABB_SLAB_TOLERANCE_MM
        val slabZ = intersectAxisSlab(ray.origin.z, ray.direction.z, minZ, maxZ, tMin, tMax) ?: return null
        tMin = slabZ.first

        return tMin
    }

    /**
     * Exact Möller–Trumbore ray-triangle intersection test.
     * When [frontFacingOnly] is true, back-facing triangles (`ray.direction.dot(outwardNormal) >= 0`)
     * are culled so shared edges never tie-break to hidden rear faces during Lay Flat picking.
     */
    fun intersectTriangleMoellerTrumbore(ray: Ray3D, triangle: Triangle, frontFacingOnly: Boolean = true): Double? {
        val edge1 = triangle.v1 - triangle.v0
        val edge2 = triangle.v2 - triangle.v0
        val pVec = ray.direction.cross(edge2)
        val det = edge1.dot(pVec)

        val isInvalidDet =
            if (frontFacingOnly) {
                det <= MOELLER_DET_EPSILON
            } else {
                abs(det) <= MOELLER_DET_EPSILON
            }
        if (isInvalidDet) {
            return null
        }

        val invDet = 1.0 / det
        val tVec = ray.origin - triangle.v0
        val u = tVec.dot(pVec) * invDet
        if (u < -BARYCENTRIC_TOLERANCE || u > 1.0 + BARYCENTRIC_TOLERANCE) {
            return null
        }

        val qVec = tVec.cross(edge1)
        val v = ray.direction.dot(qVec) * invDet
        if (v < -BARYCENTRIC_TOLERANCE || u + v > 1.0 + BARYCENTRIC_TOLERANCE) {
            return null
        }

        val t = edge2.dot(qVec) * invDet
        return if (t >= MIN_HIT_DISTANCE_MM && t.isFinite()) t else null
    }

    private fun conservativeWorldBounds(obj: PlateObject): BoundingBox3 {
        val localBounds = obj.mesh.bounds
        val transform = obj.transform
        if (transform == Transform3D.IDENTITY) {
            return localBounds
        }
        val min = localBounds.min
        val max = localBounds.max
        val corners = ArrayList<Vec3>(BOX_CORNER_COUNT)
        corners += transform.applyTo(Vec3(min.x, min.y, min.z))
        corners += transform.applyTo(Vec3(max.x, min.y, min.z))
        corners += transform.applyTo(Vec3(min.x, max.y, min.z))
        corners += transform.applyTo(Vec3(max.x, max.y, min.z))
        corners += transform.applyTo(Vec3(min.x, min.y, max.z))
        corners += transform.applyTo(Vec3(max.x, min.y, max.z))
        corners += transform.applyTo(Vec3(min.x, max.y, max.z))
        corners += transform.applyTo(Vec3(max.x, max.y, max.z))
        return BoundingBox3.fromPoints(corners)
    }

    private fun intersectAxisSlab(
        originCoord: Double,
        dirCoord: Double,
        slabMin: Double,
        slabMax: Double,
        currentTMin: Double,
        currentTMax: Double,
    ): Pair<Double, Double>? {
        if (abs(dirCoord) <= PARALLEL_EPSILON) {
            return if (originCoord < slabMin || originCoord > slabMax) {
                null
            } else {
                currentTMin to currentTMax
            }
        }
        val invDir = 1.0 / dirCoord
        val t1 = (slabMin - originCoord) * invDir
        val t2 = (slabMax - originCoord) * invDir
        val axisNear = minOf(t1, t2)
        val axisFar = maxOf(t1, t2)

        val nextTMin = maxOf(currentTMin, axisNear)
        val nextTMax = minOf(currentTMax, axisFar)
        return if (nextTMin <= nextTMax) nextTMin to nextTMax else null
    }
}
