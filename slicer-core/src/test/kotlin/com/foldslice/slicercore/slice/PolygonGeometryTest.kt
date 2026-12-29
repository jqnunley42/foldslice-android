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

    private fun square(
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
    ): List<Vec2> = listOf(Vec2(x0, y0), Vec2(x1, y0), Vec2(x1, y1), Vec2(x0, y1))
}
