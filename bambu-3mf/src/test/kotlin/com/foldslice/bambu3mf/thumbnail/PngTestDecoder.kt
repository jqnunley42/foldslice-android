package com.foldslice.bambu3mf.thumbnail

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

internal data class DecodedPng(
    val width: Int,
    val height: Int,
    val bitDepth: Int,
    val colorType: Int,
    val rgbaPixels: IntArray,
)

internal object PngTestDecoder {
    private val EXPECTED_SIGNATURE =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun decodeAndVerify(pngBytes: ByteArray): DecodedPng {
        assertTrue("PNG byte array shorter than signature", pngBytes.size >= 8)
        assertArrayEquals("PNG signature mismatch", EXPECTED_SIGNATURE, pngBytes.copyOfRange(0, 8))

        var offset = 8
        var width = -1
        var height = -1
        var bitDepth = -1
        var colorType = -1
        var sawIhdr = false
        var sawIend = false
        val idatStream = ByteArrayOutputStream()

        while (offset < pngBytes.size) {
            val length = readBigEndianInt(pngBytes, offset)
            offset += 4
            val typeBytes = pngBytes.copyOfRange(offset, offset + 4)
            val chunkType = String(typeBytes, Charsets.US_ASCII)
            offset += 4
            val data = pngBytes.copyOfRange(offset, offset + length)
            offset += length
            val storedCrc = readBigEndianInt(pngBytes, offset)
            offset += 4

            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            assertEquals("CRC32 mismatch for PNG chunk '$chunkType'", crc.value.toInt(), storedCrc)

            when (chunkType) {
                "IHDR" -> {
                    assertEquals("IHDR must be 13 bytes", 13, data.size)
                    width = readBigEndianInt(data, 0)
                    height = readBigEndianInt(data, 4)
                    bitDepth = data[8].toInt() and 0xFF
                    colorType = data[9].toInt() and 0xFF
                    assertEquals("Compression method must be 0", 0, data[10].toInt() and 0xFF)
                    assertEquals("Filter method must be 0", 0, data[11].toInt() and 0xFF)
                    assertEquals("Interlace method must be 0", 0, data[12].toInt() and 0xFF)
                    sawIhdr = true
                }
                "IDAT" -> idatStream.write(data)
                "IEND" -> {
                    assertEquals("IEND data must be empty", 0, data.size)
                    sawIend = true
                }
            }
        }

        assertTrue("Missing IHDR chunk", sawIhdr)
        assertTrue("Missing IEND chunk", sawIend)
        assertEquals("PNG must end right after IEND", pngBytes.size, offset)

        val expectedRawLen = height * (1 + width * 4)
        val raw = inflate(idatStream.toByteArray(), expectedRawLen)
        val pixels = IntArray(width * height)
        var rawIdx = 0
        var pixelIdx = 0
        for (y in 0 until height) {
            assertEquals("Scanline filter byte at row $y must be 0", 0, raw[rawIdx++].toInt() and 0xFF)
            repeat(width) {
                val r = raw[rawIdx++].toInt() and 0xFF
                val g = raw[rawIdx++].toInt() and 0xFF
                val b = raw[rawIdx++].toInt() and 0xFF
                val a = raw[rawIdx++].toInt() and 0xFF
                pixels[pixelIdx++] = PngEncoder.packRgba(r, g, b, a)
            }
        }
        return DecodedPng(width, height, bitDepth, colorType, pixels)
    }

    private fun inflate(
        compressed: ByteArray,
        expectedSize: Int,
    ): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val buffer = ByteArray(expectedSize.coerceAtLeast(1024))
            val out = ByteArrayOutputStream(expectedSize)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            val result = out.toByteArray()
            assertEquals("Inflated scanline byte count mismatch", expectedSize, result.size)
            result
        } finally {
            inflater.end()
        }
    }

    private fun readBigEndianInt(
        bytes: ByteArray,
        offset: Int,
    ): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
