package com.foldslice.slicercore.transform

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

class MeshTransformTest {
    @Test
    fun `translate rotate90 scalePercent dropToBed and centerOnPlate behave accurately`() {
        val base = PlateObject(id = "c1", name = "Cube", mesh = DemoMeshes.calibrationCube20mm())
        val moved = MeshTransformOps.translate(base, 10.0, 20.0, 15.0)
        assertEquals(15.0, moved.worldBounds().min.z, 1e-6)

        val dropped = MeshTransformOps.dropToBed(moved)
        assertEquals(0.0, dropped.worldBounds().min.z, 1e-6)

        val scaled = MeshTransformOps.scalePercent(dropped, 150.0, 100.0, 50.0)
        assertEquals(30.0, scaled.worldBounds().sizeX, 1e-5)
        assertEquals(20.0, scaled.worldBounds().sizeY, 1e-5)
        assertEquals(10.0, scaled.worldBounds().sizeZ, 1e-5)

        val rotated = MeshTransformOps.rotate90(scaled, RotationAxis.Z)
        assertEquals(20.0, rotated.worldBounds().sizeX, 1e-4)
        assertEquals(30.0, rotated.worldBounds().sizeY, 1e-4)

        val centered = MeshTransformOps.centerOnPlate(rotated, BuiltInPrinters.H2C, HotendMode.DUAL)
        val dualBounds = BuiltInPrinters.H2C.effectivePrintableBounds(HotendMode.DUAL)
        assertEquals(dualBounds.center.x, centered.worldBounds().center.x, 1e-4)
        assertEquals(dualBounds.center.y, centered.worldBounds().center.y, 1e-4)
    }

    @Test
    fun `layFlatOnFace aligns tilted face normal to negative Z and drops min Z to zero`() {
        val arch = DemoMeshes.overhangTestArch()
        val slopeIndex =
            arch.triangles.indexOfFirst { tri ->
                val nz = tri.unitNormal.z
                nz < -0.68 && nz > -0.73 // ~45 deg overhang slope
            }
        assertTrue("Expected a 45-degree slope face on overhangTestArch", slopeIndex >= 0)

        val obj =
            PlateObject(
                id = "arch",
                name = "Arch",
                mesh = arch,
                transform =
                Transform3D(
                    translationX = 120.0,
                    translationY = 120.0,
                    translationZ = 18.0,
                    rotationXDeg = 12.0,
                    rotationZDeg = 27.0,
                ),
            )
        val flattened = MeshTransformOps.layFlatOnFace(obj, slopeIndex)
        val finalNormal = flattened.transformedMesh().triangles[slopeIndex].unitNormal
        assertEquals(0.0, finalNormal.x, 1e-4)
        assertEquals(0.0, finalNormal.y, 1e-4)
        assertEquals(-1.0, finalNormal.z, 1e-4)
        assertEquals(0.0, flattened.worldBounds().min.z, 1e-4)

        // Verify dot product with (0, 0, -1) is 1 within 1e-4
        assertEquals(1.0, finalNormal.dot(Vec3(0.0, 0.0, -1.0)), 1e-4)

        // Auto lay flat on a tilted cube lays it flat on one of its 6 orthogonal faces
        val tiltedCube =
            PlateObject(
                id = "tc",
                name = "TiltedCube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(rotationXDeg = 35.0, rotationYDeg = 20.0, translationZ = 12.0),
            )
        val autoFlat = MeshTransformOps.autoLayFlat(tiltedCube)
        assertEquals(0.0, autoFlat.worldBounds().min.z, 1e-4)
        assertEquals(20.0, autoFlat.worldBounds().sizeZ, 1e-3)
    }

    @Test
    fun `layFlatOnFace aligns face normal to negative Z under positive and reflected non-uniform scale`() {
        val arch = DemoMeshes.overhangTestArch()
        val slopeIndex =
            arch.triangles.indexOfFirst { tri ->
                val nz = tri.unitNormal.z
                nz < -0.68 && nz > -0.73
            }
        assertTrue("Expected a 45-degree slope face on overhangTestArch", slopeIndex >= 0)

        for (scale in listOf(Triple(100.0, 150.0, 80.0), Triple(-100.0, 150.0, 80.0))) {
            val obj =
                PlateObject(
                    id = "scaled-arch",
                    name = "ScaledArch",
                    mesh = arch,
                    transform =
                    Transform3D(
                        translationX = 120.0,
                        translationY = 120.0,
                        translationZ = 18.0,
                        rotationXDeg = 12.0,
                        rotationYDeg = 15.0,
                        rotationZDeg = 27.0,
                        scaleXPercent = scale.first,
                        scaleYPercent = scale.second,
                        scaleZPercent = scale.third,
                    ),
                )
            val flattened = MeshTransformOps.layFlatOnFace(obj, slopeIndex)
            val finalNormal = flattened.transformedMesh().triangles[slopeIndex].unitNormal
            assertEquals("scale=$scale nx", 0.0, finalNormal.x, 1e-4)
            assertEquals("scale=$scale ny", 0.0, finalNormal.y, 1e-4)
            assertEquals("scale=$scale nz", -1.0, finalNormal.z, 1e-4)
            assertEquals("scale=$scale minZ", 0.0, flattened.worldBounds().min.z, 1e-4)
        }
    }

    @Test
    fun `AutoArranger packs objects inside H2C dual overlap bounds without overlap and rejects overflow`() {
        val cube = DemoMeshes.calibrationCube20mm()
        val objects =
            (1..6).map { i ->
                PlateObject(
                    id = "c$i",
                    name = "Cube $i",
                    mesh = MeshTransformOps.scalePercent(PlateObject("tmp", "tmp", cube), 150.0).transformedMesh(),
                    transform = Transform3D(translationZ = 10.0),
                )
            }
        val arranged = AutoArranger.arrange(objects, BuiltInPrinters.H2C, HotendMode.DUAL, spacingMm = 5.0)
        val dualBounds = BuiltInPrinters.H2C.effectivePrintableBounds(HotendMode.DUAL)
        assertEquals(objects.size, arranged.size)

        for (obj in arranged) {
            val b = obj.worldBounds()
            assertTrue("Object outside H2C dual bounds: $b vs $dualBounds", b.isWithin(dualBounds, 1e-3))
            assertEquals(0.0, b.min.z, 1e-4)
        }

        // Verify pairwise non-overlap with spacing
        for (i in arranged.indices) {
            for (j in i + 1 until arranged.size) {
                val bi = arranged[i].worldBounds()
                val bj = arranged[j].worldBounds()
                val separatedX = bi.max.x + 4.9 <= bj.min.x || bj.max.x + 4.9 <= bi.min.x
                val separatedY = bi.max.y + 4.9 <= bj.min.y || bj.max.y + 4.9 <= bi.min.y
                assertTrue("Objects $i and $j overlap or violate spacing: $bi vs $bj", separatedX || separatedY)
            }
        }

        // Overflow on A1 Mini (180x180)
        val giant =
            PlateObject(
                id = "big",
                name = "GiantCube",
                mesh = cube,
                transform = Transform3D(scaleXPercent = 500.0, scaleYPercent = 500.0, scaleZPercent = 100.0),
            ) // 100x100
        val tooMany = (1..5).map { idx -> giant.copy(id = "big-$idx", name = "Giant $idx") }
        try {
            AutoArranger.arrange(tooMany, BuiltInPrinters.A1_MINI, HotendMode.SINGLE, spacingMm = 4.0)
            fail("Expected OutOfPrintableBounds when packing 5 100x100 objects onto 180x180 plate")
        } catch (ex: SlicerException.OutOfPrintableBounds) {
            assertTrue(abs(ex.message.orEmpty().length) > 0)
        }
    }

    @Test
    fun `setAxisRotationDeg applies decimal rotation normalizes angles and preserves XY center`() {
        val cube =
            PlateObject(
                id = "rot-cube",
                name = "Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 140.0, translationY = 160.0),
            )
        val beforeCenter = cube.worldBounds().center
        val rotX = MeshTransformOps.dropToBed(MeshTransformOps.setAxisRotationDeg(cube, RotationAxis.X, 37.5))
        assertEquals(37.5, rotX.transform.rotationXDeg, 1e-6)
        assertEquals(beforeCenter.x, rotX.worldBounds().center.x, 1e-4)
        assertEquals(beforeCenter.y, rotX.worldBounds().center.y, 1e-4)
        assertEquals(0.0, rotX.worldBounds().min.z, 1e-4)

        val rotZ = MeshTransformOps.setAxisRotationDeg(rotX, RotationAxis.Z, 270.0)
        assertEquals(-90.0, rotZ.transform.rotationZDeg, 1e-6)
    }
}
