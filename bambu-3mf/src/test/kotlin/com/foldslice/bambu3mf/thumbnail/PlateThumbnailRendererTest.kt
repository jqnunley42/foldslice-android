package com.foldslice.bambu3mf.thumbnail

import com.foldslice.bambu3mf.packager.Bambu3mfPackager
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.ToolpathBuffer
import com.foldslice.slicercore.model.ToolpathBufferAccumulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlateThumbnailRendererTest {
    @Test
    fun rendersValid512x512PngWithToolpathsAndZShading() {
        val printer = BuiltInPrinters.H2C
        val config = SlicerConfig.fromPresets(printer = printer, filament = BuiltInFilaments.PLA)
        val acc = ToolpathBufferAccumulator()
        acc.addSegment(140f, 140f, 0.2f, 180f, 140f, 0.2f, MoveType.OUTER_WALL, 200f, 1.0f, 1)
        acc.addSegment(180f, 140f, 0.2f, 180f, 180f, 0.2f, MoveType.OUTER_WALL, 200f, 1.0f, 1)
        acc.addSegment(120f, 120f, 0.2f, 140f, 120f, 0.2f, MoveType.TRAVEL, 500f, 0.0f, 1)
        acc.finishLayer()
        acc.addSegment(140f, 180f, 20.0f, 180f, 180f, 20.0f, MoveType.TOP_BOTTOM_SKIN, 200f, 1.2f, 1)
        acc.addSegment(140f, 140f, 20.0f, 140f, 180f, 20.0f, MoveType.SUPPORT, 150f, 0.8f, 2)
        acc.addSegment(260f, 260f, 20.0f, 285f, 260f, 20.0f, MoveType.PRIME_TOWER, 180f, 1.5f, 1)
        acc.finishLayer()

        val gcode = "; G28\n"
        val gcodeFile = createTempGcode(gcode)
        try {
            val plate =
                SlicedPlate(
                    plateName = "Toolpath Plate",
                    printerPreset = printer,
                    config = config,
                    toolpathBuffer = acc.build(),
                    layerHeightsMm = floatArrayOf(0.2f, 0.2f),
                    hasSupports = true,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = Bambu3mfPackager.computeMd5HexUpper(gcode.toByteArray(Charsets.UTF_8)),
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

            val topLayerIdx = (decoded.height / 2 - 30) * decoded.width + (decoded.width / 2)
            val cornerBg = decoded.rgbaPixels[0]
            assertNotEquals("Center area should differ from outer background", cornerBg, decoded.rgbaPixels[topLayerIdx])
        } finally {
            gcodeFile.delete()
        }
    }

    @Test
    fun fallsBackToTopDownShadedMeshWhenNoToolpathsOrUnslicedPlate() {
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
        val gcodeFile = createTempGcode("")
        try {
            val emptyPlate =
                SlicedPlate(
                    plateName = "Mesh Fallback",
                    printerPreset = printer,
                    config = config,
                    toolpathBuffer = ToolpathBuffer.EMPTY,
                    layerHeightsMm = FloatArray(0),
                    hasSupports = false,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = Bambu3mfPackager.computeMd5HexUpper(ByteArray(0)),
                    summary = PrintSummary(0, 0.0, 0.0, 0.0, 0, 0, 0, emptyList(), 0),
                )

            val withMesh = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(emptyPlate, listOf(cube), 256, 256))
            val unslicedWithMesh =
                PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(printer, config, listOf(cube), 256, 256))
            val withoutMesh = PngTestDecoder.decodeAndVerify(PlateThumbnailRenderer.renderPlateThumbnail(emptyPlate, emptyList(), 256, 256))

            assertEquals(256, withMesh.width)
            assertEquals(256, withMesh.height)
            assertEquals(withMesh.rgbaPixels.toList(), unslicedWithMesh.rgbaPixels.toList())
            val centerIdx = 128 * 256 + 128
            assertNotEquals(
                "Mesh fallback should render object pixels at plate center",
                withoutMesh.rgbaPixels[centerIdx],
                withMesh.rgbaPixels[centerIdx],
            )
        } finally {
            gcodeFile.delete()
        }
    }

    @Test
    fun rendersDualNozzleOverlapBoundaryOnH2cButNotSingleNozzleX1c() {
        val h2c = BuiltInPrinters.H2C
        val x1c = BuiltInPrinters.X1C
        val h2cDecoded =
            PngTestDecoder.decodeAndVerify(
                PlateThumbnailRenderer.renderPlateThumbnail(h2c, SlicerConfig.fromPresets(printer = h2c), emptyList(), 256, 256),
            )
        val x1cDecoded =
            PngTestDecoder.decodeAndVerify(
                PlateThumbnailRenderer.renderPlateThumbnail(x1c, SlicerConfig.fromPresets(printer = x1c), emptyList(), 256, 256),
            )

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

    private fun createTempGcode(content: String): File = File.createTempFile("foldslice_thumb_", ".gcode").apply {
        writeText(content, Charsets.UTF_8)
    }
}
