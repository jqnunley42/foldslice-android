package com.foldslice.buildgate

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Verifies Android 15/16+ 16KB memory page compatibility for assembled APKs:
 * 1. Only 64-bit native ABIs (`arm64-v8a`, `x86_64`) are permitted under `lib/<abi>/`.
 * 2. Every native shared object (`*.so`) must be stored uncompressed (`STORED`, method 0)
 *    with its ZIP file data payload aligned to a 16KB (`0x4000` = 16,384-byte) offset boundary.
 * 3. Every native shared object must be a valid 64-bit ELF (`ELFCLASS64`) binary with at least
 *    one `PT_LOAD` program segment, and every `PT_LOAD` segment must declare `p_align >= 0x4000`
 *    (power-of-two) with congruent `(p_vaddr - p_offset) % p_align == 0`.
 */
object ApkPageAlignmentVerifier {
    const val PAGE_ALIGNMENT_16KB: Long = 0x4000L

    private const val EOCD_SIGNATURE: Int = 0x06054b50
    private const val CD_HEADER_SIGNATURE: Int = 0x02014b50
    private const val LOCAL_HEADER_SIGNATURE: Int = 0x04034b50
    private const val ZIP_METHOD_STORED: Int = 0

    private const val EOCD_MIN_BYTES: Int = 22
    private const val ZIP_MAX_COMMENT_BYTES: Int = 0xFFFF
    private const val CD_FIXED_HEADER_BYTES: Int = 46
    private const val LOCAL_FIXED_HEADER_BYTES: Int = 30

    private const val ELF_HEADER_MIN_BYTES: Int = 64
    private const val ELF_MAGIC_0: Byte = 0x7F
    private const val ELF_MAGIC_1: Byte = 'E'.code.toByte()
    private const val ELF_MAGIC_2: Byte = 'L'.code.toByte()
    private const val ELF_MAGIC_3: Byte = 'F'.code.toByte()
    private const val ELF_CLASS_64: Int = 2
    private const val ELF_DATA_LSB: Int = 1
    private const val ELF_DATA_MSB: Int = 2
    private const val ELF64_PHDR_MIN_BYTES: Int = 56
    private const val PT_LOAD: Int = 1

    private val ALLOWED_64_BIT_ABIS: Set<String> = setOf("arm64-v8a", "x86_64")

    data class VerifiedSharedLibrary(
        val entryName: String,
        val abi: String,
        val dataOffsetBytes: Long,
        val sizeBytes: Long,
        val minLoadSegmentAlignBytes: Long,
        val loadSegmentCount: Int,
    )

    data class VerificationReport(
        val apkFile: File,
        val verifiedLibraries: List<VerifiedSharedLibrary>,
    )

    fun verifyApk(apkFile: File): VerificationReport {
        require(apkFile.isFile && apkFile.length() >= EOCD_MIN_BYTES) {
            "APK file does not exist or is too small to be a valid ZIP archive: ${apkFile.absolutePath}"
        }

        val verified = mutableListOf<VerifiedSharedLibrary>()
        RandomAccessFile(apkFile, "r").use { raf ->
            val entries = readCentralDirectoryEntries(raf, apkFile.name)
            for (entry in entries) {
                if (!isNativeSharedLibraryEntry(entry.name)) {
                    continue
                }
                val abi = parseAndValidateAbi(entry.name, apkFile.name)
                if (entry.compressionMethod != ZIP_METHOD_STORED) {
                    throw IllegalStateException(
                        "Native library '${entry.name}' in ${apkFile.name} uses ZIP compression method " +
                            "${entry.compressionMethod}; must be STORED (0) for direct 16KB mmap.",
                    )
                }
                val dataOffset = resolveLocalEntryDataOffset(raf, entry, apkFile.name)
                if (dataOffset % PAGE_ALIGNMENT_16KB != 0L) {
                    throw IllegalStateException(
                        "Native library '${entry.name}' in ${apkFile.name} is at unaligned ZIP data offset " +
                            "$dataOffset (0x${dataOffset.toString(16)}); must be aligned to 16384 (0x4000) bytes.",
                    )
                }
                val elfResult = verifyElf64AtOffset(raf, dataOffset, entry.uncompressedSize, entry.name, apkFile.name)
                verified +=
                    VerifiedSharedLibrary(
                        entryName = entry.name,
                        abi = abi,
                        dataOffsetBytes = dataOffset,
                        sizeBytes = entry.uncompressedSize,
                        minLoadSegmentAlignBytes = elfResult.minLoadAlign,
                        loadSegmentCount = elfResult.loadCount,
                    )
            }
        }
        return VerificationReport(apkFile = apkFile, verifiedLibraries = verified)
    }

    fun verifyElf64Bytes(
        elfBytes: ByteArray,
        label: String = "in-memory.so",
    ): Pair<Int, Long> {
        require(elfBytes.size >= ELF_HEADER_MIN_BYTES) {
            "ELF binary '$label' is truncated (${elfBytes.size} bytes < $ELF_HEADER_MIN_BYTES bytes)."
        }
        validateElfMagicAndClass(elfBytes, label)
        val byteOrder = resolveElfByteOrder(elfBytes[5].toInt() and 0xFF, label)
        val headerBuf = ByteBuffer.wrap(elfBytes).order(byteOrder)
        val phOff = headerBuf.getLong(32)
        val phEntSize = headerBuf.getShort(54).toInt() and 0xFFFF
        val phNum = headerBuf.getShort(56).toInt() and 0xFFFF

        validateProgramHeaderBounds(phOff, phEntSize, phNum, elfBytes.size.toLong(), label)

        var loadCount = 0
        var minAlign = Long.MAX_VALUE
        for (index in 0 until phNum) {
            val pos = (phOff + index.toLong() * phEntSize.toLong()).toInt()
            val pType = headerBuf.getInt(pos)
            if (pType == PT_LOAD) {
                loadCount++
                val pOffset = headerBuf.getLong(pos + 8)
                val pVaddr = headerBuf.getLong(pos + 16)
                val pAlign = headerBuf.getLong(pos + 48)
                validateLoadSegmentAlignment(pAlign, pVaddr, pOffset, index, label)
                if (pAlign < minAlign) {
                    minAlign = pAlign
                }
            }
        }
        check(loadCount > 0) {
            "ELF64 binary '$label' contains zero PT_LOAD segments."
        }
        return loadCount to minAlign
    }

    private data class ZipCdEntry(
        val name: String,
        val compressionMethod: Int,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
    )

    private data class ElfLoadSummary(
        val loadCount: Int,
        val minLoadAlign: Long,
    )

    private fun isNativeSharedLibraryEntry(entryName: String): Boolean =
        entryName.startsWith("lib/") && entryName.endsWith(".so") && !entryName.endsWith("/")

    private fun parseAndValidateAbi(
        entryName: String,
        apkName: String,
    ): String {
        val segments = entryName.split('/')
        check(segments.size == 3 && segments[0] == "lib") {
            "Unexpected native library path layout '$entryName' in $apkName (expected lib/<abi>/<name>.so)."
        }
        val abi = segments[1]
        check(abi in ALLOWED_64_BIT_ABIS) {
            "Disallowed or 32-bit ABI '$abi' found at '$entryName' in $apkName; allowed ABIs: $ALLOWED_64_BIT_ABIS."
        }
        return abi
    }

    private fun readCentralDirectoryEntries(
        raf: RandomAccessFile,
        apkName: String,
    ): List<ZipCdEntry> {
        val fileLength = raf.length()
        val searchBytes = minOf(fileLength, (EOCD_MIN_BYTES + ZIP_MAX_COMMENT_BYTES).toLong()).toInt()
        val tail = ByteArray(searchBytes)
        raf.seek(fileLength - searchBytes)
        raf.readFully(tail)
        val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

        var eocdPos = -1
        for (pos in searchBytes - EOCD_MIN_BYTES downTo 0) {
            if (tailBuf.getInt(pos) == EOCD_SIGNATURE) {
                val commentLen = tailBuf.getShort(pos + 20).toInt() and 0xFFFF
                if (pos + EOCD_MIN_BYTES + commentLen == searchBytes) {
                    eocdPos = pos
                    break
                }
            }
        }
        check(eocdPos >= 0) {
            "ZIP End of Central Directory (EOCD) record not found in $apkName."
        }

        val totalEntries = tailBuf.getShort(eocdPos + 10).toInt() and 0xFFFF
        val cdSize = tailBuf.getInt(eocdPos + 12).toLong() and 0xFFFFFFFFL
        val cdOffset = tailBuf.getInt(eocdPos + 16).toLong() and 0xFFFFFFFFL
        check(cdOffset >= 0L && cdSize >= 0L && cdOffset + cdSize <= fileLength) {
            "Invalid ZIP Central Directory bounds (offset=$cdOffset, size=$cdSize) in $apkName."
        }

        val cdBytes = ByteArray(cdSize.toInt())
        raf.seek(cdOffset)
        raf.readFully(cdBytes)
        val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

        val entries = ArrayList<ZipCdEntry>(totalEntries)
        var cursor = 0
        repeat(totalEntries) {
            check(cursor + CD_FIXED_HEADER_BYTES <= cdBytes.size) {
                "Truncated ZIP Central Directory entry in $apkName at offset $cursor."
            }
            val signature = cdBuf.getInt(cursor)
            check(signature == CD_HEADER_SIGNATURE) {
                "Invalid Central Directory signature 0x${signature.toUInt().toString(16)} in $apkName."
            }
            val method = cdBuf.getShort(cursor + 10).toInt() and 0xFFFF
            val uncompressedSize = cdBuf.getInt(cursor + 24).toLong() and 0xFFFFFFFFL
            val nameLen = cdBuf.getShort(cursor + 28).toInt() and 0xFFFF
            val extraLen = cdBuf.getShort(cursor + 30).toInt() and 0xFFFF
            val commentLen = cdBuf.getShort(cursor + 32).toInt() and 0xFFFF
            val localHeaderOffset = cdBuf.getInt(cursor + 42).toLong() and 0xFFFFFFFFL

            val nameStart = cursor + CD_FIXED_HEADER_BYTES
            check(nameStart + nameLen + extraLen + commentLen <= cdBytes.size) {
                "ZIP Central Directory entry variable fields exceed buffer in $apkName."
            }
            val name = String(cdBytes, nameStart, nameLen, StandardCharsets.UTF_8)
            entries +=
                ZipCdEntry(
                    name = name,
                    compressionMethod = method,
                    uncompressedSize = uncompressedSize,
                    localHeaderOffset = localHeaderOffset,
                )
            cursor = nameStart + nameLen + extraLen + commentLen
        }
        return entries
    }

    private fun resolveLocalEntryDataOffset(
        raf: RandomAccessFile,
        entry: ZipCdEntry,
        apkName: String,
    ): Long {
        check(entry.localHeaderOffset + LOCAL_FIXED_HEADER_BYTES <= raf.length()) {
            "Local file header for '${entry.name}' exceeds APK length in $apkName."
        }
        val localHeader = ByteArray(LOCAL_FIXED_HEADER_BYTES)
        raf.seek(entry.localHeaderOffset)
        raf.readFully(localHeader)
        val localBuf = ByteBuffer.wrap(localHeader).order(ByteOrder.LITTLE_ENDIAN)

        val signature = localBuf.getInt(0)
        check(signature == LOCAL_HEADER_SIGNATURE) {
            "Invalid Local File Header signature for '${entry.name}' in $apkName."
        }
        val localMethod = localBuf.getShort(8).toInt() and 0xFFFF
        check(localMethod == ZIP_METHOD_STORED) {
            "Local File Header for '${entry.name}' in $apkName has non-STORED method $localMethod."
        }
        val localNameLen = localBuf.getShort(26).toInt() and 0xFFFF
        val localExtraLen = localBuf.getShort(28).toInt() and 0xFFFF
        val dataOffset = entry.localHeaderOffset + LOCAL_FIXED_HEADER_BYTES + localNameLen + localExtraLen
        check(dataOffset + entry.uncompressedSize <= raf.length()) {
            "Data payload for '${entry.name}' overflows $apkName."
        }
        return dataOffset
    }

    private fun verifyElf64AtOffset(
        raf: RandomAccessFile,
        dataOffset: Long,
        uncompressedSize: Long,
        entryName: String,
        apkName: String,
    ): ElfLoadSummary {
        val label = "$apkName!$entryName"
        check(uncompressedSize >= ELF_HEADER_MIN_BYTES) {
            "ELF binary '$label' is smaller than 64-byte ELF64 header ($uncompressedSize bytes)."
        }
        val elfHeader = ByteArray(ELF_HEADER_MIN_BYTES)
        raf.seek(dataOffset)
        raf.readFully(elfHeader)

        validateElfMagicAndClass(elfHeader, label)
        val byteOrder = resolveElfByteOrder(elfHeader[5].toInt() and 0xFF, label)
        val headerBuf = ByteBuffer.wrap(elfHeader).order(byteOrder)

        val phOff = headerBuf.getLong(32)
        val phEntSize = headerBuf.getShort(54).toInt() and 0xFFFF
        val phNum = headerBuf.getShort(56).toInt() and 0xFFFF
        validateProgramHeaderBounds(phOff, phEntSize, phNum, uncompressedSize, label)

        val phTableSize = phEntSize * phNum
        val phTableBytes = ByteArray(phTableSize)
        raf.seek(dataOffset + phOff)
        raf.readFully(phTableBytes)
        val phBuf = ByteBuffer.wrap(phTableBytes).order(byteOrder)

        var loadCount = 0
        var minAlign = Long.MAX_VALUE
        for (index in 0 until phNum) {
            val pos = index * phEntSize
            val pType = phBuf.getInt(pos)
            if (pType == PT_LOAD) {
                loadCount++
                val pOffset = phBuf.getLong(pos + 8)
                val pVaddr = phBuf.getLong(pos + 16)
                val pAlign = phBuf.getLong(pos + 48)
                validateLoadSegmentAlignment(pAlign, pVaddr, pOffset, index, label)
                if (pAlign < minAlign) {
                    minAlign = pAlign
                }
            }
        }
        check(loadCount > 0) {
            "ELF64 binary '$label' contains zero PT_LOAD segments."
        }
        return ElfLoadSummary(loadCount = loadCount, minLoadAlign = minAlign)
    }

    private fun validateElfMagicAndClass(
        header: ByteArray,
        label: String,
    ) {
        val hasMagic =
            header[0] == ELF_MAGIC_0 &&
                header[1] == ELF_MAGIC_1 &&
                header[2] == ELF_MAGIC_2 &&
                header[3] == ELF_MAGIC_3
        check(hasMagic) {
            "Binary '$label' does not have a valid 0x7F 'ELF' magic header."
        }
        val elfClass = header[4].toInt() and 0xFF
        check(elfClass == ELF_CLASS_64) {
            "Binary '$label' is not 64-bit ELFCLASS64 (found EI_CLASS=$elfClass)."
        }
    }

    private fun resolveElfByteOrder(
        eiData: Int,
        label: String,
    ): ByteOrder =
        when (eiData) {
            ELF_DATA_LSB -> ByteOrder.LITTLE_ENDIAN
            ELF_DATA_MSB -> ByteOrder.BIG_ENDIAN
            else -> throw IllegalStateException("Unsupported ELF EI_DATA endianness $eiData in '$label'.")
        }

    private fun validateProgramHeaderBounds(
        phOff: Long,
        phEntSize: Int,
        phNum: Int,
        totalSize: Long,
        label: String,
    ) {
        check(phEntSize >= ELF64_PHDR_MIN_BYTES && phNum > 0) {
            "Invalid ELF64 program header metadata (e_phentsize=$phEntSize, e_phnum=$phNum) in '$label'."
        }
        val tableBytes = phEntSize.toLong() * phNum.toLong()
        check(phOff >= ELF_HEADER_MIN_BYTES && phOff + tableBytes <= totalSize) {
            "ELF64 program header table (offset=$phOff, bytes=$tableBytes) exceeds '$label' ($totalSize bytes)."
        }
    }

    private fun validateLoadSegmentAlignment(
        pAlign: Long,
        pVaddr: Long,
        pOffset: Long,
        segmentIndex: Int,
        label: String,
    ) {
        check(pAlign >= PAGE_ALIGNMENT_16KB) {
            "ELF64 PT_LOAD segment #$segmentIndex in '$label' has p_align=0x${pAlign.toString(16)} " +
                "($pAlign bytes) < required 0x4000 (16384 bytes) for 16KB page compatibility."
        }
        check((pAlign and (pAlign - 1L)) == 0L) {
            "ELF64 PT_LOAD segment #$segmentIndex in '$label' has non-power-of-two p_align=0x${pAlign.toString(16)}."
        }
        val congruence = Math.floorMod(pVaddr - pOffset, pAlign)
        check(congruence == 0L) {
            "ELF64 PT_LOAD segment #$segmentIndex in '$label' violates (p_vaddr - p_offset) % p_align == 0 " +
                "(p_vaddr=0x${pVaddr.toString(16)}, p_offset=0x${pOffset.toString(16)}, p_align=0x${pAlign.toString(16)})."
        }
    }
}
