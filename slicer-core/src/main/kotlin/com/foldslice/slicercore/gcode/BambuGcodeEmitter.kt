package com.foldslice.slicercore.gcode

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.ToolpathSegment
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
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

data class EmittedGcodeResult(val gcode: String, val summary: PrintSummary)

object BambuGcodeEmitter {
    fun emit(
        plateName: String,
        printer: PrinterPreset,
        config: SlicerConfig,
        layers: List<SlicedLayer>,
        customStartLines: List<String>,
        customEndLines: List<String>,
    ): EmittedGcodeResult {
        val bounds = printer.effectivePrintableBounds(config.hotendMode)
        val nozzleFirst = config.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC)
        val nozzleOther = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC)
        val bedFirst = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC)
        val bedOther = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC)
        val chamberTemp = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0

        val startSlot = config.activeAmsSlot1Based.coerceAtLeast(1)
        val body = StringBuilder(layers.size * 512)
        appendStartSequence(body, bounds, config, nozzleFirst, bedFirst, chamberTemp, startSlot - 1, customStartLines)

        val state =
            EmitterState(
                plateName = plateName,
                printer = printer,
                config = config,
                bounds = bounds,
                out = body,
                nozzleFirst = nozzleFirst,
                nozzleOther = nozzleOther,
                currentSlot = startSlot,
                currentHotend =
                layers
                    .firstOrNull()
                    ?.segments
                    ?.firstOrNull()
                    ?.hotendIndex ?: 0,
                curX = bounds.min.x + 2.0,
                curY = bounds.min.y + 2.0,
                curZ = config.firstLayerHeightMm.coerceAtMost(bounds.max.z),
            )

        for (layer in layers) {
            state.emitLayer(layer, bedOther)
        }

        appendEndSequence(
            out = body,
            bounds = bounds,
            maxReachedZ = state.maxReachedZ,
            retLen = config.retractionLengthMm.coerceAtLeast(0.0),
            retSpeed = config.retractionSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S),
            travelFeed = config.travelSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S),
            customEndLines = customEndLines,
        )

        val slotUsages = computeSlotUsages(config, state.slotVolumeMm3)
        val summary =
            PrintSummary(
                estimatedTimeSeconds = state.motionTimeSeconds.roundToInt().coerceAtLeast(1),
                totalFilamentGrams = slotUsages.sumOf { it.usedGrams },
                totalFilamentMeters = slotUsages.sumOf { it.usedMeters },
                totalCostUsd = slotUsages.sumOf { it.estimatedCostUsd },
                peakNozzleTempC = state.peakNozzleTempC,
                peakBedTempC = maxOf(bedFirst, bedOther),
                peakChamberTempC = chamberTemp,
                slotUsages = slotUsages,
                layerCount = layers.size,
            )

        val header = buildHeader(plateName, printer, config, summary, slotUsages)
        return EmittedGcodeResult(gcode = header + body.toString(), summary = summary)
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

    private class EmitterState(
        private val plateName: String,
        private val printer: PrinterPreset,
        private val config: SlicerConfig,
        private val bounds: BoundingBox3,
        private val out: StringBuilder,
        private val nozzleFirst: Int,
        private val nozzleOther: Int,
        private var currentSlot: Int,
        private var currentHotend: Int,
        private var curX: Double,
        private var curY: Double,
        private var curZ: Double,
    ) {
        val slotVolumeMm3 = linkedMapOf<Int, Double>()
        var motionTimeSeconds: Double = START_WARMUP_OVERHEAD_S
        var maxReachedZ: Double = curZ
        var peakNozzleTempC: Int = maxOf(nozzleFirst, nozzleOther)
        private var currentNozzleTempC: Int = nozzleFirst
        private var currentLayerIndex: Int = 0
        private var isRetracted: Boolean = false

        private val defaultAccel = config.defaultAccelerationMmPerS2.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
        private val outerAccel = config.outerWallAccelerationMmPerS2.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
        private val retLen = config.retractionLengthMm.coerceAtLeast(0.0)
        private val retSpeed = config.retractionSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        private val travelFeed = config.travelSpeedMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        private val zHop = config.zHopMm.coerceAtLeast(0.0)

        fun emitLayer(layer: SlicedLayer, bedOther: Int) {
            currentLayerIndex = layer.index
            motionTimeSeconds += LAYER_CHANGE_OVERHEAD_S
            out.append("; CHANGE_LAYER\n")
            out.append("; Z_HEIGHT: ").append(fmt3(layer.zHeightMm)).append('\n')
            out.append("; LAYER_HEIGHT: ").append(fmt3(layer.layerHeightMm)).append('\n')
            if (layer.index == 1) {
                val activeFilament = resolveFilamentForSlot(config, currentSlot)
                val targetTemp = resolveSlotNozzleTempC(currentSlot, activeFilament, isFirstLayer = false)
                out.append("M140 S").append(bedOther).append('\n')
                out.append("M104 S").append(targetTemp).append('\n')
                currentNozzleTempC = targetTemp
                peakNozzleTempC = maxOf(peakNozzleTempC, targetTemp)
                appendFanCommands(out, config)
            }
            for (seg in layer.segments) {
                emitSegment(seg)
            }
        }

        private fun emitSegment(seg: ToolpathSegment) {
            verifyWithinBounds(seg.startX.toDouble(), seg.startY.toDouble(), seg.startZ.toDouble(), bounds, plateName)
            verifyWithinBounds(seg.endX.toDouble(), seg.endY.toDouble(), seg.endZ.toDouble(), bounds, plateName)
            handleToolSelection(seg)

            val sx = seg.startX.toDouble()
            val sy = seg.startY.toDouble()
            val sz = seg.startZ.toDouble()
            moveToStartIfNeeded(sx, sy, sz)

            val ex = seg.endX.toDouble()
            val ey = seg.endY.toDouble()
            val ez = seg.endZ.toDouble()
            val feed = seg.feedrateMmPerS.coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
            if (seg.moveType == MoveType.TRAVEL || !seg.isExtrusion) {
                emitTravelMove(ex, ey, ez, feed)
            } else {
                val segAccel = if (seg.moveType == MoveType.OUTER_WALL) outerAccel else defaultAccel
                emitExtrusionMove(ex, ey, ez, feed, seg.extrudedMm3, segAccel)
            }
        }

        private fun handleToolSelection(seg: ToolpathSegment) {
            val targetSlot = seg.amsSlot1Based.coerceAtLeast(1)
            if (seg.isExtrusion && targetSlot != currentSlot) {
                val newZero = targetSlot - 1
                val newFilament = resolveFilamentForSlot(config, targetSlot)
                val targetTemp = resolveSlotNozzleTempC(targetSlot, newFilament, isFirstLayer = currentLayerIndex == 0)
                out.append("M620 S").append(newZero).append("A\n")
                out.append("T").append(newZero).append('\n')
                out.append("M621 S").append(newZero).append("A\n")
                if (targetTemp != currentNozzleTempC) {
                    out.append("M104 S").append(targetTemp).append('\n')
                    out.append("M109 S").append(targetTemp).append('\n')
                    currentNozzleTempC = targetTemp
                    peakNozzleTempC = maxOf(peakNozzleTempC, targetTemp)
                }
                out.append("M900 K").append(fmt3(newFilament.pressureAdvanceK)).append('\n')
                currentSlot = targetSlot
                currentHotend = seg.hotendIndex
                motionTimeSeconds += TOOL_CHANGE_OVERHEAD_S
                isRetracted = false
            } else if (seg.isExtrusion && seg.hotendIndex != currentHotend && printer.isDualNozzle) {
                out.append("; HOTEND_SELECT ").append(seg.hotendIndex).append('\n')
                currentHotend = seg.hotendIndex
            }
        }

        private fun resolveSlotNozzleTempC(slot1Based: Int, filament: FilamentPreset, isFirstLayer: Boolean): Int {
            val rawTemp =
                when {
                    slot1Based == config.activeAmsSlot1Based -> if (isFirstLayer) nozzleFirst else nozzleOther
                    isFirstLayer -> filament.nozzleTempFirstLayerC
                    else -> filament.nozzleTempOtherLayersC
                }
            return rawTemp.coerceIn(0, printer.maxNozzleTempC)
        }

        private fun moveToStartIfNeeded(sx: Double, sy: Double, sz: Double) {
            val jumpDist = distance3D(curX, curY, curZ, sx, sy, sz)
            if (jumpDist <= TRAVEL_JUMP_EPS_MM) {
                return
            }
            val shouldRetract = retLen > 0.0 && jumpDist >= RETRACT_MIN_TRAVEL_MM && !isRetracted
            if (shouldRetract) {
                out
                    .append("G1 E-")
                    .append(fmt4(retLen))
                    .append(" F")
                    .append(fmt0(retSpeed * SECONDS_PER_MINUTE))
                    .append('\n')
                isRetracted = true
                motionTimeSeconds += retLen / retSpeed
            }
            if (shouldRetract && zHop > 0.0) {
                val hopZ = (curZ + zHop).coerceAtMost(bounds.max.z)
                verifyWithinBounds(curX, curY, hopZ, bounds, plateName)
                out
                    .append("G1 Z")
                    .append(fmt3(hopZ))
                    .append(" F")
                    .append(fmt0(travelFeed * SECONDS_PER_MINUTE))
                    .append('\n')
            }
            out
                .append("G0 X")
                .append(fmt3(sx))
                .append(" Y")
                .append(fmt3(sy))
                .append(" Z")
                .append(fmt3(sz))
                .append(" F")
                .append(fmt0(travelFeed * SECONDS_PER_MINUTE))
                .append('\n')
            motionTimeSeconds += trapezoidalMoveSeconds(jumpDist, travelFeed, defaultAccel)
            curX = sx
            curY = sy
            curZ = sz
        }

        private fun emitTravelMove(ex: Double, ey: Double, ez: Double, feed: Double) {
            val moveLen = distance3D(curX, curY, curZ, ex, ey, ez)
            if (moveLen > MIN_TRAVEL_MOVE_MM) {
                out
                    .append("G0 X")
                    .append(fmt3(ex))
                    .append(" Y")
                    .append(fmt3(ey))
                    .append(" Z")
                    .append(fmt3(ez))
                    .append(" F")
                    .append(fmt0(feed * SECONDS_PER_MINUTE))
                    .append('\n')
                motionTimeSeconds += trapezoidalMoveSeconds(moveLen, feed, defaultAccel)
                curX = ex
                curY = ey
                curZ = ez
            }
        }

        private fun emitExtrusionMove(ex: Double, ey: Double, ez: Double, feed: Double, extrudedMm3: Double, segAccel: Double) {
            if (isRetracted && retLen > 0.0) {
                out
                    .append("G1 E")
                    .append(fmt4(retLen))
                    .append(" F")
                    .append(fmt0(retSpeed * SECONDS_PER_MINUTE))
                    .append('\n')
                isRetracted = false
                motionTimeSeconds += retLen / retSpeed
            }
            val filament = resolveFilamentForSlot(config, currentSlot)
            val filamentArea = PI * (filament.filamentDiameterMm * 0.5) * (filament.filamentDiameterMm * 0.5)
            val eMm = extrudedMm3 / filamentArea
            val moveLen = distance3D(curX, curY, curZ, ex, ey, ez)
            out
                .append("G1 X")
                .append(fmt3(ex))
                .append(" Y")
                .append(fmt3(ey))
                .append(" Z")
                .append(fmt3(ez))
                .append(" E")
                .append(fmt5(eMm))
                .append(" F")
                .append(fmt0(feed * SECONDS_PER_MINUTE))
                .append('\n')
            slotVolumeMm3[currentSlot] = (slotVolumeMm3[currentSlot] ?: 0.0) + extrudedMm3
            motionTimeSeconds += trapezoidalMoveSeconds(moveLen, feed, segAccel)
            curX = ex
            curY = ey
            curZ = ez
            maxReachedZ = maxOf(maxReachedZ, curZ)
        }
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
        sb.append("; nozzle_diameter = ").append(fmt2(config.nozzleDiameterMm)).append('\n')
        sb.append("; total layer number: ").append(summary.layerCount).append('\n')
        sb.append("; filament_type = ").append(filamentTypes).append('\n')
        sb.append("; estimated printing time = ").append(summary.estimatedTimeSeconds).append("s\n")
        sb.append("; total filament length [mm] = ").append(fmt1(summary.totalFilamentMeters * MM_PER_METER)).append('\n')
        sb.append("; total filament weight [g] = ").append(fmt2(summary.totalFilamentGrams)).append('\n')
        sb.append("; HEADER_BLOCK_END\n")
        return sb.toString()
    }

    private fun appendStartSequence(
        out: StringBuilder,
        bounds: BoundingBox3,
        config: SlicerConfig,
        nozzleFirst: Int,
        bedFirst: Int,
        chamberTemp: Int,
        startSlotZero: Int,
        customStartLines: List<String>,
    ) {
        out.append("G90\n")
        out.append("M83\n")
        out.append("M140 S").append(bedFirst).append('\n')
        out.append("M141 S").append(chamberTemp).append('\n')
        out.append("M104 S").append(nozzleFirst).append('\n')
        out.append("G28\n")
        out.append("M190 S").append(bedFirst).append('\n')
        out.append("M109 S").append(nozzleFirst).append('\n')
        if (chamberTemp > 0) {
            out.append("M191 S").append(chamberTemp).append('\n')
        }
        out.append("M900 K").append(fmt3(config.pressureAdvanceK)).append('\n')
        out.append("M620 S").append(startSlotZero).append("A\n")
        out.append("T").append(startSlotZero).append('\n')
        out.append("M621 S").append(startSlotZero).append("A\n")
        val primeX = bounds.min.x + 2.0
        val primeY0 = bounds.min.y + 2.0
        val primeY1 = (bounds.min.y + minOf(PRIME_LINE_MAX_LENGTH_MM, bounds.sizeY - 4.0)).coerceAtLeast(primeY0 + 1.0)
        val primeZ = config.firstLayerHeightMm.coerceAtMost(bounds.max.z)
        out.append("; PRIME_LINE\n")
        out
            .append("G0 X")
            .append(fmt3(primeX))
            .append(" Y")
            .append(fmt3(primeY0))
            .append(" Z")
            .append(fmt3(primeZ))
            .append(" F6000\n")
        out
            .append("G1 X")
            .append(fmt3(primeX))
            .append(" Y")
            .append(fmt3(primeY1))
            .append(" Z")
            .append(fmt3(primeZ))
            .append(" E1.50000 F1800\n")
        for (line in customStartLines) {
            out.append(line).append('\n')
        }
    }

    private fun appendFanCommands(out: StringBuilder, config: SlicerConfig) {
        out.append("M106 P1 S").append(percentToPwm(config.fanMaxPercent)).append('\n')
        out.append("M106 P2 S").append(percentToPwm(config.auxFanPercent)).append('\n')
        out.append("M106 P3 S").append(percentToPwm(config.exhaustFanPercent)).append('\n')
    }

    private fun appendEndSequence(
        out: StringBuilder,
        bounds: BoundingBox3,
        maxReachedZ: Double,
        retLen: Double,
        retSpeed: Double,
        travelFeed: Double,
        customEndLines: List<String>,
    ) {
        for (line in customEndLines) {
            out.append(line).append('\n')
        }
        val parkZ = (maxReachedZ + 10.0).coerceAtMost(bounds.max.z)
        val parkX = bounds.min.x + 2.0
        val parkY = (bounds.max.y - 2.0).coerceAtLeast(bounds.min.y)
        if (retLen > 0.0) {
            out
                .append("G1 E-")
                .append(fmt4(retLen))
                .append(" F")
                .append(fmt0(retSpeed * SECONDS_PER_MINUTE))
                .append('\n')
        }
        out
            .append("G0 Z")
            .append(fmt3(parkZ))
            .append(" F")
            .append(fmt0(travelFeed * SECONDS_PER_MINUTE))
            .append('\n')
        out
            .append("G0 X")
            .append(fmt3(parkX))
            .append(" Y")
            .append(fmt3(parkY))
            .append(" F")
            .append(fmt0(travelFeed * SECONDS_PER_MINUTE))
            .append('\n')
        out.append("M104 S0\n")
        out.append("M140 S0\n")
        out.append("M141 S0\n")
        out.append("M106 P1 S0\n")
        out.append("M106 P2 S0\n")
        out.append("M106 P3 S0\n")
        out.append("M84\n")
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

    private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)

    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    private fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", v)

    private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", abs(v))

    private fun fmt5(v: Double): String = String.format(Locale.US, "%.5f", v)
}
