package com.foldslice.buildgate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkPageAlignmentVerifierTest {
    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `verifyApk accepts 64-bit STORED 16KB-aligned ELF64 shared libraries`() {
        val elf64 =
            buildSyntheticElf64(
                elfClass = 2,
                loadSegments =
                    listOf(
                        SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x4000L),
                        SyntheticSegment(offset = 0x4000L, vaddr = 0x8000L, align = 0x4000L),
                    ),
            )
        val apkFile = tempFolder.newFile("valid-16kb.apk")
        writeAlignedZipWithStoredEntry(
            targetFile = apkFile,
            entryName = "lib/arm64-v8a/libfoldslice_test.so",
            payload = elf64,
            targetAlignment = 16_384,
        )

        val report = ApkPageAlignmentVerifier.verifyApk(apkFile)
        assertEquals(1, report.verifiedLibraries.size)
        val lib = report.verifiedLibraries.single()
        assertEquals("arm64-v8a", lib.abi)
        assertEquals(0L, lib.dataOffsetBytes % 16_384L)
        assertEquals(0x4000L, lib.minLoadSegmentAlignBytes)
        assertEquals(2, lib.loadSegmentCount)
    }

    @Test
    fun `verifyApk accepts pure Kotlin DEX APKs with zero native shared libraries`() {
        val apkFile = tempFolder.newFile("pure-dex.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n039\u0000".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val report = ApkPageAlignmentVerifier.verifyApk(apkFile)
        assertTrue(report.verifiedLibraries.isEmpty())
    }

    @Test
    fun `verifyApk rejects 32-bit ABI native libraries`() {
        val elf64 =
            buildSyntheticElf64(
                elfClass = 2,
                loadSegments = listOf(SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x4000L)),
            )
        val apkFile = tempFolder.newFile("bad-32bit-abi.apk")
        writeAlignedZipWithStoredEntry(
            targetFile = apkFile,
            entryName = "lib/armeabi-v7a/liblegacy.so",
            payload = elf64,
            targetAlignment = 16_384,
        )

        val error =
            assertThrows(IllegalStateException::class.java) {
                ApkPageAlignmentVerifier.verifyApk(apkFile)
            }
        assertTrue(error.message.orEmpty().contains("armeabi-v7a"))
    }

    @Test
    fun `verifyApk rejects DEFLATED compressed native libraries`() {
        val elf64 =
            buildSyntheticElf64(
                elfClass = 2,
                loadSegments = listOf(SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x4000L)),
            )
        val apkFile = tempFolder.newFile("compressed-so.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            val entry = ZipEntry("lib/x86_64/libcompressed.so")
            entry.method = ZipEntry.DEFLATED
            zos.putNextEntry(entry)
            zos.write(elf64)
            zos.closeEntry()
        }

        val error =
            assertThrows(IllegalStateException::class.java) {
                ApkPageAlignmentVerifier.verifyApk(apkFile)
            }
        assertTrue(error.message.orEmpty().contains("STORED"))
    }

    @Test
    fun `verifyApk rejects STORED native libraries with 4KB-only unaligned ZIP offset`() {
        val elf64 =
            buildSyntheticElf64(
                elfClass = 2,
                loadSegments = listOf(SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x4000L)),
            )
        val apkFile = tempFolder.newFile("unaligned-zip-offset.apk")
        writeAlignedZipWithStoredEntry(
            targetFile = apkFile,
            entryName = "lib/arm64-v8a/libunaligned.so",
            payload = elf64,
            targetAlignment = 4_096,
        )

        val error =
            assertThrows(IllegalStateException::class.java) {
                ApkPageAlignmentVerifier.verifyApk(apkFile)
            }
        assertTrue(error.message.orEmpty().contains("unaligned ZIP data offset"))
    }

    @Test
    fun `verifyElf64Bytes rejects 4KB PT_LOAD p_align and ELF32 headers`() {
        val elf4k =
            buildSyntheticElf64(
                elfClass = 2,
                loadSegments = listOf(SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x1000L)),
            )
        val alignError =
            assertThrows(IllegalStateException::class.java) {
                ApkPageAlignmentVerifier.verifyElf64Bytes(elf4k, "lib4k.so")
            }
        assertTrue(alignError.message.orEmpty().contains("0x1000"))

        val elf32 =
            buildSyntheticElf64(
                elfClass = 1,
                loadSegments = listOf(SyntheticSegment(offset = 0x0L, vaddr = 0x0L, align = 0x4000L)),
            )
        val classError =
            assertThrows(IllegalStateException::class.java) {
                ApkPageAlignmentVerifier.verifyElf64Bytes(elf32, "lib32.so")
            }
        assertTrue(classError.message.orEmpty().contains("ELFCLASS64"))
    }

    private data class SyntheticSegment(
        val offset: Long,
        val vaddr: Long,
        val align: Long,
    )

    private fun buildSyntheticElf64(
        elfClass: Int,
        loadSegments: List<SyntheticSegment>,
    ): ByteArray {
        val headerSize = 64
        val phdrSize = 56
        val totalSize = headerSize + phdrSize * loadSegments.size + 64
        val bytes = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = elfClass.toByte()
        bytes[5] = 1 // ELFDATA2LSB
        bytes[6] = 1 // EV_CURRENT

        buf.putLong(32, headerSize.toLong()) // e_phoff
        buf.putShort(54, phdrSize.toShort()) // e_phentsize
        buf.putShort(56, loadSegments.size.toShort()) // e_phnum

        loadSegments.forEachIndexed { idx, seg ->
            val base = headerSize + idx * phdrSize
            buf.putInt(base, 1) // PT_LOAD
            buf.putInt(base + 4, 5) // PF_R | PF_X
            buf.putLong(base + 8, seg.offset) // p_offset
            buf.putLong(base + 16, seg.vaddr) // p_vaddr
            buf.putLong(base + 24, seg.vaddr) // p_paddr
            buf.putLong(base + 32, 64L) // p_filesz
            buf.putLong(base + 40, 64L) // p_memsz
            buf.putLong(base + 48, seg.align) // p_align
        }
        return bytes
    }

    private fun writeAlignedZipWithStoredEntry(
        targetFile: File,
        entryName: String,
        payload: ByteArray,
        targetAlignment: Int,
    ) {
        val nameBytes = entryName.toByteArray(StandardCharsets.UTF_8)
        val baseHeaderLen = 30 + nameBytes.size
        val remainder = baseHeaderLen % targetAlignment
        val paddingLen =
            if (remainder == 0) {
                if (targetAlignment == 4_096) 4_096 else 0
            } else {
                val pad = targetAlignment - remainder
                if (targetAlignment == 4_096 && (baseHeaderLen + pad) % 16_384 == 0) pad + 4_096 else pad
            }

        val crc = CRC32().apply { update(payload) }.value.toInt()
        val out = ByteArrayOutputStream()

        fun writeLe16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        fun writeLe32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        // Local File Header at offset 0
        writeLe32(0x04034b50)
        writeLe16(20) // version needed
        writeLe16(0) // flags (no data descriptor)
        writeLe16(0) // STORED
        writeLe16(0) // mod time
        writeLe16(0) // mod date
        writeLe32(crc)
        writeLe32(payload.size)
        writeLe32(payload.size)
        writeLe16(nameBytes.size)
        writeLe16(paddingLen)
        out.write(nameBytes)
        out.write(ByteArray(paddingLen))
        out.write(payload)

        val cdOffset = out.size()
        // Central Directory Header
        writeLe32(0x02014b50)
        writeLe16(20) // version made by
        writeLe16(20) // version needed
        writeLe16(0) // flags
        writeLe16(0) // STORED
        writeLe16(0) // mod time
        writeLe16(0) // mod date
        writeLe32(crc)
        writeLe32(payload.size)
        writeLe32(payload.size)
        writeLe16(nameBytes.size)
        writeLe16(0) // cd extra len (zipalign pads local header extra only)
        writeLe16(0) // comment len
        writeLe16(0) // disk number
        writeLe16(0) // internal attrs
        writeLe32(0) // external attrs
        writeLe32(0) // local header offset = 0
        out.write(nameBytes)
        val cdSize = out.size() - cdOffset

        // End of Central Directory (EOCD)
        writeLe32(0x06054b50)
        writeLe16(0)
        writeLe16(0)
        writeLe16(1)
        writeLe16(1)
        writeLe32(cdSize)
        writeLe32(cdOffset)
        writeLe16(0)

        targetFile.writeBytes(out.toByteArray())
    }
}
