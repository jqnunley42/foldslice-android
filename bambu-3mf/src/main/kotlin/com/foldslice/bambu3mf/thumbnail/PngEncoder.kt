package com.foldslice.bambu3mf.thumbnail

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Pure-Kotlin 8-bit Truecolour-with-Alpha (RGBA, colorType = 6) PNG encoder.
 *
 * Uses zero `java.awt.*`, `javax.imageio.*`, or `android.graphics.*` APIs so it runs
 * identically on Android (under R8 minify) and pure JVM unit test environments.
 *
 * Pixel format convention: each `Int` in `rgbaPixels` is packed as `0xRRGGBBAA`
 * (`R` in bits 24..31, `G` in bits 16..23, `B` in bits 8..15, `A` in bits 0..7).
 */
object PngEncoder {
    const val PNG_BIT_DEPTH_8: Int = 8
    const val PNG_COLOR_TYPE_RGBA: Int = 6
    const val FULL_ALPHA: Int = 255

    private const val BYTE_MASK: Int = 0xFF
    private const val SHIFT_RED: Int = 24
    private const val SHIFT_GREEN: Int = 16
    private const val SHIFT_BLUE: Int = 8
    private const val BYTES_PER_PIXEL_RGBA: Int = 4
    private const val IHDR_DATA_LENGTH: Int = 13
    private const val IHDR_BIT_DEPTH_INDEX: Int = 8
    private const val IHDR_COLOR_TYPE_INDEX: Int = 9
    private const val IHDR_COMPRESSION_INDEX: Int = 10
    private const val IHDR_FILTER_INDEX: Int = 11
    private const val IHDR_INTERLACE_INDEX: Int = 12
    private const val PNG_COMPRESSION_DEFLATE: Int = 0
    private const val PNG_FILTER_ADAPTIVE: Int = 0
    private const val PNG_INTERLACE_NONE: Int = 0
    private const val SCANLINE_FILTER_NONE: Byte = 0
    private const val DEFLATE_BUFFER_BYTES: Int = 16_384
    private const val HEX_RADIX: Int = 16
    private const val HEX_LEN_RGB: Int = 6
    private const val HEX_LEN_RGBA: Int = 8
    private const val MAX_IMAGE_DIMENSION: Int = 8_192

    private val PNG_SIGNATURE: ByteArray =
        byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
        )

    private val CHUNK_IHDR: ByteArray = byteArrayOf('I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte())
    private val CHUNK_IDAT: ByteArray = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte())
    private val CHUNK_IEND: ByteArray = byteArrayOf('I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())
    private val EMPTY_BYTES: ByteArray = ByteArray(0)

    fun packRgba(
        red: Int,
        green: Int,
        blue: Int,
        alpha: Int = FULL_ALPHA,
    ): Int {
        val r = red.coerceIn(0, FULL_ALPHA)
        val g = green.coerceIn(0, FULL_ALPHA)
        val b = blue.coerceIn(0, FULL_ALPHA)
        val a = alpha.coerceIn(0, FULL_ALPHA)
        return (r shl SHIFT_RED) or (g shl SHIFT_GREEN) or (b shl SHIFT_BLUE) or a
    }

    fun unpackRed(rgba: Int): Int = (rgba ushr SHIFT_RED) and BYTE_MASK

    fun unpackGreen(rgba: Int): Int = (rgba ushr SHIFT_GREEN) and BYTE_MASK

    fun unpackBlue(rgba: Int): Int = (rgba ushr SHIFT_BLUE) and BYTE_MASK

    fun unpackAlpha(rgba: Int): Int = rgba and BYTE_MASK

    /**
     * Composites a source RGBA color onto an opaque or translucent destination `0xRRGGBBAA` pixel
     * using standard straight-alpha `SRC_OVER` blending.
     */
    fun blendOver(
        dstRgba: Int,
        srcRed: Int,
        srcGreen: Int,
        srcBlue: Int,
        srcAlpha: Int,
    ): Int {
        val clampedAlpha = srcAlpha.coerceIn(0, FULL_ALPHA)
        if (clampedAlpha == 0) {
            return dstRgba
        }
        if (clampedAlpha == FULL_ALPHA) {
            return packRgba(srcRed, srcGreen, srcBlue, FULL_ALPHA)
        }
        val invAlpha = FULL_ALPHA - clampedAlpha
        val dstR = unpackRed(dstRgba)
        val dstG = unpackGreen(dstRgba)
        val dstB = unpackBlue(dstRgba)
        val dstA = unpackAlpha(dstRgba)

        val outR = (srcRed.coerceIn(0, FULL_ALPHA) * clampedAlpha + dstR * invAlpha + 127) / FULL_ALPHA
        val outG = (srcGreen.coerceIn(0, FULL_ALPHA) * clampedAlpha + dstG * invAlpha + 127) / FULL_ALPHA
        val outB = (srcBlue.coerceIn(0, FULL_ALPHA) * clampedAlpha + dstB * invAlpha + 127) / FULL_ALPHA
        val outA = clampedAlpha + (dstA * invAlpha + 127) / FULL_ALPHA
        return packRgba(outR, outG, outB, outA)
    }

    /**
     * Parses a `#RRGGBB`, `RRGGBB`, `#RRGGBBAA`, or `RRGGBBAA` color string into `0xRRGGBBAA`.
     */
    fun parseHexColor(
        hex: String,
        fallbackRgba: Int,
    ): Int {
        val cleaned = hex.trim().removePrefix("#")
        if (cleaned.length != HEX_LEN_RGB && cleaned.length != HEX_LEN_RGBA) {
            return fallbackRgba
        }
        val parsed = cleaned.toLongOrNull(HEX_RADIX) ?: return fallbackRgba
        return if (cleaned.length == HEX_LEN_RGB) {
            val r = ((parsed ushr SHIFT_GREEN) and BYTE_MASK.toLong()).toInt()
            val g = ((parsed ushr SHIFT_BLUE) and BYTE_MASK.toLong()).toInt()
            val b = (parsed and BYTE_MASK.toLong()).toInt()
            packRgba(r, g, b, FULL_ALPHA)
        } else {
            val r = ((parsed ushr SHIFT_RED) and BYTE_MASK.toLong()).toInt()
            val g = ((parsed ushr SHIFT_GREEN) and BYTE_MASK.toLong()).toInt()
            val b = ((parsed ushr SHIFT_BLUE) and BYTE_MASK.toLong()).toInt()
            val a = (parsed and BYTE_MASK.toLong()).toInt()
            packRgba(r, g, b, a)
        }
    }

    /**
     * Encodes a row-major top-to-bottom `0xRRGGBBAA` pixel buffer into a spec-compliant PNG byte array.
     */
    fun encodeRgba(
        width: Int,
        height: Int,
        rgbaPixels: IntArray,
    ): ByteArray {
        require(width in 1..MAX_IMAGE_DIMENSION) {
            "PNG width must be in 1..$MAX_IMAGE_DIMENSION, got $width"
        }
        require(height in 1..MAX_IMAGE_DIMENSION) {
            "PNG height must be in 1..$MAX_IMAGE_DIMENSION, got $height"
        }
        val expectedPixels = width.toLong() * height.toLong()
        require(rgbaPixels.size.toLong() == expectedPixels) {
            "Expected $expectedPixels RGBA pixels for ${width}x$height image, got ${rgbaPixels.size}"
        }

        val ihdrData = buildIhdrData(width, height)
        val rawScanlines = buildFilterZeroScanlines(width, height, rgbaPixels)
        val compressedIdat = deflateZlib(rawScanlines)

        val estimatedOutBytes = PNG_SIGNATURE.size + 64 + compressedIdat.size
        val output = ByteArrayOutputStream(estimatedOutBytes)
        output.write(PNG_SIGNATURE)
        writeChunk(output, CHUNK_IHDR, ihdrData)
        writeChunk(output, CHUNK_IDAT, compressedIdat)
        writeChunk(output, CHUNK_IEND, EMPTY_BYTES)
        return output.toByteArray()
    }

    private fun buildIhdrData(
        width: Int,
        height: Int,
    ): ByteArray {
        val data = ByteArray(IHDR_DATA_LENGTH)
        writeBigEndianInt(data, 0, width)
        writeBigEndianInt(data, 4, height)
        data[IHDR_BIT_DEPTH_INDEX] = PNG_BIT_DEPTH_8.toByte()
        data[IHDR_COLOR_TYPE_INDEX] = PNG_COLOR_TYPE_RGBA.toByte()
        data[IHDR_COMPRESSION_INDEX] = PNG_COMPRESSION_DEFLATE.toByte()
        data[IHDR_FILTER_INDEX] = PNG_FILTER_ADAPTIVE.toByte()
        data[IHDR_INTERLACE_INDEX] = PNG_INTERLACE_NONE.toByte()
        return data
    }

    private fun buildFilterZeroScanlines(
        width: Int,
        height: Int,
        rgbaPixels: IntArray,
    ): ByteArray {
        val rowStrideBytes = 1 + width * BYTES_PER_PIXEL_RGBA
        val raw = ByteArray(height * rowStrideBytes)
        var pixelIndex = 0
        var outIndex = 0
        repeat(height) {
            raw[outIndex++] = SCANLINE_FILTER_NONE
            repeat(width) {
                val pixel = rgbaPixels[pixelIndex++]
                raw[outIndex++] = ((pixel ushr SHIFT_RED) and BYTE_MASK).toByte()
                raw[outIndex++] = ((pixel ushr SHIFT_GREEN) and BYTE_MASK).toByte()
                raw[outIndex++] = ((pixel ushr SHIFT_BLUE) and BYTE_MASK).toByte()
                raw[outIndex++] = (pixel and BYTE_MASK).toByte()
            }
        }
        return raw
    }

    private fun deflateZlib(uncompressed: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        return try {
            deflater.setInput(uncompressed)
            deflater.finish()
            val buffer = ByteArray(DEFLATE_BUFFER_BYTES)
            val compressedOut = ByteArrayOutputStream((uncompressed.size / 4).coerceAtLeast(64))
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) {
                    compressedOut.write(buffer, 0, count)
                } else if (deflater.needsInput()) {
                    break
                }
            }
            compressedOut.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun writeChunk(
        out: ByteArrayOutputStream,
        chunkType: ByteArray,
        chunkData: ByteArray,
    ) {
        writeBigEndianIntToStream(out, chunkData.size)
        out.write(chunkType)
        if (chunkData.isNotEmpty()) {
            out.write(chunkData)
        }
        val crc = CRC32()
        crc.update(chunkType)
        if (chunkData.isNotEmpty()) {
            crc.update(chunkData)
        }
        writeBigEndianIntToStream(out, crc.value.toInt())
    }

    private fun writeBigEndianInt(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = ((value ushr SHIFT_RED) and BYTE_MASK).toByte()
        target[offset + 1] = ((value ushr SHIFT_GREEN) and BYTE_MASK).toByte()
        target[offset + 2] = ((value ushr SHIFT_BLUE) and BYTE_MASK).toByte()
        target[offset + 3] = (value and BYTE_MASK).toByte()
    }

    private fun writeBigEndianIntToStream(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        out.write((value ushr SHIFT_RED) and BYTE_MASK)
        out.write((value ushr SHIFT_GREEN) and BYTE_MASK)
        out.write((value ushr SHIFT_BLUE) and BYTE_MASK)
        out.write(value and BYTE_MASK)
    }
}
