package com.foldslice.slicercore.engine

import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class FoldSliceBenchmarkTest {
    private val engine = FoldSliceEngine()

    @Test
    fun `slices 50k+ triangle watertight torus at 0_16mm within 25s and under 48MB retained heap`() {
        // 160 * 160 * 2 = 51,200 triangles watertight closed-manifold torus resting on Z=0
        val mesh = buildWatertightTorus(majorSegments = 160, minorSegments = 160, majorRadiusMm = 28.0, minorRadiusMm = 10.0)
        assertTrue("Expected >= 50,000 triangles, got ${mesh.triangleCount}", mesh.triangleCount >= 50_000)

        val printer = BuiltInPrinters.H2C
        val obj = PlateObject("torus", "BenchmarkTorus", mesh, printer.defaultSpawnTransform())
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    layerHeightMm = 0.16,
                ).copy(infillPattern = InfillPattern.GYROID, infillDensityPercent = 15)

        val startNanos = System.nanoTime()
        val plate = engine.slice("Benchmark50k", listOf(obj), config)
        val elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0

        try {
            val retainedMb = estimateRetainedPlateBytes(plate) / (1024.0 * 1024.0)
            assertTrue("Expected > 100 layers at 0.16mm, got ${plate.toolpathBuffer.layerCount}", plate.toolpathBuffer.layerCount > 100)
            assertTrue("Expected toolpath segments", plate.toolpathBuffer.segmentCount > 10_000)
            assertTrue("Expected non-empty G-code file on disk", plate.gcodeFile.length() > 100_000L)
            assertEquals(32, plate.gcodeMd5Uppercase.length)
            assertTrue("Expected wall-clock < 25s, took ${elapsedSec}s", elapsedSec < 25.0)
            assertTrue("Expected retained SlicedPlate buffer footprint < 48MB, got ${retainedMb}MB", retainedMb < 48.0)
        } finally {
            plate.deleteGcodeFile()
        }
    }

    private fun estimateRetainedPlateBytes(plate: SlicedPlate): Long {
        val buf = plate.toolpathBuffer
        val arrayBytes =
            buf.endpointsMm.size * 4L +
                buf.moveTypes.size.toLong() +
                buf.feedratesMmPerS.size * 4L +
                buf.volumetricFlowsMm3PerS.size * 4L +
                buf.amsSlots1Based.size.toLong() +
                buf.layerEndSegmentExclusive.size * 4L +
                plate.layerHeightsMm.size * 4L
        return arrayBytes + 64L * 1024L
    }

    private fun buildWatertightTorus(majorSegments: Int, minorSegments: Int, majorRadiusMm: Double, minorRadiusMm: Double): Mesh3D {
        val rings =
            Array(majorSegments) { i ->
                val u = 2.0 * PI * i.toDouble() / majorSegments.toDouble()
                val cosU = cos(u)
                val sinU = sin(u)
                Array(minorSegments) { j ->
                    val v = 2.0 * PI * j.toDouble() / minorSegments.toDouble()
                    val r = majorRadiusMm + minorRadiusMm * cos(v)
                    Vec3(
                        x = r * cosU,
                        y = r * sinU,
                        z = minorRadiusMm + minorRadiusMm * sin(v),
                    )
                }
            }
        val triangles = ArrayList<Triangle>(majorSegments * minorSegments * 2)
        for (i in 0 until majorSegments) {
            val nextI = (i + 1) % majorSegments
            for (j in 0 until minorSegments) {
                val nextJ = (j + 1) % minorSegments
                val p00 = rings[i][j]
                val p10 = rings[nextI][j]
                val p11 = rings[nextI][nextJ]
                val p01 = rings[i][nextJ]
                triangles += Triangle(p00, p10, p11)
                triangles += Triangle(p00, p11, p01)
            }
        }
        return Mesh3D(name = "Benchmark Torus 51k", triangles = triangles)
    }
}
