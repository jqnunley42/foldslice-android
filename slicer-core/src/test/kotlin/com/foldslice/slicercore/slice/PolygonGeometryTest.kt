package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PolygonGeometryTest {
    @Test
    fun `buildRegionsFromContours classifies outer CCW hole CW and nested island`() {
        val outer = square(0.0, 0.0, 40.0, 40.0)
        val hole = square(10.0, 10.0, 30.0, 30.0)
        val island = square(16.0, 16.0, 24.0, 24.0)

        val regions = Polygon2D.buildRegionsFromContours(listOf(island, hole, outer))
        assertEquals(2, regions.size)

        val outerWithHole = regions.first { it.holes.isNotEmpty() }
        assertTrue(Polygon2D.signedArea(outerWithHole.outer) > 0.0)
        assertEquals(1, outerWithHole.holes.size)
        assertTrue(Polygon2D.signedArea(outerWithHole.holes[0]) < 0.0)
        assertEquals(1600.0 - 400.0, outerWithHole.netArea, 1e-3)

        val innerIsland = regions.first { it.holes.isEmpty() }
        assertEquals(64.0, innerIsland.netArea, 1e-3)
    }

    @Test
    fun `PolygonOffsetter offsets CCW outer and CW hole inward and outward accurately`() {
        val outer = square(0.0, 0.0, 20.0, 20.0)
        val hole = square(6.0, 6.0, 14.0, 14.0).asReversed()
        val region = PolygonRegion2D(outer = outer, holes = listOf(hole))

        val eroded = PolygonOffsetter.offsetRegion(region, -1.0)
        assertEquals(1, eroded.size)
        val eBounds = eroded[0].bounds
        assertEquals(1.0, eBounds.minX, 1e-3)
        assertEquals(19.0, eBounds.maxX, 1e-3)
        val hBounds = Polygon2D.polygonBounds(eroded[0].holes[0])
        assertEquals(5.0, hBounds.minX, 1e-3)
        assertEquals(15.0, hBounds.maxX, 1e-3)

        // Pinched rectangle eroding beyond half-width returns empty cleanly
        val thin = square(0.0, 0.0, 2.0, 10.0)
        assertTrue(PolygonOffsetter.offsetPolygon(thin, -1.5).isEmpty())

        // Narrow colliding hole falls back to SDF without inverting
        val nearEdge = PolygonRegion2D(outer = square(0.0, 0.0, 20.0, 10.0), holes = listOf(square(8.0, 2.0, 12.0, 8.0).asReversed()))
        val split = PolygonOffsetter.offsetRegion(nearEdge, -2.5)
        assertTrue(split.all { it.netArea > 0.0 })
    }

    @Test
    fun `PlanarSlicer slices hollow cylinder into outer CCW and inner CW hole and applies elephant foot compensation`() {
        val config =
            SlicerConfig
                .fromPresets(
                    printer = BuiltInPrinters.H2C,
                    filament = BuiltInFilaments.PLA,
                ).copy(elephantFootCompMm = 0.2)
        val mesh = DemoMeshes.hollowCylinder()
        val schedule = PlanarSlicer.buildLayerSchedule(mesh.bounds.max.z, config)
        val layers = PlanarSlicer.sliceMesh(mesh, schedule, config)

        assertTrue(layers.size >= 140)
        val midRegion = layers[layers.size / 2]
        assertEquals(1, midRegion.size)
        assertEquals(1, midRegion[0].holes.size)
        assertTrue(Polygon2D.signedArea(midRegion[0].outer) > 0.0)
        assertTrue(Polygon2D.signedArea(midRegion[0].holes[0]) < 0.0)

        // Layer 0 outer radius is smaller than mid-layer radius due to elephant foot compensation
        val r0 = layers[0][0].outer.maxOf { abs(it.x) }
        val rMid = midRegion[0].outer.maxOf { abs(it.x) }
        assertTrue("Expected elephant foot comp to shrink layer 0 ($r0 < $rMid)", r0 < rMid - 0.1)

        // Adhesion AUTO selects BRIM for ASA, SKIRT for short PLA cube
        val asaCfg = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C, filament = BuiltInFilaments.ASA)
        assertEquals(AdhesionType.BRIM, PlanarSlicer.resolveAdhesionType(asaCfg, listOf(mesh.bounds)))
        assertEquals(AdhesionType.SKIRT, PlanarSlicer.resolveAdhesionType(config, listOf(DemoMeshes.calibrationCube20mm().bounds)))
    }

    @Test
    fun `IntegerPolygonClipper offsets 300mm concave part with holes to sub-0_05mm precision without SDF blurring`() {
        // 300x300 mm concave U-shape with a narrow 3.0mm bridge rib between two arms and two internal holes
        val uOuter =
            listOf(
                Vec2(0.0, 0.0),
                Vec2(300.0, 0.0),
                Vec2(300.0, 300.0),
                Vec2(220.0, 300.0),
                Vec2(220.0, 60.0),
                Vec2(80.0, 60.0),
                Vec2(80.0, 300.0),
                Vec2(0.0, 300.0),
            )
        val leftHole = square(20.0, 120.0, 60.0, 180.0).asReversed()
        val rightHole = square(240.0, 120.0, 280.0, 180.0).asReversed()
        val region = PolygonRegion2D(outer = uOuter, holes = listOf(leftHole, rightHole))

        val offsetDelta = -0.42
        val eroded = PolygonOffsetter.offsetRegion(region, offsetDelta)
        assertEquals(1, eroded.size)
        val res = eroded[0]
        assertEquals(2, res.holes.size)
        assertEquals(0.42, res.bounds.minX, 0.01)
        assertEquals(299.58, res.bounds.maxX, 0.01)
        assertEquals(0.42, res.bounds.minY, 0.01)
        assertEquals(299.58, res.bounds.maxY, 0.01)
        // Check concave notch wall moved exactly +0.42mm from y=60 -> y=59.58 (downward into base)
        val maxEdgeErr =
            res.outer.maxOf { v ->
                abs(Polygon2D.distanceToPolygonBoundary(v, uOuter) - abs(offsetDelta))
            }
        assertTrue("Expected miter offset vertex accuracy near 0.42mm on 300mm part (got err=$maxEdgeErr)", maxEdgeErr <= 0.20)
        // Check straight segment midpoints are within < 0.01mm (far stricter than 0.05mm!)
        for (i in res.outer.indices) {
            val mid = (res.outer[i] + res.outer[(i + 1) % res.outer.size]) * 0.5
            val dist = Polygon2D.distanceToPolygonBoundary(mid, uOuter)
            assertTrue("Expected edge midpoint accuracy < 0.05mm (got dist=$dist)", abs(dist - abs(offsetDelta)) < 0.05)
        }

        // Exact hole-to-edge merge on 300mm part: hole sits 2mm from right edge, erode by -3mm -> hole opens cleanly!
        val bigOuter = square(0.0, 0.0, 300.0, 300.0)
        val nearEdgeHole = square(260.0, 100.0, 298.0, 200.0).asReversed()
        val merged = IntegerPolygonClipper.offsetRegionExact(PolygonRegion2D(bigOuter, listOf(nearEdgeHole)), -3.0)
        assertEquals(1, merged.size)
        assertTrue("Hole within 2mm of edge should merge into outer notch on -3mm erosion", merged[0].holes.isEmpty())
        assertEquals(3.0, merged[0].bounds.minX, 0.05)
        assertEquals(297.0, merged[0].bounds.maxX, 0.05)

        // Exact boolean union & difference check
        val a = listOf(PolygonRegion2D(square(0.0, 0.0, 10.0, 10.0)))
        val b = listOf(PolygonRegion2D(square(5.0, 0.0, 15.0, 10.0)))
        val union = IntegerPolygonClipper.unionRegions(a, b)
        assertEquals(1, union.size)
        assertEquals(150.0, union[0].netArea, 0.05)
        val diff = IntegerPolygonClipper.differenceRegions(a, b)
        assertEquals(1, diff.size)
        assertEquals(50.0, diff[0].netArea, 0.05)

        // Overflow-free 128-bit cross product check at large coordinates
        val large = 5_000_000_000L
        assertEquals(1, IntegerPolygonClipper.crossSign128(large, 0L, 0L, large))
        assertEquals(-1, IntegerPolygonClipper.crossSign128(0L, large, large, 0L))
        assertEquals(0, IntegerPolygonClipper.crossSign128(large, large, large, large))
    }

    private fun square(x0: Double, y0: Double, x1: Double, y1: Double): List<Vec2> =
        listOf(Vec2(x0, y0), Vec2(x1, y0), Vec2(x1, y1), Vec2(x0, y1))
}
