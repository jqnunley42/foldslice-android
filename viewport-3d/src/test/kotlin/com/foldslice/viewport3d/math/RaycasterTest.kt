package com.foldslice.viewport3d.math

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RaycasterTest {
    @Test
    fun screenToWorldRayCenterHits20mmCubeAndReturnsValidNormal() {
        val center = Vec3(162.5, 160.0, 10.0)
        val cube =
            PlateObject(
                id = "cube-center",
                name = "Center Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = center.x, translationY = center.y, translationZ = 0.0),
            )

        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)
        camera.setPose(target = center)
        val vp = camera.viewProjectionMatrix(aspectRatio = 1.0f)

        val ray =
            Raycaster.screenToWorldRay(
                touchX = 500.0f,
                touchY = 500.0f,
                viewportWidth = 1000,
                viewportHeight = 1000,
                viewProjectionMatrix = vp,
            )
        val hit = Raycaster.pickObject(ray, listOf(cube))

        assertNotNull("Expected center screen ray to hit cube", hit)
        val resolved = checkNotNull(hit)
        assertEquals("cube-center", resolved.objectId)
        assertTrue(resolved.distanceMm > 0.0)
        assertTrue(resolved.triangleIndex in cube.mesh.triangles.indices)
        assertTrue("Hit normal must face toward ray", resolved.worldNormal.dot(ray.direction) < 0.0)
    }

    @Test
    fun rayMissingCubeReturnsNull() {
        val cube =
            PlateObject(
                id = "cube-1",
                name = "Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 100.0, translationY = 100.0, translationZ = 0.0),
            )

        val missRay = Ray3D(origin = Vec3(250.0, 250.0, 100.0), direction = Vec3(0.0, 0.0, -1.0))
        assertNull(Raycaster.pickObject(missRay, listOf(cube)))
        assertNull(Raycaster.pickObject(missRay, emptyList()))
    }

    @Test
    fun pickObjectReturnsClosestObjectAlongSharedRay() {
        val farCube =
            PlateObject(
                id = "far-cube",
                name = "Far Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 100.0, translationY = 100.0, translationZ = 0.0),
            )
        val nearCube =
            PlateObject(
                id = "near-cube",
                name = "Near Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 100.0, translationY = 100.0, translationZ = 40.0),
            )

        val rayFromAbove = Ray3D(origin = Vec3(100.0, 100.0, 120.0), direction = Vec3(0.0, 0.0, -1.0))
        // Place far cube first to verify ordering independence
        val hit = Raycaster.pickObject(rayFromAbove, listOf(farCube, nearCube))

        assertNotNull(hit)
        val resolved = checkNotNull(hit)
        assertEquals("near-cube", resolved.objectId)
        assertEquals(60.0, resolved.distanceMm, 1e-4)
        assertEquals(1.0, resolved.worldNormal.z, 1e-5)
    }

    @Test
    fun layFlatFacePickingIdentifiesTopFrontRightFacesAccurately() {
        val cube =
            PlateObject(
                id = "layflat-cube",
                name = "Lay Flat Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 50.0, translationY = 50.0, translationZ = 0.0),
            )

        val topRay = Ray3D(origin = Vec3(50.0, 50.0, 80.0), direction = Vec3(0.0, 0.0, -1.0))
        val topHit = checkNotNull(Raycaster.pickObject(topRay, listOf(cube)))
        assertEquals("layflat-cube", topHit.objectId)
        assertEquals(Vec3(0.0, 0.0, 1.0), topHit.worldNormal)
        assertEquals(cube.transformedMesh().triangles[topHit.triangleIndex].unitNormal, topHit.worldNormal)

        val frontRay = Ray3D(origin = Vec3(50.0, -20.0, 10.0), direction = Vec3(0.0, 1.0, 0.0))
        val frontHit = checkNotNull(Raycaster.pickObject(frontRay, listOf(cube)))
        assertEquals("layflat-cube", frontHit.objectId)
        assertEquals(0.0, frontHit.worldNormal.x, 1e-5)
        assertEquals(-1.0, frontHit.worldNormal.y, 1e-5)
        assertEquals(0.0, frontHit.worldNormal.z, 1e-5)
        assertEquals(cube.transformedMesh().triangles[frontHit.triangleIndex].unitNormal, frontHit.worldNormal)

        val rightRay = Ray3D(origin = Vec3(120.0, 50.0, 10.0), direction = Vec3(-1.0, 0.0, 0.0))
        val rightHit = checkNotNull(Raycaster.pickObject(rightRay, listOf(cube)))
        assertEquals("layflat-cube", rightHit.objectId)
        assertEquals(1.0, rightHit.worldNormal.x, 1e-5)
        assertEquals(0.0, rightHit.worldNormal.y, 1e-5)
        assertEquals(0.0, rightHit.worldNormal.z, 1e-5)
        assertEquals(cube.transformedMesh().triangles[rightHit.triangleIndex].unitNormal, rightHit.worldNormal)
    }

    @Test
    fun layFlatFacePickingHitsTiltedDownwardOverhangFaceOnArch() {
        val arch =
            PlateObject(
                id = "arch",
                name = "Overhang Arch",
                mesh = DemoMeshes.overhangTestArch(),
                transform = Transform3D(translationX = 160.0, translationY = 160.0, translationZ = 0.0),
            )
        val worldMesh = arch.transformedMesh()
        val steepOverhangEntry =
            worldMesh.triangles.withIndex().firstOrNull { (_, tri) ->
                tri.centroid.z > 10.0 && tri.unitNormal.z < -0.5 && tri.unitNormal.z > -0.95
            }
        assertNotNull("Expected tilted overhang face in arch fixture", steepOverhangEntry)
        val target = checkNotNull(steepOverhangEntry)
        val targetNormal = target.value.unitNormal
        val targetCentroid = target.value.centroid

        // Cast directly along the face normal from outside the tilted underside
        val rayOrigin = targetCentroid + targetNormal * 4.0
        val ray = Ray3D(origin = rayOrigin, direction = -targetNormal)
        val hit = Raycaster.pickObject(ray, listOf(arch))

        assertNotNull("Expected ray to pick tilted overhang face", hit)
        val resolved = checkNotNull(hit)
        assertEquals("arch", resolved.objectId)
        assertEquals(target.index, resolved.triangleIndex)
        assertTrue("Picked overhang face must point downward", resolved.worldNormal.z < -0.5)
        assertEquals(targetNormal.x, resolved.worldNormal.x, 1e-5)
        assertEquals(targetNormal.y, resolved.worldNormal.y, 1e-5)
        assertEquals(targetNormal.z, resolved.worldNormal.z, 1e-5)
    }

    @Test
    fun projectedWorldPointUnprojectsBackToOriginalPointAlongRay() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)
        val vp = camera.viewProjectionMatrix(aspectRatio = 1.6f)
        val targetWorld = Vec3(185.0, 140.0, 22.0)

        val ndc = checkNotNull(Mat4.projectWorldToNdc(vp, targetWorld))
        val screenW = 1600
        val screenH = 1000
        val touchX = ((ndc.x + 1.0) * 0.5 * screenW).toFloat()
        val touchY = ((1.0 - ndc.y) * 0.5 * screenH).toFloat()

        val ray = Raycaster.screenToWorldRay(touchX, touchY, screenW, screenH, vp)
        val toPoint = targetWorld - ray.origin
        val projection = toPoint.dot(ray.direction)
        val closestOnRay = ray.origin + ray.direction * projection
        val distanceMm = closestOnRay.distanceTo(targetWorld)

        assertTrue("Expected unprojected ray to pass through world point (dist=$distanceMm)", abs(distanceMm) < 1e-2)
    }

    @Test
    fun intersectPlatePlaneZ0HitsForwardForDownwardAndAngledRays() {
        val straightDown = Ray3D(origin = Vec3(120.0, 80.0, 50.0), direction = Vec3(0.0, 0.0, -1.0))
        val straightHit = checkNotNull(Raycaster.intersectPlatePlaneZ0(straightDown))
        assertEquals(120.0, straightHit.x, 1e-6)
        assertEquals(80.0, straightHit.y, 1e-6)

        val angled = Ray3D(origin = Vec3(10.0, 20.0, 30.0), direction = Vec3(1.0, 2.0, -3.0))
        val angledHit = checkNotNull(Raycaster.intersectPlatePlaneZ0(angled))
        assertEquals(20.0, angledHit.x, 1e-6)
        assertEquals(40.0, angledHit.y, 1e-6)

        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)
        val vp = camera.viewProjectionMatrix(aspectRatio = 1.5f)
        val targetOnPlate = Vec3(210.0, 130.0, 0.0)
        val ndc = checkNotNull(Mat4.projectWorldToNdc(vp, targetOnPlate))
        val ray =
            Raycaster.screenToWorldRay(
                touchX = ((ndc.x + 1.0) * 0.5 * 1500.0).toFloat(),
                touchY = ((1.0 - ndc.y) * 0.5 * 1000.0).toFloat(),
                viewportWidth = 1500,
                viewportHeight = 1000,
                viewProjectionMatrix = vp,
            )
        val projectedHit = checkNotNull(Raycaster.intersectPlatePlaneZ0(ray))
        assertEquals(targetOnPlate.x, projectedHit.x, 1e-2)
        assertEquals(targetOnPlate.y, projectedHit.y, 1e-2)
    }

    @Test
    fun intersectPlatePlaneZ0ReturnsNullForParallelUpwardOriginAndNonFiniteRays() {
        val parallelZero = Ray3D(origin = Vec3(50.0, 50.0, 20.0), direction = Vec3(1.0, 0.0, 0.0))
        val parallelTiny = Ray3D(origin = Vec3(50.0, 50.0, 20.0), direction = Vec3(1.0, 0.0, -1e-15))
        val upwardFromAbove = Ray3D(origin = Vec3(50.0, 50.0, 20.0), direction = Vec3(0.0, 0.0, 1.0))
        val onPlaneOrigin = Ray3D(origin = Vec3(50.0, 50.0, 0.0), direction = Vec3(0.0, 0.0, -1.0))
        val nonFinite = Ray3D(origin = Vec3(Double.NaN, 0.0, 10.0), direction = Vec3(0.0, 0.0, -1.0))

        assertNull(Raycaster.intersectPlatePlaneZ0(parallelZero))
        assertNull(Raycaster.intersectPlatePlaneZ0(parallelTiny))
        assertNull(Raycaster.intersectPlatePlaneZ0(upwardFromAbove))
        assertNull(Raycaster.intersectPlatePlaneZ0(onPlaneOrigin))
        assertNull(Raycaster.intersectPlatePlaneZ0(nonFinite))
    }

    @Test
    fun clampDraggedPlatePositionRestrictsCoordinatesToPrintableBoundsPlusMargin() {
        val printer = BuiltInPrinters.H2C
        val lowClamped = com.foldslice.viewport3d.gl.FoldSliceGlRenderer.clampDraggedPlatePosition(-999.0, -120.0, printer)
        assertEquals(-50.0, lowClamped.x, 1e-6)
        assertEquals(-50.0, lowClamped.y, 1e-6)

        val highClamped = com.foldslice.viewport3d.gl.FoldSliceGlRenderer.clampDraggedPlatePosition(999.0, 500.0, printer)
        assertEquals(printer.printableWidthMm + 50.0, highClamped.x, 1e-6)
        assertEquals(printer.printableDepthMm + 50.0, highClamped.y, 1e-6)

        val interior = com.foldslice.viewport3d.gl.FoldSliceGlRenderer.clampDraggedPlatePosition(120.0, 140.0, printer)
        assertEquals(120.0, interior.x, 1e-6)
        assertEquals(140.0, interior.y, 1e-6)
    }
}
