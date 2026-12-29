package com.foldslice.bambu3mf.thumbnail

import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.ToolpathSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateThumbnailRendererTest {
    @Test
    fun rendersValid512x512PngWithToolpathsAndZShading() {
        val printer = BuiltInPrinters.H2C
        val config = SlicerConfig.fromPresets(printer = printer, filament = BuiltInFilaments.PLA)
        val lowLayer =
            SlicedLayer(
                index = 0,
                zHeightMm = 0.2,
                layerHeightMm = 0.2,
                segments =
                    listOf(
                        ToolpathSegment(140f, 140f, 0.2f, 180f, 140f, 0.2f, MoveType.OUTER_WALL, 1.0, 200.0, 1, 0),
                        ToolpathSegment(180f, 140f, 0.2f, 180f, 180f, 0.2f, MoveType.OUTER_WALL, 1.0, 200.0, 1, 0),
                        ToolpathSegment(120f, 120f, 0.2f, 140f, 120f, 0.2f, MoveType.TRAVEL, 0.0, 500.0, 1, 0),
                    ),
            )
        val highLayer =
            SlicedLayer(
                index = 10,
                zHeightMm = 20.0,
                layerHeightMm = 0.2,
                segments =
                    listOf(
                        ToolpathSegment(140f, 180f, 20.0f, 180f, 180f, 20.0f, MoveType.TOP_BOTTOM_SKIN, 1.2, 200.0, 1, 0),
                        ToolpathSegment(140f, 140f, 20.0f, 140f, 180f, 20.0f, MoveType.SUPPORT, 0.8, 150.0, 2, 0),
                        ToolpathSegment(260f, 260f, 20.0f, 285f, 260f, 20.0f, MoveType.PRIME_TOWER, 1.5, 180.0, 1, 0),
                    ),
            )
        val plate =
            SlicedPlate(
                plateName = "Toolpath Plate",
                printerPreset = printer,
                config = config,
                layers = listOf(lowLayer, highLayer),
                gcode = "; G28\n",
                summary =
                    PrintSummary(
                        estimatedTimeSeconds = 600,
                        totalFilamentGrams = 5.0,
                        totalFilamentMeters = 1.6,
                        totalCostUsd = 0.1,
                        peakNozzleTempC = 220,
                        peakBedTempC = 55,
                        peakChamberTempC = 0,
                        slotUsages = emptyList(),
                        layerCount = 2,
                    ),
            )

        val pngBytes = PlateThumbnailRenderer.renderPlateThumbnail(plate, emptyList())
        val decoded = PngTestDecoder.decodeAndVerify(pngBytes)

        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        assertEquals(8, decoded.bitDepth)
        assertEquals(6, decoded.colorType)
        assertTrue("Rendered image must contain diverse colors", decoded.rgbaPixels.toSet().size > 20)

        // Check that top-layer segment pixel (y=180, x=160) differs from empty plate pixel
        val topLayerIdx = (decoded.height / 2 - 30) * decoded.width + (decoded.width / 2)
        val cornerBg = decoded.rgbaPixels[0]
        assertNotEquals("Center area should differ from outer background", cornerBg, decoded.rgbaPixels[topLayerIdx])
    }

    @Test
    fun fallsBackToTopDownShadedMeshWhenNoToolpathsPresent() {
        val printer = BuiltInPrinters.A1_MINI
        val config = SlicerConfig.fromPresets(printer = printer, filament = BuiltInFilaments.PETG)
        val cube =
            PlateObject(
                id = "cube-1",
                name = "Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = printer.defaultSpawnTransform(),
                amsSlot1Based = 2,
            )
        val emptyPlate =
            SlicedPlate(
                plateName = "Mesh Fallback",
                printerPreset = printer,
                config = config,
                layers = emptyList(),
                gcode = "",
                summary = PrintSummary(0, 0.0, 0.0, 0.0, 0, 0, 0, emptyList(), 0),
            )
        val barePlate = emptyPlate

        val withMesh = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(emptyPlate, listOf(cube), 256, 256))
        val withoutMesh = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(barePlate, emptyList(), 256, 256))

        assertEquals(256, withMesh.width)
        assertEquals(256, withMesh.height)
        val centerIdx = 128 * 256 + 128
        assertNotEquals(
            "Mesh fallback should render object pixels at plate center",
            withoutMesh.rgbaPixels[centerIdx],
            withMesh.rgbaPixels[centerIdx],
        )
    }

    @Test
    fun rendersDualNozzleOverlapBoundaryOnH2cButNotSingleNozzleX1c() {
        val h2c = BuiltInPrinters.H2C
        val h2cPlate =
            SlicedPlate(
                plateName = "H2C",
                printerPreset = h2c,
                config = SlicerConfig.fromPresets(printer = h2c),
                layers = emptyList(),
                gcode = "",
                summary = PrintSummary(0, 0.0, 0.0, 0.0, 0, 0, 0, emptyList(), 0),
            )
        val x1c = BuiltInPrinters.X1C
        val x1cPlate =
            SlicedPlate(
                plateName = "X1C",
                printerPreset = x1c,
                config = SlicerConfig.fromPresets(printer = x1c),
                layers = emptyList(),
                gcode = "",
                summary = PrintSummary(0, 0.0, 0.0, 0.0, 0, 0, 0, emptyList(), 0),
            )

        val h2cDecoded = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(h2cPlate, emptyList(), 256, 256))
        val x1cDecoded = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(x1cPlate, emptyList(), 256, 256))

        // On H2C (325x320), x=25mm lies near the left side of the plate and carries amber dual-nozzle cue.
        val amberPixelsH2c =
            h2cDecoded.rgbaPixels.count { px ->
                val r = PngEncoder.unpackRed(px)
                val g = PngEncoder.unpackGreen(px)
                val b = PngEncoder.unpackBlue(px)
                r > 180 && g > 120 && b < 70
            }
        val amberPixelsX1c =
            x1cDecoded.rgbaPixels.count { px ->
                val r = PngEncoder.unpackRed(px)
                val g = PngEncoder.unpackGreen(px)
                val b = PngEncoder.unpackBlue(px)
                r > 180 && g > 120 && b < 70
            }
        assertTrue("H2C thumbnail must display amber dual-nozzle boundary cues (got $amberPixelsH2c)", amberPixelsH2c > 20)
        assertEquals("X1C single-nozzle thumbnail should not draw dual-nozzle amber boundary", 0, amberPixelsX1c)
    }

    @Test
    fun pngEncoderRoundTripsSmallCustomBuffer() {
        val pixels =
            intArrayOf(
                PngEncoder.packRgba(255, 0, 0, 255),
                PngEncoder.packRgba(0, 255, 0, 255),
                PngEncoder.packRgba(0, 0, 255, 255),
                PngEncoder.packRgba(255, 255, 255, 128),
            )
        val encoded = PngEncoder.encodeRgba(2, 2, pixels)
        val decoded = PngTestDecoder.decodeAndVerify(encoded)
        assertEquals(2, decoded.width)
        assertEquals(2, decoded.height)
        assertEquals(pixels.toList(), decoded.rgbaPixels.toList())
    }
}
