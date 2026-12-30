package com.foldslice.slicercore.gcode

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.ToolpathBuffer
import com.foldslice.slicercore.model.ToolpathBufferAccumulator
import com.foldslice.slicercore.model.ToolpathSegment
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

private const val BOUNDS_TOLERANCE_MM: Double = 0.05
private const val RETRACT_MIN_TRAVEL_MM: Double = 1.5
private const val TRAVEL_JUMP_EPS_MM: Double = 0.02
private const val MIN_TRAVEL_MOVE_MM: Double = 0.005
private const val PRIME_LINE_MAX_LENGTH_MM: Double = 40.0
private const val SECONDS_PER_MINUTE: Double = 60.0
private const val MM3_PER_CM3: Double = 1_000.0
private const val GRAMS_PER_KG: Double = 1_000.0
private const val MM_PER_METER: Double = 1_000.0
private const val LAYER_CHANGE_OVERHEAD_S: Double = 0.12
private const val TOOL_CHANGE_OVERHEAD_S: Double = 25.0
private const val START_WARMUP_OVERHEAD_S: Double = 35.0
private const val MIN_FEEDRATE_MM_PER_S: Double = 1.0
private const val MIN_ACCEL_MM_PER_S2: Double = 100.0
private const val MIN_MOTION_DIST_MM: Double = 1e-6
private const val PWM_MAX: Int = 255
private const val COPY_BUFFER_BYTES: Int = 16_384
private const val PA_CHANGE_EPS: Double = 1e-5
private const val BYTE_HEX_SHIFT: Int = 4
private const val LOW_NIBBLE_MASK: Int = 0x0F
private const val HEX_CHARS: String = "0123456789ABCDEF"
private const val DUAL_HOTEND_COUNT: Int = 2
private const val MAX_HOTEND_INDEX: Int = 1
private const val UNHEATED_HOTEND_TEMP_C: Int = -1
private val POW10: LongArray = longArrayOf(1L, 10L, 100L, 1_000L, 10_000L, 100_000L)

data class EmittedGcodeResult(val gcode: String, val summary: PrintSummary)

data class EmittedPlateSummary(
    val gcodeFile: File,
    val gcodeMd5Uppercase: String,
    val summary: PrintSummary,
    val toolpathBuffer: ToolpathBuffer,
    val layerHeightsMm: FloatArray,
    val hasSupports: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmittedPlateSummary) return false
        return gcodeFile == other.gcodeFile &&
            gcodeMd5Uppercase == other.gcodeMd5Uppercase &&
            summary == other.summary &&
            toolpathBuffer == other.toolpathBuffer &&
            layerHeightsMm.contentEquals(other.layerHeightsMm) &&
            hasSupports == other.hasSupports
    }

    override fun hashCode(): Int {
        var result = gcodeFile.hashCode()
        result = 31 * result + gcodeMd5Uppercase.hashCode()
        result = 31 * result + summary.hashCode()
        result = 31 * result + toolpathBuffer.hashCode()
        result = 31 * result + layerHeightsMm.contentHashCode()
        result = 31 * result + hasSupports.hashCode()
        return result
    }
}

object BambuGcodeEmitter {
    fun beginStream(
        plateName: String,
        printer: PrinterPreset,
        config: SlicerConfig,
        targetGcodeFile: File,
        customStartLines: List<String>,
        customEndLines: List<String>,
        initialHotendIndex: Int = 0,
    ): StreamingBambuGcodeEmitter = StreamingBambuGcodeEmitter(
        plateName = plateName,
        printer = printer,
        config = config,
        targetGcodeFile = targetGcodeFile,
        customStartLines = customStartLines,
        customEndLines = customEndLines,
        initialHotendIndex = initialHotendIndex,
    )

    fun emit(
        plateName: String,
        printer: PrinterPreset,
        config: SlicerConfig,
        layers: List<SlicedLayer>,
        customStartLines: List<String>,
        customEndLines: List<String>,
    ): EmittedGcodeResult {
        val tempFile = File.createTempFile("foldslice_emit_", ".gcode")
        val initialHotend =
            layers
                .firstOrNull()
                ?.segments
                ?.firstOrNull()
                ?.hotendIndex ?: 0
        val emitter = beginStream(plateName, printer, config, tempFile, customStartLines, customEndLines, initialHotend)
        try {
            for (layer in layers) {
                emitter.emitLayer(layer)
            }
            val emitted = emitter.finish()
            return EmittedGcodeResult(gcode = tempFile.readText(Charsets.UTF_8), summary = emitted.summary)
        } catch (t: Throwable) {
            emitter.abort()
            throw t
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    internal fun trapezoidalMoveSeconds(distanceMm: Double, targetSpeedMmPerS: Double, accelMmPerS2: Double): Double {
        if (distanceMm <= MIN_MOTION_DIST_MM) {
            return 0.0
        }
        val v = targetSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        val a = accelMmPerS2.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
        val dAccel = (v * v) / (2.0 * a)
        return if (2.0 * dAccel >= distanceMm) {
            2.0 * sqrt(distanceMm / a)
        } else {
            (2.0 * v / a) + (distanceMm - 2.0 * dAccel) / v
        }
    }
}

/**
 * Streaming Bambu Lab G-code emitter that writes layers directly to disk, computes an exact
 * uppercase MD5 digest incrementally via [DigestOutputStream], and records primitive segments
 * into a [ToolpathBufferAccumulator] with bounded heap usage.
 */
class StreamingBambuGcodeEmitter(
    private val plateName: String,
    private val printer: PrinterPreset,
    private val config: SlicerConfig,
    private val targetGcodeFile: File,
    customStartLines: List<String>,
    private val customEndLines: List<String>,
    initialHotendIndex: Int = 0,
) : Closeable {
    private val activeBounds: BoundingBox3 = printer.effectivePrintableBounds(config.hotendMode)
    private val motionBounds: BoundingBox3 =
        if (printer.isDualNozzle && config.hotendMode == HotendMode.DUAL) {
            printer.effectivePrintableBounds(HotendMode.LEFT)
        } else {
            activeBounds
        }
    private val nozzleFirst: Int =
        (config.layerTempOverridesC[0] ?: config.nozzleTempFirstLayerC).coerceIn(0, printer.maxNozzleTempC)
    private val nozzleOther: Int = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC)
    private val bedFirst: Int = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC)
    private val bedOther: Int = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC)
    private val chamberTemp: Int = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0

    private val defaultAccel: Double = config.defaultAccelerationMmPerS2.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
    private val outerAccel: Double = config.outerWallAccelerationMmPerS2.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
    private val retLen: Double = config.retractionLengthMm.coerceAtLeast(0.0)
    private val retSpeed: Double = config.retractionSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
    private val travelFeed: Double = config.travelSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
    private val zHop: Double = config.zHopMm.coerceAtLeast(0.0)

    private val bodyTempFile: File = createTempBodyFile(targetGcodeFile)
    private val bodyWriter: BufferedWriter =
        BufferedWriter(OutputStreamWriter(BufferedOutputStream(FileOutputStream(bodyTempFile), COPY_BUFFER_BYTES), Charsets.UTF_8))
    private val lineBuf = StringBuilder(160)
    private val bufferAccumulator = ToolpathBufferAccumulator()
    private val layerHeights = mutableListOf<Float>()
    private val slotVolumeMm3 = linkedMapOf<Int, Double>()

    private var currentSlot: Int = config.activeAmsSlot1Based.coerceAtLeast(1)
    private var currentHotend: Int = if (printer.isDualNozzle) initialHotendIndex.coerceIn(0, MAX_HOTEND_INDEX) else 0
    private var curX: Double = activeBounds.min.x + 2.0
    private var curY: Double = activeBounds.min.y + 2.0
    private var curZ: Double = config.firstLayerHeightMm.coerceAtMost(activeBounds.max.z)
    private val hotendTargetTempC: IntArray = IntArray(DUAL_HOTEND_COUNT) { UNHEATED_HOTEND_TEMP_C }
    private var peakNozzleTempC: Int = maxOf(nozzleFirst, nozzleOther)
    private var lastEmittedPaK: Double
    private var currentPartFanPercent: Int = 0
    private var currentLayerIndex: Int = 0
    private var isRetracted: Boolean = false
    private var hasSupports: Boolean = false
    private var motionTimeSeconds: Double = START_WARMUP_OVERHEAD_S
    private var maxReachedZ: Double = curZ
    private var closed: Boolean = false
    private var finished: Boolean = false

    init {
        val startFilament = resolveFilamentForSlot(config, currentSlot)
        lastEmittedPaK = resolvePressureAdvanceK(currentSlot, startFilament, layerIndex = 0)
        appendStartSequence(customStartLines)
    }

    fun emitLayer(layer: SlicedLayer) {
        check(!finished && !closed) { "StreamingBambuGcodeEmitter is already closed." }
        currentLayerIndex = layer.index
        layerHeights += layer.layerHeightMm.toFloat()
        motionTimeSeconds += LAYER_CHANGE_OVERHEAD_S

        lineBuf.setLength(0)
        lineBuf.append("; CHANGE_LAYER\n; Z_HEIGHT: ")
        appendFixed(lineBuf, layer.zHeightMm, 3)
        lineBuf.append("\n; LAYER_HEIGHT: ")
        appendFixed(lineBuf, layer.layerHeightMm, 3)
        lineBuf.append('\n')
        flushLineBuf()

        if (layer.index == 1) {
            lineBuf.setLength(0)
            lineBuf.append("M140 S").append(bedOther).append('\n')
            val activeFilament = resolveFilamentForSlot(config, currentSlot)
            val targetTemp = resolveSlotNozzleTempC(currentSlot, activeFilament, layer.index)
            lineBuf.append("M104 S").append(targetTemp).append('\n')
            hotendTargetTempC[currentHotend] = targetTemp
            peakNozzleTempC = maxOf(peakNozzleTempC, targetTemp)
            appendInitialFans(lineBuf)
            currentPartFanPercent = config.fanMaxPercent.coerceIn(0, 100)
            flushLineBuf()
        } else if (layer.index > 1) {
            val tempOverride = config.layerTempOverridesC[layer.index]?.coerceIn(0, printer.maxNozzleTempC)
            if (tempOverride != null && tempOverride != hotendTargetTempC[currentHotend]) {
                lineBuf.setLength(0)
                lineBuf.append("M104 S").append(tempOverride).append('\n')
                flushLineBuf()
                hotendTargetTempC[currentHotend] = tempOverride
                peakNozzleTempC = maxOf(peakNozzleTempC, tempOverride)
            }
        }

        val paOverride = config.layerPaOverridesK[layer.index]?.coerceAtLeast(0.0)
        if (paOverride != null && abs(paOverride - lastEmittedPaK) > PA_CHANGE_EPS) {
            lineBuf.setLength(0)
            lineBuf.append("M900 K")
            appendFixed(lineBuf, paOverride, 3)
            lineBuf.append('\n')
            flushLineBuf()
            lastEmittedPaK = paOverride
        }

        for (seg in layer.segments) {
            emitSegment(seg)
        }
        bufferAccumulator.finishLayer()
    }

    fun finish(): EmittedPlateSummary {
        check(!finished && !closed) { "StreamingBambuGcodeEmitter is already closed." }
        finished = true
        try {
            appendEndSequence()
            bodyWriter.close()
            closed = true

            val slotUsages = computeSlotUsages(config, slotVolumeMm3)
            val summary =
                PrintSummary(
                    estimatedTimeSeconds = motionTimeSeconds.roundToInt().coerceAtLeast(1),
                    totalFilamentGrams = slotUsages.sumOf { it.usedGrams },
                    totalFilamentMeters = slotUsages.sumOf { it.usedMeters },
                    totalCostUsd = slotUsages.sumOf { it.estimatedCostUsd },
                    peakNozzleTempC = peakNozzleTempC,
                    peakBedTempC = maxOf(bedFirst, bedOther),
                    peakChamberTempC = chamberTemp,
                    slotUsages = slotUsages,
                    layerCount = layerHeights.size,
                )

            val header = buildHeader(plateName, printer, config, summary, slotUsages)
            val md5Hex = writeFinalFileWithMd5(header)
            return EmittedPlateSummary(
                gcodeFile = targetGcodeFile,
                gcodeMd5Uppercase = md5Hex,
                summary = summary,
                toolpathBuffer = bufferAccumulator.build(),
                layerHeightsMm = layerHeights.toFloatArray(),
                hasSupports = hasSupports,
            )
        } catch (t: Throwable) {
            abort()
            throw t
        } finally {
            if (bodyTempFile.exists()) {
                bodyTempFile.delete()
            }
        }
    }

    fun abort() {
        closeBodyWriterQuietly()
        if (bodyTempFile.exists()) {
            bodyTempFile.delete()
        }
        if (targetGcodeFile.exists()) {
            targetGcodeFile.delete()
        }
    }

    override fun close() {
        if (!finished) {
            abort()
        } else {
            closeBodyWriterQuietly()
            if (bodyTempFile.exists()) {
                bodyTempFile.delete()
            }
        }
    }

    private fun closeBodyWriterQuietly() {
        if (!closed) {
            closed = true
            runCatching { bodyWriter.close() }
        }
    }

    private fun writeFinalFileWithMd5(header: String): String {
        targetGcodeFile.parentFile?.mkdirs()
        val digest = MessageDigest.getInstance("MD5")
        DigestOutputStream(BufferedOutputStream(FileOutputStream(targetGcodeFile), COPY_BUFFER_BYTES), digest).use { out ->
            out.write(header.toByteArray(Charsets.UTF_8))
            BufferedInputStream(FileInputStream(bodyTempFile), COPY_BUFFER_BYTES).use { input ->
                val chunk = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) {
                        break
                    }
                    out.write(chunk, 0, read)
                }
            }
            out.flush()
        }
        return bytesToUpperHex(digest.digest())
    }

    private fun emitSegment(seg: ToolpathSegment) {
        val checkBounds = boundsForSegment(seg)
        val sx = seg.startX.toDouble()
        val sy = seg.startY.toDouble()
        val sz = seg.startZ.toDouble()
        val ex = seg.endX.toDouble()
        val ey = seg.endY.toDouble()
        val ez = seg.endZ.toDouble()
        verifyWithinBounds(sx, sy, sz, checkBounds, plateName)
        verifyWithinBounds(ex, ey, ez, checkBounds, plateName)

        handleToolSelection(seg)
        moveToStartIfNeeded(sx, sy, sz, seg.amsSlot1Based)

        val feed = seg.feedrateMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        if (seg.moveType == MoveType.TRAVEL || !seg.isExtrusion) {
            emitTravelMove(ex, ey, ez, feed, seg.amsSlot1Based)
        } else {
            maybeUpdatePartCoolingFan(seg)
            val segAccel = if (seg.moveType == MoveType.OUTER_WALL) outerAccel else defaultAccel
            emitExtrusionMove(seg, ex, ey, ez, feed, segAccel)
        }
    }

    private fun boundsForSegment(seg: ToolpathSegment): BoundingBox3 = when (seg.moveType) {
        MoveType.OUTER_WALL, MoveType.INNER_WALL, MoveType.TOP_BOTTOM_SKIN, MoveType.SPARSE_INFILL ->
            printer.effectiveBoundsForHotendIndex(seg.hotendIndex, config.hotendMode)
        MoveType.PRIME_TOWER -> activeBounds
        MoveType.TRAVEL, MoveType.SKIRT_BRIM, MoveType.SUPPORT -> motionBounds
    }

    private fun maybeUpdatePartCoolingFan(seg: ToolpathSegment) {
        if (currentLayerIndex == 0) {
            return
        }
        val desiredFan = (seg.fanPercentOverride ?: config.fanMaxPercent).coerceIn(0, 100)
        if (desiredFan != currentPartFanPercent) {
            lineBuf.setLength(0)
            lineBuf.append("M106 P1 S").append(percentToPwm(desiredFan)).append('\n')
            flushLineBuf()
            currentPartFanPercent = desiredFan
        }
    }

    private fun handleToolSelection(seg: ToolpathSegment) {
        val targetSlot = seg.amsSlot1Based.coerceAtLeast(1)
        val effectiveHotend = if (printer.isDualNozzle) seg.hotendIndex.coerceIn(0, MAX_HOTEND_INDEX) else 0
        val needsSwitch = seg.isExtrusion && (targetSlot != currentSlot || (printer.isDualNozzle && effectiveHotend != currentHotend))
        if (!needsSwitch) {
            return
        }

        val newZero = targetSlot - 1
        val newFilament = resolveFilamentForSlot(config, targetSlot)
        val targetTemp = resolveSlotNozzleTempC(targetSlot, newFilament, currentLayerIndex)
        val effectivePa = resolvePressureAdvanceK(targetSlot, newFilament, currentLayerIndex)

        lineBuf.setLength(0)
        if (printer.isDualNozzle) {
            lineBuf
                .append("M620 S")
                .append(newZero)
                .append("A H")
                .append(effectiveHotend)
                .append('\n')
            lineBuf.append("M1002 gcode_claim_action : 4\n")
            lineBuf
                .append('T')
                .append(newZero)
                .append(" H")
                .append(effectiveHotend)
                .append('\n')
            if (targetTemp != hotendTargetTempC[effectiveHotend]) {
                lineBuf.append("M104 S").append(targetTemp).append('\n')
                lineBuf.append("M109 S").append(targetTemp).append('\n')
                hotendTargetTempC[effectiveHotend] = targetTemp
                peakNozzleTempC = maxOf(peakNozzleTempC, targetTemp)
            }
            lineBuf.append("M900 K")
            appendFixed(lineBuf, effectivePa, 3)
            lineBuf.append('\n')
            lineBuf.append("M621 S").append(newZero).append("A\n")
            lineBuf
                .append("M620.6 I")
                .append(newZero)
                .append(" H")
                .append(effectiveHotend)
                .append(" W1\n")
            lineBuf.append("M1002 gcode_claim_action : 0\n")
        } else {
            lineBuf.append("M620 S").append(newZero).append("A\n")
            lineBuf.append('T').append(newZero).append('\n')
            lineBuf.append("M621 S").append(newZero).append("A\n")
            if (targetTemp != hotendTargetTempC[effectiveHotend]) {
                lineBuf.append("M104 S").append(targetTemp).append('\n')
                lineBuf.append("M109 S").append(targetTemp).append('\n')
                hotendTargetTempC[effectiveHotend] = targetTemp
                peakNozzleTempC = maxOf(peakNozzleTempC, targetTemp)
            }
            lineBuf.append("M900 K")
            appendFixed(lineBuf, effectivePa, 3)
            lineBuf.append('\n')
        }
        flushLineBuf()

        lastEmittedPaK = effectivePa
        currentSlot = targetSlot
        currentHotend = effectiveHotend
        motionTimeSeconds += TOOL_CHANGE_OVERHEAD_S
        isRetracted = false
    }

    private fun resolveSlotNozzleTempC(slot1Based: Int, filament: FilamentPreset, layerIndex: Int): Int {
        val override = config.layerTempOverridesC[layerIndex]
        if (override != null) {
            return override.coerceIn(0, printer.maxNozzleTempC)
        }
        val isFirstLayer = layerIndex == 0
        val rawTemp =
            when {
                slot1Based == config.activeAmsSlot1Based -> if (isFirstLayer) nozzleFirst else nozzleOther
                isFirstLayer -> filament.nozzleTempFirstLayerC
                else -> filament.nozzleTempOtherLayersC
            }
        return rawTemp.coerceIn(0, printer.maxNozzleTempC)
    }

    private fun resolvePressureAdvanceK(slot1Based: Int, filament: FilamentPreset, layerIndex: Int): Double {
        val layerOverride = config.layerPaOverridesK[layerIndex]
        if (layerOverride != null) {
            return layerOverride.coerceAtLeast(0.0)
        }
        val slotOverride = config.amsSlots.firstOrNull { it.slot1Based == slot1Based }?.pressureAdvanceOverrideK
        if (slotOverride != null) {
            return slotOverride.coerceAtLeast(0.0)
        }
        val base = if (slot1Based == config.activeAmsSlot1Based) config.pressureAdvanceK else filament.pressureAdvanceK
        return base.coerceAtLeast(0.0)
    }

    private fun moveToStartIfNeeded(sx: Double, sy: Double, sz: Double, amsSlot1Based: Int) {
        val jumpDist = distance3D(curX, curY, curZ, sx, sy, sz)
        if (jumpDist <= TRAVEL_JUMP_EPS_MM) {
            return
        }
        lineBuf.setLength(0)
        val shouldRetract = retLen > 0.0 && jumpDist >= RETRACT_MIN_TRAVEL_MM && !isRetracted
        if (shouldRetract) {
            lineBuf.append("G1 E-")
            appendFixed(lineBuf, retLen, 4)
            lineBuf.append(" F")
            appendFixed(lineBuf, retSpeed * SECONDS_PER_MINUTE, 0)
            lineBuf.append('\n')
            isRetracted = true
            motionTimeSeconds += retLen / retSpeed
        }
        if (shouldRetract && zHop > 0.0) {
            val hopZ = (curZ + zHop).coerceAtMost(motionBounds.max.z)
            verifyWithinBounds(curX, curY, hopZ, motionBounds, plateName)
            lineBuf.append("G1 Z")
            appendFixed(lineBuf, hopZ, 3)
            lineBuf.append(" F")
            appendFixed(lineBuf, travelFeed * SECONDS_PER_MINUTE, 0)
            lineBuf.append('\n')
        }
        lineBuf.append("G0 X")
        appendFixed(lineBuf, sx, 3)
        lineBuf.append(" Y")
        appendFixed(lineBuf, sy, 3)
        lineBuf.append(" Z")
        appendFixed(lineBuf, sz, 3)
        lineBuf.append(" F")
        appendFixed(lineBuf, travelFeed * SECONDS_PER_MINUTE, 0)
        lineBuf.append('\n')
        flushLineBuf()

        bufferAccumulator.addSegment(
            startX = curX.toFloat(),
            startY = curY.toFloat(),
            startZ = curZ.toFloat(),
            endX = sx.toFloat(),
            endY = sy.toFloat(),
            endZ = sz.toFloat(),
            moveType = MoveType.TRAVEL,
            feedrateMmPerS = travelFeed.toFloat(),
            volumetricFlowMm3PerS = 0f,
            amsSlot1Based = amsSlot1Based,
        )
        motionTimeSeconds += BambuGcodeEmitter.trapezoidalMoveSeconds(jumpDist, travelFeed, defaultAccel)
        curX = sx
        curY = sy
        curZ = sz
    }

    private fun emitTravelMove(ex: Double, ey: Double, ez: Double, feed: Double, amsSlot1Based: Int) {
        val moveLen = distance3D(curX, curY, curZ, ex, ey, ez)
        if (moveLen > MIN_TRAVEL_MOVE_MM) {
            lineBuf.setLength(0)
            lineBuf.append("G0 X")
            appendFixed(lineBuf, ex, 3)
            lineBuf.append(" Y")
            appendFixed(lineBuf, ey, 3)
            lineBuf.append(" Z")
            appendFixed(lineBuf, ez, 3)
            lineBuf.append(" F")
            appendFixed(lineBuf, feed * SECONDS_PER_MINUTE, 0)
            lineBuf.append('\n')
            flushLineBuf()

            bufferAccumulator.addSegment(
                startX = curX.toFloat(),
                startY = curY.toFloat(),
                startZ = curZ.toFloat(),
                endX = ex.toFloat(),
                endY = ey.toFloat(),
                endZ = ez.toFloat(),
                moveType = MoveType.TRAVEL,
                feedrateMmPerS = feed.toFloat(),
                volumetricFlowMm3PerS = 0f,
                amsSlot1Based = amsSlot1Based,
            )
            motionTimeSeconds += BambuGcodeEmitter.trapezoidalMoveSeconds(moveLen, feed, defaultAccel)
            curX = ex
            curY = ey
            curZ = ez
        }
    }

    private fun emitExtrusionMove(seg: ToolpathSegment, ex: Double, ey: Double, ez: Double, feed: Double, segAccel: Double) {
        lineBuf.setLength(0)
        if (isRetracted && retLen > 0.0) {
            lineBuf.append("G1 E")
            appendFixed(lineBuf, retLen, 4)
            lineBuf.append(" F")
            appendFixed(lineBuf, retSpeed * SECONDS_PER_MINUTE, 0)
            lineBuf.append('\n')
            isRetracted = false
            motionTimeSeconds += retLen / retSpeed
        }
        val filament = resolveFilamentForSlot(config, currentSlot)
        val filamentArea = PI * (filament.filamentDiameterMm * 0.5) * (filament.filamentDiameterMm * 0.5)
        val eMm = seg.extrudedMm3 / filamentArea
        val moveLen = distance3D(curX, curY, curZ, ex, ey, ez)

        lineBuf.append("G1 X")
        appendFixed(lineBuf, ex, 3)
        lineBuf.append(" Y")
        appendFixed(lineBuf, ey, 3)
        lineBuf.append(" Z")
        appendFixed(lineBuf, ez, 3)
        lineBuf.append(" E")
        appendFixed(lineBuf, eMm, 5)
        lineBuf.append(" F")
        appendFixed(lineBuf, feed * SECONDS_PER_MINUTE, 0)
        lineBuf.append('\n')
        flushLineBuf()

        val flowMm3PerS =
            if (moveLen > MIN_MOTION_DIST_MM) {
                ((seg.extrudedMm3 / moveLen) * feed).toFloat()
            } else {
                0f
            }
        bufferAccumulator.addSegment(
            startX = seg.startX,
            startY = seg.startY,
            startZ = seg.startZ,
            endX = seg.endX,
            endY = seg.endY,
            endZ = seg.endZ,
            moveType = seg.moveType,
            feedrateMmPerS = feed.toFloat(),
            volumetricFlowMm3PerS = flowMm3PerS,
            amsSlot1Based = seg.amsSlot1Based,
        )
        if (seg.moveType == MoveType.SUPPORT) {
            hasSupports = true
        }
        slotVolumeMm3[currentSlot] = (slotVolumeMm3[currentSlot] ?: 0.0) + seg.extrudedMm3
        motionTimeSeconds += BambuGcodeEmitter.trapezoidalMoveSeconds(moveLen, feed, segAccel)
        curX = ex
        curY = ey
        curZ = ez
        maxReachedZ = maxOf(maxReachedZ, curZ)
    }

    private fun appendStartSequence(customStartLines: List<String>) {
        val startSlotZero = currentSlot - 1
        hotendTargetTempC[currentHotend] = nozzleFirst
        lineBuf.setLength(0)
        lineBuf.append("G90\nM83\n")
        lineBuf.append("M140 S").append(bedFirst).append('\n')
        lineBuf.append("M141 S").append(chamberTemp).append('\n')
        lineBuf.append("M104 S").append(nozzleFirst).append('\n')
        lineBuf.append("G28\n")
        lineBuf.append("M190 S").append(bedFirst).append('\n')
        lineBuf.append("M109 S").append(nozzleFirst).append('\n')
        if (chamberTemp > 0) {
            lineBuf.append("M191 S").append(chamberTemp).append('\n')
        }
        lineBuf.append("M900 K")
        appendFixed(lineBuf, lastEmittedPaK, 3)
        lineBuf.append('\n')
        if (printer.isDualNozzle) {
            lineBuf
                .append("M620 S")
                .append(startSlotZero)
                .append("A H")
                .append(currentHotend)
                .append('\n')
            lineBuf.append("M1002 gcode_claim_action : 4\n")
            lineBuf
                .append('T')
                .append(startSlotZero)
                .append(" H")
                .append(currentHotend)
                .append('\n')
            lineBuf.append("M621 S").append(startSlotZero).append("A\n")
            lineBuf
                .append("M620.6 I")
                .append(startSlotZero)
                .append(" H")
                .append(currentHotend)
                .append(" W1\n")
            lineBuf.append("M1002 gcode_claim_action : 0\n")
        } else {
            lineBuf.append("M620 S").append(startSlotZero).append("A\n")
            lineBuf.append('T').append(startSlotZero).append('\n')
            lineBuf.append("M621 S").append(startSlotZero).append("A\n")
        }
        val primeX = activeBounds.min.x + 2.0
        val primeY0 = activeBounds.min.y + 2.0
        val primeY1 = (activeBounds.min.y + minOf(PRIME_LINE_MAX_LENGTH_MM, activeBounds.sizeY - 4.0)).coerceAtLeast(primeY0 + 1.0)
        val primeZ = config.firstLayerHeightMm.coerceAtMost(activeBounds.max.z)
        lineBuf.append("; PRIME_LINE\nG0 X")
        appendFixed(lineBuf, primeX, 3)
        lineBuf.append(" Y")
        appendFixed(lineBuf, primeY0, 3)
        lineBuf.append(" Z")
        appendFixed(lineBuf, primeZ, 3)
        lineBuf.append(" F6000\nG1 X")
        appendFixed(lineBuf, primeX, 3)
        lineBuf.append(" Y")
        appendFixed(lineBuf, primeY1, 3)
        lineBuf.append(" Z")
        appendFixed(lineBuf, primeZ, 3)
        lineBuf.append(" E1.50000 F1800\n")
        for (line in customStartLines) {
            lineBuf.append(line).append('\n')
        }
        flushLineBuf()
    }

    private fun appendInitialFans(out: StringBuilder) {
        out.append("M106 P1 S").append(percentToPwm(config.fanMaxPercent)).append('\n')
        out.append("M106 P2 S").append(percentToPwm(config.auxFanPercent)).append('\n')
        out.append("M106 P3 S").append(percentToPwm(config.exhaustFanPercent)).append('\n')
    }

    private fun appendEndSequence() {
        lineBuf.setLength(0)
        for (line in customEndLines) {
            lineBuf.append(line).append('\n')
        }
        val parkZ = (maxReachedZ + 10.0).coerceAtMost(activeBounds.max.z)
        val parkX = activeBounds.min.x + 2.0
        val parkY = (activeBounds.max.y - 2.0).coerceAtLeast(activeBounds.min.y)
        if (retLen > 0.0) {
            lineBuf.append("G1 E-")
            appendFixed(lineBuf, retLen, 4)
            lineBuf.append(" F")
            appendFixed(lineBuf, retSpeed * SECONDS_PER_MINUTE, 0)
            lineBuf.append('\n')
        }
        lineBuf.append("G0 Z")
        appendFixed(lineBuf, parkZ, 3)
        lineBuf.append(" F")
        appendFixed(lineBuf, travelFeed * SECONDS_PER_MINUTE, 0)
        lineBuf.append("\nG0 X")
        appendFixed(lineBuf, parkX, 3)
        lineBuf.append(" Y")
        appendFixed(lineBuf, parkY, 3)
        lineBuf.append(" F")
        appendFixed(lineBuf, travelFeed * SECONDS_PER_MINUTE, 0)
        lineBuf.append("\nM104 S0\nM140 S0\nM141 S0\nM106 P1 S0\nM106 P2 S0\nM106 P3 S0\nM84\n")
        flushLineBuf()
    }

    private fun flushLineBuf() {
        bodyWriter.write(lineBuf.toString())
    }

    private fun buildHeader(
        plateName: String,
        printer: PrinterPreset,
        config: SlicerConfig,
        summary: PrintSummary,
        slotUsages: List<FilamentSlotUsage>,
    ): String {
        val safePlate = CustomGcodeValidator.sanitizeComment(plateName)
        val safePrinter = CustomGcodeValidator.sanitizeComment("${printer.bambuModelId} (${printer.displayName})")
        val filamentTypes =
            slotUsages
                .joinToString(";") { CustomGcodeValidator.sanitizeComment(it.filamentType) }
                .ifBlank { CustomGcodeValidator.sanitizeComment(config.activeFilament().materialFamily) }
        val sb = StringBuilder(512)
        sb.append("; HEADER_BLOCK_START\n")
        sb.append("; generated by FoldSlice\n")
        sb.append("; plate_name = ").append(safePlate).append('\n')
        sb.append("; printer_model = ").append(safePrinter).append('\n')
        sb.append("; nozzle_diameter = ")
        appendFixed(sb, config.nozzleDiameterMm, 2)
        sb.append('\n')
        sb.append("; total layer number: ").append(summary.layerCount).append('\n')
        sb.append("; filament_type = ").append(filamentTypes).append('\n')
        sb.append("; estimated printing time = ").append(summary.estimatedTimeSeconds).append("s\n")
        sb.append("; total filament length [mm] = ")
        appendFixed(sb, summary.totalFilamentMeters * MM_PER_METER, 1)
        sb.append('\n')
        sb.append("; total filament weight [g] = ")
        appendFixed(sb, summary.totalFilamentGrams, 2)
        sb.append('\n')
        sb.append("; HEADER_BLOCK_END\n")
        return sb.toString()
    }

    private fun computeSlotUsages(config: SlicerConfig, slotVolumeMm3: Map<Int, Double>): List<FilamentSlotUsage> {
        val usages = mutableListOf<FilamentSlotUsage>()
        for ((slot1Based, volMm3) in slotVolumeMm3) {
            val slotCfg = config.amsSlots.firstOrNull { it.slot1Based == slot1Based }
            val filament = slotCfg?.resolvedFilament() ?: config.activeFilament()
            val area = PI * (filament.filamentDiameterMm * 0.5) * (filament.filamentDiameterMm * 0.5)
            val meters = (volMm3 / area) / MM_PER_METER
            val grams = (volMm3 / MM3_PER_CM3) * filament.densityGPerCm3
            val costUsd = (grams / GRAMS_PER_KG) * filament.costPerKgUsd
            usages +=
                FilamentSlotUsage(
                    slot1Based = slot1Based,
                    filamentType = filament.materialFamily,
                    colorHex = slotCfg?.resolvedColorHex() ?: filament.colorHex,
                    usedMeters = meters,
                    usedGrams = grams,
                    estimatedCostUsd = costUsd,
                )
        }
        return usages
    }

    private fun resolveFilamentForSlot(config: SlicerConfig, slot1Based: Int): FilamentPreset =
        config.amsSlots.firstOrNull { it.slot1Based == slot1Based }?.resolvedFilament()
            ?: config.activeFilament()

    private fun verifyWithinBounds(x: Double, y: Double, z: Double, bounds: BoundingBox3, plateName: String) {
        val valid =
            x.isFinite() &&
                y.isFinite() &&
                z.isFinite() &&
                x >= bounds.min.x - BOUNDS_TOLERANCE_MM &&
                x <= bounds.max.x + BOUNDS_TOLERANCE_MM &&
                y >= bounds.min.y - BOUNDS_TOLERANCE_MM &&
                y <= bounds.max.y + BOUNDS_TOLERANCE_MM &&
                z >= bounds.min.z - BOUNDS_TOLERANCE_MM &&
                z <= bounds.max.z + BOUNDS_TOLERANCE_MM
        if (!valid) {
            throw SlicerException.OutOfPrintableBounds(
                objectName = plateName,
                printableBounds = bounds,
                message = "Emitted coordinate ($x, $y, $z) exceeds printable bounds $bounds.",
            )
        }
    }

    private fun distance3D(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Double {
        val dx = x1 - x0
        val dy = y1 - y0
        val dz = z1 - z0
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun percentToPwm(percent: Int): Int = ((percent.coerceIn(0, 100) / 100.0) * PWM_MAX).roundToInt()

    private fun createTempBodyFile(targetFile: File): File {
        val parent = targetFile.parentFile
        val parentReady = parent != null && (parent.exists() || parent.mkdirs())
        return if (parentReady && parent.canWrite()) {
            File.createTempFile("foldslice_body_", ".tmp", parent)
        } else {
            File.createTempFile("foldslice_body_", ".tmp")
        }
    }

    private fun bytesToUpperHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr BYTE_HEX_SHIFT]
            chars[i * 2 + 1] = HEX_CHARS[v and LOW_NIBBLE_MASK]
        }
        return String(chars)
    }

    private fun appendFixed(sb: StringBuilder, value: Double, decimals: Int) {
        val scale = POW10[decimals.coerceIn(0, POW10.lastIndex)]
        val scaled = (abs(value) * scale.toDouble()).roundToLong()
        if (value < 0.0 && scaled != 0L) {
            sb.append('-')
        }
        if (decimals == 0) {
            sb.append(scaled)
            return
        }
        val intPart = scaled / scale
        val fracPart = scaled % scale
        sb.append(intPart).append('.')
        var div = scale / 10L
        while (div > 1L && fracPart < div) {
            sb.append('0')
            div /= 10L
        }
        sb.append(fracPart)
    }
}
