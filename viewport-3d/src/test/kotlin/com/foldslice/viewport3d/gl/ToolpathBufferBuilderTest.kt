package com.foldslice.viewport3d.gl

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.ToolpathBuffer
import com.foldslice.slicercore.model.ToolpathBufferAccumulator
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.viewport3d.ViewportThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolpathBufferBuilderTest {
    @Test
    fun buildPacksAllMoveTypesWithExpectedLegendColorsAndTravelAlpha() {
        val expectedHexByType =
            mapOf(
                MoveType.OUTER_WALL to 0xFF7043,
                MoveType.INNER_WALL to 0xFFCA28,
                MoveType.TOP_BOTTOM_SKIN to 0xEF5350,
                MoveType.SPARSE_INFILL to 0xAB47BC,
                MoveType.SUPPORT to 0x26A69A,
                MoveType.SKIRT_BRIM to 0x29B6F6,
                MoveType.PRIME_TOWER to 0xFFA726,
                MoveType.TRAVEL to 0x4DD0E1,
            )
        assertEquals(MoveType.entries.toSet(), expectedHexByType.keys)

        val accumulator = ToolpathBufferAccumulator()
        MoveType.entries.forEachIndexed { idx, moveType ->
            accumulator.addSegment(
                startX = idx.toFloat(),
                startY = 10.0f,
                startZ = 0.2f,
                endX = idx.toFloat() + 5.0f,
                endY = 20.0f,
                endZ = 0.2f,
                moveType = moveType,
                feedrateMmPerS = if (moveType == MoveType.TRAVEL) 400.0f else 60.0f,
                volumetricFlowMm3PerS = if (moveType == MoveType.TRAVEL) 0.0f else 12.0f,
                amsSlot1Based = 1,
            )
        }
        accumulator.finishLayer()
        val plate = makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f))

        val packed = ToolpathBufferBuilder.build(plate)
        assertEquals(ToolpathColorMode.FEATURE_TYPE, packed.colorMode)
        assertEquals(0.0f, packed.minMetricValue, EPSILON)
        assertEquals(0.0f, packed.maxMetricValue, EPSILON)
        assertEquals(MoveType.entries.size * 2, packed.totalVertexCount)
        assertEquals((MoveType.entries.size - 1) * 2, packed.totalNoTravelVertexCount)

        for ((idx, moveType) in MoveType.entries.withIndex()) {
            val baseOffset = idx * ToolpathBufferBuilder.FLOATS_PER_SEGMENT
            val expectedHex = checkNotNull(expectedHexByType[moveType])
            val expectedR = ((expectedHex shr 16) and 0xFF) / 255.0f
            val expectedG = ((expectedHex shr 8) and 0xFF) / 255.0f
            val expectedB = (expectedHex and 0xFF) / 255.0f

            assertEquals(idx.toFloat(), packed.vertexData[baseOffset + 0], EPSILON)
            assertEquals(10.0f, packed.vertexData[baseOffset + 1], EPSILON)
            assertEquals(0.2f, packed.vertexData[baseOffset + 2], EPSILON)
            assertEquals(expectedR, packed.vertexData[baseOffset + 3], COLOR_EPSILON)
            assertEquals(expectedG, packed.vertexData[baseOffset + 4], COLOR_EPSILON)
            assertEquals(expectedB, packed.vertexData[baseOffset + 5], COLOR_EPSILON)

            val alpha = packed.vertexData[baseOffset + 6]
            if (moveType == MoveType.TRAVEL) {
                assertTrue("Expected TRAVEL alpha translucent (< 1.0), got $alpha", alpha > 0.0f && alpha < 1.0f)
            } else {
                assertEquals(1.0f, alpha, EPSILON)
            }

            // End vertex must carry matching RGBA
            assertEquals(expectedR, packed.vertexData[baseOffset + 10], COLOR_EPSILON)
            assertEquals(expectedG, packed.vertexData[baseOffset + 11], COLOR_EPSILON)
            assertEquals(expectedB, packed.vertexData[baseOffset + 12], COLOR_EPSILON)
            assertEquals(alpha, packed.vertexData[baseOffset + 13], EPSILON)
        }
    }

    @Test
    fun layerEndVertexIndicesAreMonotonicAndFilterTravelAccurately() {
        val accumulator = ToolpathBufferAccumulator()
        // Layer 0: 2 segments (1 extrusion, 1 travel)
        addSimpleSegment(accumulator, 0f, 0.2f, MoveType.SKIRT_BRIM)
        addSimpleSegment(accumulator, 1f, 0.2f, MoveType.TRAVEL)
        accumulator.finishLayer()
        // Layer 1: empty
        accumulator.finishLayer()
        // Layer 2: 3 segments (2 extrusions, 1 travel)
        addSimpleSegment(accumulator, 0f, 0.6f, MoveType.OUTER_WALL)
        addSimpleSegment(accumulator, 1f, 0.6f, MoveType.TRAVEL)
        addSimpleSegment(accumulator, 2f, 0.6f, MoveType.SPARSE_INFILL)
        accumulator.finishLayer()

        val packed =
            ToolpathBufferBuilder.build(
                makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f, 0.2f, 0.2f)),
            )

        assertEquals(3, packed.layerEndVertexExclusive.size)
        assertEquals(3, packed.layerNoTravelEndVertexExclusive.size)

        // All moves: layer0=2 segs (4 verts), layer1=0 segs (4 verts), layer2=3 segs (10 verts)
        assertEquals(4, packed.layerEndVertexExclusive[0])
        assertEquals(4, packed.layerEndVertexExclusive[1])
        assertEquals(10, packed.layerEndVertexExclusive[2])

        // No travel: layer0=1 seg (2 verts), layer1=0 segs (2 verts), layer2=2 segs (6 verts)
        assertEquals(2, packed.layerNoTravelEndVertexExclusive[0])
        assertEquals(2, packed.layerNoTravelEndVertexExclusive[1])
        assertEquals(6, packed.layerNoTravelEndVertexExclusive[2])

        for (i in 1 until packed.layerEndVertexExclusive.size) {
            assertTrue(packed.layerEndVertexExclusive[i] >= packed.layerEndVertexExclusive[i - 1])
            assertTrue(packed.layerNoTravelEndVertexExclusive[i] >= packed.layerNoTravelEndVertexExclusive[i - 1])
        }

        // Verify start/end accessors and clamping
        assertEquals(0, packed.endVertexForLayer(-1, includeTravel = true))
        assertEquals(0, packed.startVertexForLayer(0, includeTravel = true))
        assertEquals(4, packed.startVertexForLayer(2, includeTravel = true))
        assertEquals(10, packed.endVertexForLayer(99, includeTravel = true))
        assertEquals(2, packed.startVertexForLayer(2, includeTravel = false))
        assertEquals(6, packed.endVertexForLayer(99, includeTravel = false))

        // Verify no TRAVEL color alpha leaks into no-travel buffer
        var offset = 0
        while (offset < packed.layerNoTravelVertexData.size) {
            assertEquals(1.0f, packed.layerNoTravelVertexData[offset + 6], EPSILON)
            offset += ToolpathBufferBuilder.FLOATS_PER_VERTEX
        }
    }

    @Test
    fun emptyPlateProducesEmptyPackedGeometry() {
        val packed = ToolpathBufferBuilder.build(makePlate(toolpathBuffer = ToolpathBuffer.EMPTY, layerHeightsMm = FloatArray(0)))

        assertEquals(0, packed.vertexData.size)
        assertEquals(0, packed.layerEndVertexExclusive.size)
        assertEquals(0, packed.layerNoTravelVertexData.size)
        assertEquals(0, packed.layerNoTravelEndVertexExclusive.size)
        assertEquals(0, packed.totalVertexCount)
        assertEquals(0, packed.totalNoTravelVertexCount)
        assertEquals(0.0f, packed.minMetricValue, EPSILON)
        assertEquals(0.0f, packed.maxMetricValue, EPSILON)
        assertEquals(0, packed.endVertexForLayer(0, includeTravel = true))
        assertEquals(0, packed.endVertexForLayer(0, includeTravel = false))
        assertEquals(0, packed.startVertexForLayer(2, includeTravel = true))
        assertEquals(0, packed.startVertexForLayer(2, includeTravel = false))
    }

    @Test
    fun nonFiniteSegmentsAreSkippedCleanly() {
        val accumulator = ToolpathBufferAccumulator()
        addSimpleSegment(accumulator, 0f, 0.2f, MoveType.OUTER_WALL, feedrate = 50f)
        accumulator.addSegment(Float.NaN, 0f, 0.2f, 5f, 5f, 0.2f, MoveType.INNER_WALL, 500f, 99f, 1)
        accumulator.addSegment(0f, 0f, Float.POSITIVE_INFINITY, 5f, 5f, 0.2f, MoveType.TRAVEL, 500f, 0f, 1)
        addSimpleSegment(accumulator, 2f, 0.2f, MoveType.SUPPORT, feedrate = 100f)
        accumulator.finishLayer()

        val plate = makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f))
        val packed = ToolpathBufferBuilder.build(plate, ToolpathColorMode.SPEED_MM_PER_S)
        assertEquals(4, packed.totalVertexCount)
        assertEquals(4, packed.totalNoTravelVertexCount)
        assertEquals(4, packed.layerEndVertexExclusive[0])
        assertEquals(50.0f, packed.minMetricValue, EPSILON)
        assertEquals(100.0f, packed.maxMetricValue, EPSILON)
        assertTrue(packed.vertexData.all { it.isFinite() })
    }

    @Test
    fun speedColorModeProducesThermalGradientAndExcludesTravelFromRange() {
        val accumulator = ToolpathBufferAccumulator()
        addSimpleSegment(accumulator, 0f, 0.2f, MoveType.OUTER_WALL, feedrate = 20.0f, flow = 2.0f)
        addSimpleSegment(accumulator, 1f, 0.2f, MoveType.INNER_WALL, feedrate = 60.0f, flow = 8.0f)
        addSimpleSegment(accumulator, 2f, 0.2f, MoveType.SPARSE_INFILL, feedrate = 100.0f, flow = 16.0f)
        addSimpleSegment(accumulator, 3f, 0.2f, MoveType.TRAVEL, feedrate = 500.0f, flow = 0.0f)
        accumulator.finishLayer()

        val plate = makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f))
        val packed = ToolpathBufferBuilder.build(plate, ToolpathColorMode.SPEED_MM_PER_S)

        assertEquals(ToolpathColorMode.SPEED_MM_PER_S, packed.colorMode)
        assertEquals(20.0f, packed.minMetricValue, EPSILON)
        assertEquals(100.0f, packed.maxMetricValue, EPSILON)
        assertEquals(8, packed.totalVertexCount)
        assertEquals(6, packed.totalNoTravelVertexCount)

        // Low speed (t=0.0) -> blue dominant
        val low = segmentStartRgba(packed, segIdx = 0)
        assertTrue("Expected low speed blue-dominant, got ${low.contentToString()}", low[2] > low[0] && low[2] > low[1])
        assertEquals(1.0f, low[3], EPSILON)

        // Mid speed (t=0.5) -> green dominant
        val mid = segmentStartRgba(packed, segIdx = 1)
        assertTrue("Expected mid speed green-dominant, got ${mid.contentToString()}", mid[1] > mid[0] && mid[1] > mid[2])
        assertEquals(1.0f, mid[3], EPSILON)

        // High speed (t=1.0) -> red dominant
        val high = segmentStartRgba(packed, segIdx = 2)
        assertTrue("Expected high speed red-dominant, got ${high.contentToString()}", high[0] > high[1] && high[0] > high[2])
        assertEquals(1.0f, high[3], EPSILON)

        // Travel remains translucent cyan
        val travel = segmentStartRgba(packed, segIdx = 3)
        val expectedTravel = ToolpathBufferBuilder.colorRgba(MoveType.TRAVEL)
        for (c in 0 until 4) {
            assertEquals(expectedTravel[c], travel[c], COLOR_EPSILON)
        }
    }

    @Test
    fun volumetricFlowColorModeProducesThermalGradientAndMetricRange() {
        val accumulator = ToolpathBufferAccumulator()
        addSimpleSegment(accumulator, 0f, 0.2f, MoveType.OUTER_WALL, feedrate = 80.0f, flow = 4.0f)
        addSimpleSegment(accumulator, 1f, 0.2f, MoveType.INNER_WALL, feedrate = 80.0f, flow = 12.0f)
        addSimpleSegment(accumulator, 2f, 0.2f, MoveType.SPARSE_INFILL, feedrate = 80.0f, flow = 20.0f)
        addSimpleSegment(accumulator, 3f, 0.2f, MoveType.TRAVEL, feedrate = 500.0f, flow = 0.0f)
        accumulator.finishLayer()

        val plate = makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f))
        val packed = ToolpathBufferBuilder.build(plate, ToolpathColorMode.VOLUMETRIC_FLOW_MM3_PER_S)

        assertEquals(ToolpathColorMode.VOLUMETRIC_FLOW_MM3_PER_S, packed.colorMode)
        assertEquals(4.0f, packed.minMetricValue, EPSILON)
        assertEquals(20.0f, packed.maxMetricValue, EPSILON)

        val low = segmentStartRgba(packed, segIdx = 0)
        val mid = segmentStartRgba(packed, segIdx = 1)
        val high = segmentStartRgba(packed, segIdx = 2)
        val travel = segmentStartRgba(packed, segIdx = 3)

        assertTrue(low[2] > low[0] && low[2] > low[1])
        assertTrue(mid[1] > mid[0] && mid[1] > mid[2])
        assertTrue(high[0] > high[1] && high[0] > high[2])
        assertTrue(travel[3] > 0.0f && travel[3] < 1.0f)
    }

    @Test
    fun uniformMetricValuesUseMidGradientWithoutNan() {
        val accumulator = ToolpathBufferAccumulator()
        addSimpleSegment(accumulator, 0f, 0.2f, MoveType.OUTER_WALL, feedrate = 55.0f, flow = 10.0f)
        addSimpleSegment(accumulator, 1f, 0.2f, MoveType.INNER_WALL, feedrate = 55.0f, flow = 10.0f)
        accumulator.finishLayer()

        val plate = makePlate(toolpathBuffer = accumulator.build(), layerHeightsMm = floatArrayOf(0.2f))
        val packed = ToolpathBufferBuilder.build(plate, ToolpathColorMode.SPEED_MM_PER_S)

        assertEquals(55.0f, packed.minMetricValue, EPSILON)
        assertEquals(55.0f, packed.maxMetricValue, EPSILON)
        assertTrue(packed.vertexData.all { it.isFinite() })

        val expectedMid = ToolpathBufferBuilder.thermalColorRgba(0.5f)
        val segColor = segmentStartRgba(packed, segIdx = 0)
        for (c in 0 until 4) {
            assertEquals(expectedMid[c], segColor[c], COLOR_EPSILON)
        }
    }

    @Test
    fun dualNozzleZonesAndPlateGeometryClampStrictlyToPrintableWidth() {
        for (printer in listOf(BuiltInPrinters.H2C, BuiltInPrinters.H2D)) {
            val zones = FoldSliceGlRenderer.computeDualNozzleZones(printer)
            assertEquals(25.0f, zones.leftOnlyEndX, EPSILON)
            assertEquals(25.0f, zones.overlapStartX, EPSILON)
            assertEquals(325.0f, zones.overlapEndX, EPSILON)
            assertEquals(325.0f, zones.rightEndX, EPSILON)
            assertEquals(325.0f, zones.envelopeRightX, EPSILON)

            for (mode in listOf(HotendMode.LEFT, HotendMode.RIGHT, HotendMode.DUAL)) {
                val geom = FoldSliceGlRenderer.buildBuildPlateGeometry(printer, ViewportThemeMode.DARK, mode)
                var offset = 0
                while (offset < geom.vertexData.size) {
                    val x = geom.vertexData[offset]
                    assertTrue(
                        "Vertex X=$x for ${printer.id}/$mode exceeded printableWidthMm=${printer.printableWidthMm}",
                        x >= -EPSILON && x <= printer.printableWidthMm.toFloat() + EPSILON,
                    )
                    offset += ToolpathBufferBuilder.FLOATS_PER_VERTEX
                }
            }
        }
    }

    @Test
    fun perObjectOutOfBoundsUsesEffectiveBoundsForHotendIndex() {
        val printer = BuiltInPrinters.H2C
        val cubeMesh = DemoMeshes.calibrationCube20mm()

        val leftEdgeLeftNozzle =
            PlateObject(
                id = "left-ok",
                name = "Left Nozzle Cube",
                mesh = cubeMesh,
                transform = Transform3D(translationX = 15.0, translationY = 100.0, translationZ = 0.0),
                hotendIndex = 0,
            )
        val leftEdgeRightNozzle =
            leftEdgeLeftNozzle.copy(id = "right-oob", name = "Right Nozzle Cube", hotendIndex = 1)
        val rightEdgeRightNozzleOk =
            PlateObject(
                id = "right-ok",
                name = "Right Edge Valid",
                mesh = cubeMesh,
                transform = Transform3D(translationX = 315.0, translationY = 100.0, translationZ = 0.0),
                hotendIndex = 1,
            )
        val rightEdgeRightNozzleOob =
            PlateObject(
                id = "right-past-325",
                name = "Right Edge Past 325",
                mesh = cubeMesh,
                transform = Transform3D(translationX = 320.0, translationY = 100.0, translationZ = 0.0),
                hotendIndex = 1,
            )

        assertFalse(FoldSliceGlRenderer.isObjectOutOfBounds(leftEdgeLeftNozzle, printer, HotendMode.DUAL))
        assertTrue(FoldSliceGlRenderer.isObjectOutOfBounds(leftEdgeRightNozzle, printer, HotendMode.DUAL))
        assertFalse(FoldSliceGlRenderer.isObjectOutOfBounds(rightEdgeRightNozzleOk, printer, HotendMode.DUAL))
        assertTrue(FoldSliceGlRenderer.isObjectOutOfBounds(rightEdgeRightNozzleOob, printer, HotendMode.DUAL))
        // In global RIGHT mode even hotendIndex 0 is restricted to RIGHT nozzle bounds [25..325].
        assertTrue(FoldSliceGlRenderer.isObjectOutOfBounds(leftEdgeLeftNozzle, printer, HotendMode.RIGHT))
    }

    private fun segmentStartRgba(packed: PackedToolpathGeometry, segIdx: Int): FloatArray {
        val base = segIdx * ToolpathBufferBuilder.FLOATS_PER_SEGMENT
        return floatArrayOf(
            packed.vertexData[base + 3],
            packed.vertexData[base + 4],
            packed.vertexData[base + 5],
            packed.vertexData[base + 6],
        )
    }

    private fun addSimpleSegment(
        accumulator: ToolpathBufferAccumulator,
        x: Float,
        z: Float,
        moveType: MoveType,
        feedrate: Float = 60.0f,
        flow: Float = 10.0f,
    ) {
        accumulator.addSegment(
            startX = x,
            startY = 0.0f,
            startZ = z,
            endX = x + 10.0f,
            endY = 0.0f,
            endZ = z,
            moveType = moveType,
            feedrateMmPerS = feedrate,
            volumetricFlowMm3PerS = if (moveType == MoveType.TRAVEL) 0.0f else flow,
            amsSlot1Based = 1,
        )
    }

    private fun makePlate(toolpathBuffer: ToolpathBuffer, layerHeightsMm: FloatArray): SlicedPlate = SlicedPlate(
        plateName = "Test Plate",
        printerPreset = BuiltInPrinters.H2C,
        config = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C),
        toolpathBuffer = toolpathBuffer,
        layerHeightsMm = layerHeightsMm,
        hasSupports = false,
        gcodeFile = File("test-plate.gcode"),
        gcodeMd5Uppercase = "D41D8CD98F00B204E9800998ECF8427E",
        summary =
        PrintSummary(
            estimatedTimeSeconds = 0,
            totalFilamentGrams = 0.0,
            totalFilamentMeters = 0.0,
            totalCostUsd = 0.0,
            peakNozzleTempC = 220,
            peakBedTempC = 55,
            peakChamberTempC = 0,
            slotUsages = emptyList(),
            layerCount = layerHeightsMm.size,
        ),
    )

    companion object {
        private const val EPSILON: Float = 1e-6f
        private const val COLOR_EPSILON: Float = 1e-4f
    }
}
