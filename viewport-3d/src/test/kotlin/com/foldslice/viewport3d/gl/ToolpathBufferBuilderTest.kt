package com.foldslice.viewport3d.gl

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.ToolpathSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

        val segments =
            MoveType.entries.mapIndexed { idx, moveType ->
                ToolpathSegment(
                    startX = idx.toFloat(),
                    startY = 10.0f,
                    startZ = 0.2f,
                    endX = idx.toFloat() + 5.0f,
                    endY = 20.0f,
                    endZ = 0.2f,
                    moveType = moveType,
                    extrudedMm3 = if (moveType == MoveType.TRAVEL) 0.0 else 0.5,
                )
            }
        val plate =
            makePlate(
                layers =
                    listOf(
                        SlicedLayer(index = 0, zHeightMm = 0.2, layerHeightMm = 0.2, segments = segments),
                    ),
            )

        val packed = ToolpathBufferBuilder.build(plate)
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
        val layer2 =
            SlicedLayer(
                index = 2,
                zHeightMm = 0.6,
                layerHeightMm = 0.2,
                segments =
                    listOf(
                        segment(0f, 0.6f, MoveType.OUTER_WALL),
                        segment(1f, 0.6f, MoveType.TRAVEL),
                        segment(2f, 0.6f, MoveType.SPARSE_INFILL),
                    ),
            )
        val layer0 =
            SlicedLayer(
                index = 0,
                zHeightMm = 0.2,
                layerHeightMm = 0.2,
                segments =
                    listOf(
                        segment(0f, 0.2f, MoveType.SKIRT_BRIM),
                        segment(1f, 0.2f, MoveType.TRAVEL),
                    ),
            )
        val emptyLayer1 = SlicedLayer(index = 1, zHeightMm = 0.4, layerHeightMm = 0.2, segments = emptyList())

        // Intentionally pass out of order to confirm sorting guarantees monotonic ranges
        val packed = ToolpathBufferBuilder.build(makePlate(layers = listOf(layer2, layer0, emptyLayer1)))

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
        val packed = ToolpathBufferBuilder.build(makePlate(layers = emptyList()))

        assertEquals(0, packed.vertexData.size)
        assertEquals(0, packed.layerEndVertexExclusive.size)
        assertEquals(0, packed.layerNoTravelVertexData.size)
        assertEquals(0, packed.layerNoTravelEndVertexExclusive.size)
        assertEquals(0, packed.totalVertexCount)
        assertEquals(0, packed.totalNoTravelVertexCount)
        assertEquals(0, packed.endVertexForLayer(0, includeTravel = true))
        assertEquals(0, packed.endVertexForLayer(0, includeTravel = false))
        assertEquals(0, packed.startVertexForLayer(2, includeTravel = true))
        assertEquals(0, packed.startVertexForLayer(2, includeTravel = false))
    }

    @Test
    fun nonFiniteSegmentsAreSkippedCleanly() {
        val plate =
            makePlate(
                layers =
                    listOf(
                        SlicedLayer(
                            index = 0,
                            zHeightMm = 0.2,
                            layerHeightMm = 0.2,
                            segments =
                                listOf(
                                    segment(0f, 0.2f, MoveType.OUTER_WALL),
                                    ToolpathSegment(Float.NaN, 0f, 0.2f, 5f, 5f, 0.2f, MoveType.INNER_WALL),
                                    ToolpathSegment(0f, 0f, Float.POSITIVE_INFINITY, 5f, 5f, 0.2f, MoveType.TRAVEL),
                                    segment(2f, 0.2f, MoveType.SUPPORT),
                                ),
                        ),
                    ),
            )

        val packed = ToolpathBufferBuilder.build(plate)
        assertEquals(4, packed.totalVertexCount)
        assertEquals(4, packed.totalNoTravelVertexCount)
        assertEquals(4, packed.layerEndVertexExclusive[0])
        assertTrue(packed.vertexData.all { it.isFinite() })
    }

    private fun segment(
        x: Float,
        z: Float,
        moveType: MoveType,
    ): ToolpathSegment =
        ToolpathSegment(
            startX = x,
            startY = 0.0f,
            startZ = z,
            endX = x + 10.0f,
            endY = 0.0f,
            endZ = z,
            moveType = moveType,
            extrudedMm3 = if (moveType == MoveType.TRAVEL) 0.0 else 0.4,
        )

    private fun makePlate(layers: List<SlicedLayer>): SlicedPlate =
        SlicedPlate(
            plateName = "Test Plate",
            printerPreset = BuiltInPrinters.H2C,
            config = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C),
            layers = layers,
            gcode = "",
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
                    layerCount = layers.size,
                ),
        )

    companion object {
        private const val EPSILON: Float = 1e-6f
        private const val COLOR_EPSILON: Float = 1e-4f
    }
}
