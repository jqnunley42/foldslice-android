package com.foldslice.viewport3d.math

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class OrbitCameraTest {
    @Test
    fun fitToPrinterH2CCentersTargetAndUsesIsometricPose() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)

        assertEquals(162.5, camera.target.x, EPSILON)
        assertEquals(160.0, camera.target.y, EPSILON)
        assertEquals(0.0, camera.target.z, EPSILON)
        assertEquals(OrbitCamera.DEFAULT_ISOMETRIC_AZIMUTH_RAD, camera.azimuthRad, EPSILON)
        assertEquals(OrbitCamera.DEFAULT_ISOMETRIC_ELEVATION_RAD, camera.elevationRad, EPSILON)
        assertTrue(camera.distanceMm in OrbitCamera.MIN_DISTANCE_MM..OrbitCamera.MAX_DISTANCE_MM)

        val eye = camera.eyePosition()
        assertTrue(eye.isFinite)
        assertEquals(camera.distanceMm, eye.distanceTo(camera.target), 1e-4)
        assertTrue("Expected eye above plate", eye.z > 0.0)
    }

    @Test
    fun fitToPrinterA1MiniCentersTargetAndFramesCloserThanH2C() {
        val h2cCamera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)
        val a1MiniCamera = OrbitCamera(initialPrinter = BuiltInPrinters.A1_MINI)

        assertEquals(90.0, a1MiniCamera.target.x, EPSILON)
        assertEquals(90.0, a1MiniCamera.target.y, EPSILON)
        assertEquals(0.0, a1MiniCamera.target.z, EPSILON)
        assertTrue(a1MiniCamera.distanceMm in OrbitCamera.MIN_DISTANCE_MM..OrbitCamera.MAX_DISTANCE_MM)
        assertTrue("A1 Mini should frame closer than H2C", a1MiniCamera.distanceMm < h2cCamera.distanceMm)
    }

    @Test
    fun orbitClampsElevationAndWrapsAzimuthAndIgnoresNonFiniteDeltas() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)

        camera.orbit(deltaAzimuthRad = 4.0 * PI, deltaElevationRad = Math.toRadians(120.0))
        assertEquals(OrbitCamera.MAX_ELEVATION_RAD, camera.elevationRad, EPSILON)
        assertTrue(camera.azimuthRad in -PI..PI)

        camera.orbit(deltaAzimuthRad = -5.0 * PI, deltaElevationRad = Math.toRadians(-180.0))
        assertEquals(OrbitCamera.MIN_ELEVATION_RAD, camera.elevationRad, EPSILON)
        assertTrue(camera.azimuthRad in -PI..PI)

        val savedAz = camera.azimuthRad
        val savedEl = camera.elevationRad
        camera.orbit(Double.NaN, Double.POSITIVE_INFINITY)
        assertEquals(savedAz, camera.azimuthRad, EPSILON)
        assertEquals(savedEl, camera.elevationRad, EPSILON)
    }

    @Test
    fun zoomClampsStrictlyToMinAndMaxDistanceAndIgnoresInvalidScales() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)

        repeat(20) { camera.zoom(10.0) }
        assertEquals(OrbitCamera.MIN_DISTANCE_MM, camera.distanceMm, EPSILON)

        repeat(20) { camera.zoom(0.1) }
        assertEquals(OrbitCamera.MAX_DISTANCE_MM, camera.distanceMm, EPSILON)

        val before = camera.distanceMm
        camera.zoom(0.0)
        camera.zoom(-2.0)
        camera.zoom(Double.NaN)
        assertEquals(before, camera.distanceMm, EPSILON)
    }

    @Test
    fun panOnPlateMovesXYWhilePreservingZAndHandlesDegenerateViewport() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.H2C)
        val initialTarget = camera.target

        camera.panOnPlate(deltaScreenX = 120.0f, deltaScreenY = -80.0f, viewportWidth = 1080, viewportHeight = 2200)
        assertTrue(camera.target != initialTarget)
        assertEquals(initialTarget.z, camera.target.z, EPSILON)
        assertTrue(camera.target.isFinite)

        val afterPan = camera.target
        camera.panOnPlate(deltaScreenX = 50.0f, deltaScreenY = 50.0f, viewportWidth = 0, viewportHeight = 0)
        camera.panOnPlate(deltaScreenX = Float.NaN, deltaScreenY = 10.0f, viewportWidth = 1080, viewportHeight = 1080)
        assertEquals(afterPan, camera.target)
    }

    @Test
    fun setPoseEnforcesAllSafetyClamps() {
        val camera = OrbitCamera(initialPrinter = BuiltInPrinters.A1_MINI)
        camera.setPose(
            azimuthRad = 3.5 * PI,
            elevationRad = Math.toRadians(0.5),
            distanceMm = 1.0,
            target = Vec3(10.0, 20.0, 30.0),
        )
        assertTrue(camera.azimuthRad in -PI..PI)
        assertEquals(OrbitCamera.MIN_ELEVATION_RAD, camera.elevationRad, EPSILON)
        assertEquals(OrbitCamera.MIN_DISTANCE_MM, camera.distanceMm, EPSILON)
        assertEquals(Vec3(10.0, 20.0, 30.0), camera.target)

        camera.setPose(
            elevationRad = Math.toRadians(95.0),
            distanceMm = 9999.0,
        )
        assertEquals(OrbitCamera.MAX_ELEVATION_RAD, camera.elevationRad, EPSILON)
        assertEquals(OrbitCamera.MAX_DISTANCE_MM, camera.distanceMm, EPSILON)
    }

    @Test
    fun matricesRemainFiniteAndInvertibleAcrossPrintersAndFoldableAspects() {
        val printers = listOf(BuiltInPrinters.H2C, BuiltInPrinters.A1_MINI)
        val aspects = floatArrayOf(0.45f, 1.0f, 1.78f, 2.2f, Float.NaN, 0.0f)

        for (printer in printers) {
            val camera = OrbitCamera(initialPrinter = printer)
            val poses =
                listOf(
                    Triple(OrbitCamera.DEFAULT_ISOMETRIC_AZIMUTH_RAD, OrbitCamera.DEFAULT_ISOMETRIC_ELEVATION_RAD, camera.distanceMm),
                    Triple(0.0, OrbitCamera.MIN_ELEVATION_RAD, OrbitCamera.MIN_DISTANCE_MM),
                    Triple(PI, OrbitCamera.MAX_ELEVATION_RAD, OrbitCamera.MAX_DISTANCE_MM),
                )
            for ((az, el, dist) in poses) {
                camera.setPose(azimuthRad = az, elevationRad = el, distanceMm = dist)
                val view = camera.viewMatrix()
                assertTrue("View matrix must be finite", Mat4.isFiniteMatrix(view))
                assertInvertibleToIdentity(view, tolerance = 1e-4)

                for (aspect in aspects) {
                    val proj = camera.projectionMatrix(aspect)
                    val viewProj = camera.viewProjectionMatrix(aspect)
                    assertTrue("Projection matrix must be finite", Mat4.isFiniteMatrix(proj))
                    assertTrue("ViewProjection matrix must be finite", Mat4.isFiniteMatrix(viewProj))
                    assertInvertibleToIdentity(proj, tolerance = 1e-3)
                    assertInvertibleToIdentity(viewProj, tolerance = 1e-2)
                }
            }
        }
    }

    @Test
    fun normalMatrix3x3PreservesOrthogonalityUnderNonUniformScale() {
        val model = Mat4.identity()
        model[0] = 2.0f // scale X by 2
        model[5] = 0.5f // scale Y by 0.5
        model[10] = 1.0f // scale Z by 1

        val normalMat = Mat4.normalMatrix3x3(model)
        val localTangent = Vec3(1.0, 1.0, 0.0)
        val localNormal = Vec3(1.0, -1.0, 0.0).normalized()

        val worldTangent = Vec3(localTangent.x * 2.0, localTangent.y * 0.5, localTangent.z)
        val worldNormal =
            Vec3(
                normalMat[0] * localNormal.x + normalMat[3] * localNormal.y + normalMat[6] * localNormal.z,
                normalMat[1] * localNormal.x + normalMat[4] * localNormal.y + normalMat[7] * localNormal.z,
                normalMat[2] * localNormal.x + normalMat[5] * localNormal.y + normalMat[8] * localNormal.z,
            ).normalized()

        assertEquals(0.0, worldTangent.dot(worldNormal), 1e-5)
    }

    private fun assertInvertibleToIdentity(
        matrix: FloatArray,
        tolerance: Double,
    ) {
        val inv = Mat4.invert(matrix)
        assertNotNull("Expected matrix to be invertible", inv)
        val product = Mat4.multiply(matrix, checkNotNull(inv))
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                val expected = if (col == row) 1.0f else 0.0f
                val actual = product[col * 4 + row]
                assertTrue(
                    "Expected M*inv[$row,$col]=$expected, got $actual",
                    abs(actual - expected) <= tolerance,
                )
            }
        }
    }

    companion object {
        private const val EPSILON: Double = 1e-6
    }
}
