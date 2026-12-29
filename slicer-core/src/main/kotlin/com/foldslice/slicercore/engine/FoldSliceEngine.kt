package com.foldslice.slicercore.engine

import com.foldslice.slicercore.gcode.BambuGcodeEmitter
import com.foldslice.slicercore.gcode.CustomGcodeValidator
import com.foldslice.slicercore.infill.SkinAndInfillGenerator
import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerWarning
import com.foldslice.slicercore.model.SlicerWarningCode
import com.foldslice.slicercore.model.SlicingEngine
import com.foldslice.slicercore.model.ToolpathSegment
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.slice.LayerSliceSpec
import com.foldslice.slicercore.slice.PlanarSlicer
import com.foldslice.slicercore.slice.Polygon2D
import com.foldslice.slicercore.slice.PolygonRegion2D
import com.foldslice.slicercore.slice.Rect2D
import com.foldslice.slicercore.slice.ThinWallGenerator
import com.foldslice.slicercore.slice.VariableWidthStroke
import com.foldslice.slicercore.support.LayerSupportPaths
import com.foldslice.slicercore.support.SupportGenerator
import java.io.File
import kotlin.math.ceil

private const val BOUNDS_TOLERANCE_MM: Double = 1e-3
private const val MIN_FEEDRATE_MM_PER_S: Double = 1.0
private const val MIN_SEG_LEN_MM: Double = 1e-4
private const val PRIME_TOWER_MARGIN_MM: Double = 4.0
private const val PRIME_TOWER_DEFAULT_DEPTH_MM: Double = 12.0
private const val PRIME_TOWER_COLLISION_PAD_MM: Double = 2.0
private const val PRIME_TOWER_GRID_MIN_STEP_MM: Double = 10.0
private const val OVERHANG_DIST_THRESHOLD_FACTOR: Double = 0.35
private const val OVERHANG_MAX_SPEED_DROP: Double = 0.75
private const val OVERHANG_SUBDIV_LEN_MM: Double = 2.5
private const val SCARF_MAX_STEP_MM: Double = 1.5
private const val SCARF_MIN_STEPS: Int = 4
private const val SCARF_MIN_FLOW_SCALE: Double = 0.05
private const val WARP_PRONE_MAX_COOLING_FAN_CAP: Int = 50
private const val WARP_PRONE_MIN_COOLING_BOOST: Int = 40
private const val PROGRESS_VALIDATE: Float = 0.05f
private const val PROGRESS_SLICE: Float = 0.15f
private const val PROGRESS_SUPPORT: Float = 0.35f
private const val PROGRESS_PLAN_BASE: Float = 0.40f
private const val PROGRESS_PLAN_SPAN: Float = 0.56f

private val WARP_PRONE_FAMILIES: Set<String> = setOf("ASA", "ABS", "PC", "PA6-CF")

class FoldSliceEngine : SlicingEngine {
    override fun slice(
        plateName: String,
        objects: List<PlateObject>,
        config: SlicerConfig,
        isCancelled: () -> Boolean,
        onProgress: (Float, String) -> Unit,
        outputGcodeFile: File?,
    ): SlicedPlate {
        checkCancelled(isCancelled)
        if (objects.isEmpty()) {
            throw SlicerException.InvalidGeometry("Cannot slice an empty build plate.")
        }

        val printer = config.resolvedPrinter()
        val effectiveConfig = clampConfigToPrinter(config, printer)
        val printableBounds = printer.effectivePrintableBounds(effectiveConfig.hotendMode)
        val warnings = SlicerEngineValidator.preSliceWarnings(objects, effectiveConfig).toMutableList()

        val customStartLines =
            CustomGcodeValidator.validate(effectiveConfig.customStartGcode, printer, effectiveConfig.hotendMode, "Custom start G-code")
        val customEndLines =
            CustomGcodeValidator.validate(effectiveConfig.customEndGcode, printer, effectiveConfig.hotendMode, "Custom end G-code")

        onProgress(PROGRESS_VALIDATE, "Validating geometry & bounds")
        val worldMeshes = validateAndTransformObjects(objects, printer, effectiveConfig.hotendMode, isCancelled)
        val maxPlateZ = worldMeshes.maxOf { it.bounds.max.z }
        val schedule = PlanarSlicer.buildLayerSchedule(maxPlateZ, effectiveConfig)
        if (schedule.isEmpty()) {
            throw SlicerException.InvalidGeometry("Total model height is too small to generate any layer.")
        }

        onProgress(PROGRESS_SLICE, "Slicing contours")
        val regionsPerObjectPerLayer =
            worldMeshes.map { data ->
                checkCancelled(isCancelled)
                PlanarSlicer.sliceMesh(data.worldMesh, schedule, effectiveConfig)
            }
        val combinedLayerRegions = List(schedule.size) { layerIdx -> regionsPerObjectPerLayer.flatMap { it[layerIdx] } }

        onProgress(PROGRESS_SUPPORT, "Generating supports & adhesion")
        val supportBounds =
            if (printer.isDualNozzle && effectiveConfig.hotendMode == HotendMode.DUAL) {
                printer.effectivePrintableBounds(HotendMode.LEFT)
            } else {
                printableBounds
            }
        val supportsByLayer =
            SupportGenerator.generate(
                meshes = worldMeshes.map { it.worldMesh },
                schedule = schedule,
                combinedLayerRegions = combinedLayerRegions,
                printableBounds = supportBounds,
                config = effectiveConfig,
                isCancelled = isCancelled,
            )
        val adhesionLoops =
            PlanarSlicer.generateAdhesionLoops(
                layer0Regions = combinedLayerRegions.firstOrNull().orEmpty(),
                objectBounds = worldMeshes.map { it.bounds },
                config = effectiveConfig,
            )
        val primeTowerRect = resolvePrimeTowerRect(worldMeshes, printer, printableBounds, effectiveConfig, warnings)

        val targetFile = outputGcodeFile ?: File.createTempFile("foldslice_plate_", ".gcode")
        val initialHotend = worldMeshes.first().plateObject.hotendIndex
        val emitter =
            BambuGcodeEmitter.beginStream(
                plateName = plateName,
                printer = printer,
                config = effectiveConfig,
                targetGcodeFile = targetFile,
                customStartLines = customStartLines,
                customEndLines = customEndLines,
                initialHotendIndex = initialHotend,
            )

        try {
            val context =
                LayerBuildContext(
                    worldMeshes = worldMeshes,
                    regionsPerObjectPerLayer = regionsPerObjectPerLayer,
                    supportsByLayer = supportsByLayer,
                    adhesionLoops = adhesionLoops,
                    primeTowerRect = primeTowerRect,
                    config = effectiveConfig,
                )
            for (spec in schedule) {
                checkCancelled(isCancelled)
                val fraction = PROGRESS_PLAN_BASE + PROGRESS_PLAN_SPAN * (spec.index.toFloat() / schedule.size.toFloat())
                onProgress(fraction, "Slicing layer ${spec.index + 1} / ${schedule.size}")
                val layer = context.buildLayer(spec)
                emitter.emitLayer(layer)
            }

            checkCancelled(isCancelled)
            val emitted = emitter.finish()
            onProgress(1.0f, "Complete")
            return SlicedPlate(
                plateName = plateName,
                printerPreset = printer,
                config = effectiveConfig,
                toolpathBuffer = emitted.toolpathBuffer,
                layerHeightsMm = emitted.layerHeightsMm,
                hasSupports = emitted.hasSupports,
                gcodeFile = emitted.gcodeFile,
                gcodeMd5Uppercase = emitted.gcodeMd5Uppercase,
                summary = emitted.summary,
                warnings = warnings,
            )
        } catch (t: Throwable) {
            emitter.abort()
            if (targetFile.exists()) {
                targetFile.delete()
            }
            throw t
        }
    }

    private fun validateAndTransformObjects(
        objects: List<PlateObject>,
        printer: PrinterPreset,
        hotendMode: HotendMode,
        isCancelled: () -> Boolean,
    ): List<WorldObjectData> = objects.map { obj ->
        checkCancelled(isCancelled)
        val worldMesh = obj.transformedMesh()
        if (worldMesh.triangles.isEmpty()) {
            throw SlicerException.InvalidGeometry("Object '${obj.name}' has no triangles to slice.")
        }
        val bounds = worldMesh.bounds
        val objectAllowedBounds = printer.effectiveBoundsForHotendIndex(obj.hotendIndex, hotendMode)
        if (!bounds.isWithin(objectAllowedBounds, BOUNDS_TOLERANCE_MM)) {
            throw SlicerException.OutOfPrintableBounds(
                objectName = obj.name,
                objectBounds = bounds,
                printableBounds = objectAllowedBounds,
            )
        }
        WorldObjectData(plateObject = obj, worldMesh = worldMesh, bounds = bounds)
    }

    private fun resolvePrimeTowerRect(
        worldMeshes: List<WorldObjectData>,
        printer: PrinterPreset,
        printableBounds: BoundingBox3,
        config: SlicerConfig,
        warnings: MutableList<SlicerWarning>,
    ): Rect2D? {
        val uniqueSlots = worldMeshes.map { it.plateObject.amsSlot1Based }.toSet()
        val uniqueHotends = worldMeshes.map { it.plateObject.hotendIndex }.toSet()
        val needsPrimeTower =
            config.primeTowerEnabled &&
                (uniqueSlots.size > 1 || (uniqueHotends.size > 1 && config.hotendMode == HotendMode.DUAL))
        if (!needsPrimeTower) {
            return null
        }
        val searchBounds =
            if (config.hotendMode == HotendMode.DUAL) {
                printer.effectivePrintableBounds(HotendMode.DUAL)
            } else {
                printableBounds
            }
        val rect = choosePrimeTowerRect(searchBounds, worldMeshes.map { it.bounds }, config.primeTowerWidthMm)
        if (rect == null) {
            warnings +=
                SlicerWarning(
                    code = SlicerWarningCode.PRIME_TOWER_OMITTED_COLLISION,
                    message = "Prime tower omitted because all candidate positions collide with objects on the build plate.",
                )
        }
        return rect
    }

    private class LayerBuildContext(
        private val worldMeshes: List<WorldObjectData>,
        private val regionsPerObjectPerLayer: List<List<List<PolygonRegion2D>>>,
        private val supportsByLayer: Map<Int, LayerSupportPaths>,
        private val adhesionLoops: List<List<Vec2>>,
        private val primeTowerRect: Rect2D?,
        private val config: SlicerConfig,
    ) {
        private val primarySlot = worldMeshes.first().plateObject.amsSlot1Based
        private val primaryHotend = worldMeshes.first().plateObject.hotendIndex
        private var refPoint = Vec2.ZERO

        fun buildLayer(spec: LayerSliceSpec): SlicedLayer {
            val zFloat = spec.zTopMm.toFloat()
            val layerH = spec.layerHeightMm
            val isFirstLayer = spec.index == 0
            val maxFlow = config.layerMaxVolumetricOverridesMm3PerS[spec.index] ?: config.maxVolumetricFlowMm3PerS
            val segments = mutableListOf<ToolpathSegment>()

            if (isFirstLayer) {
                appendAdhesion(segments, zFloat, layerH, maxFlow)
            }
            appendSupports(segments, spec.index, zFloat, layerH, isFirstLayer, maxFlow)
            appendPrimeTower(segments, zFloat, layerH, isFirstLayer, maxFlow)
            appendObjects(segments, spec, zFloat, layerH, isFirstLayer, maxFlow)

            return SlicedLayer(index = spec.index, zHeightMm = spec.zTopMm, layerHeightMm = layerH, segments = segments)
        }

        private fun appendAdhesion(segments: MutableList<ToolpathSegment>, zFloat: Float, layerH: Double, maxFlow: Double) {
            val speed = capSpeed(config.firstLayerSpeedMmPerS, config.defaultLineWidthMm, layerH, maxFlow)
            for (loop in adhesionLoops) {
                appendLoopSegments(
                    segments,
                    loop,
                    true,
                    zFloat,
                    layerH,
                    config.defaultLineWidthMm,
                    speed,
                    MoveType.SKIRT_BRIM,
                    primarySlot,
                    primaryHotend,
                )
            }
        }

        private fun appendSupports(
            segments: MutableList<ToolpathSegment>,
            layerIdx: Int,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
            maxFlow: Double,
        ) {
            val layerSupports = supportsByLayer[layerIdx] ?: return
            val baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.supportSpeedMmPerS
            val supSpeed = capSpeed(baseSpeed, config.defaultLineWidthMm, layerH, maxFlow)
            for (path in layerSupports.bodyPaths) {
                appendLoopSegments(
                    segments,
                    path,
                    false,
                    zFloat,
                    layerH,
                    config.defaultLineWidthMm,
                    supSpeed,
                    MoveType.SUPPORT,
                    primarySlot,
                    primaryHotend,
                )
            }
            for (path in layerSupports.interfacePaths) {
                appendLoopSegments(
                    segments,
                    path,
                    false,
                    zFloat,
                    layerH,
                    config.defaultLineWidthMm,
                    supSpeed,
                    MoveType.SUPPORT,
                    primarySlot,
                    primaryHotend,
                )
            }
        }

        private fun appendPrimeTower(
            segments: MutableList<ToolpathSegment>,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
            maxFlow: Double,
        ) {
            val rect = primeTowerRect ?: return
            val baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.innerWallSpeedMmPerS
            val ptSpeed = capSpeed(baseSpeed, config.defaultLineWidthMm, layerH, maxFlow)
            val towerLoop =
                listOf(
                    Vec2(rect.minX, rect.minY),
                    Vec2(rect.maxX, rect.minY),
                    Vec2(rect.maxX, rect.maxY),
                    Vec2(rect.minX, rect.maxY),
                )
            appendLoopSegments(
                segments,
                towerLoop,
                true,
                zFloat,
                layerH,
                config.defaultLineWidthMm,
                ptSpeed,
                MoveType.PRIME_TOWER,
                primarySlot,
                primaryHotend,
            )
        }

        private fun appendObjects(
            segments: MutableList<ToolpathSegment>,
            spec: LayerSliceSpec,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
            maxFlow: Double,
        ) {
            for (objIdx in worldMeshes.indices) {
                val obj = worldMeshes[objIdx].plateObject
                val filament = resolveFilament(obj.amsSlot1Based)
                val allObjLayers = regionsPerObjectPerLayer[objIdx]
                val prevObjRegions = if (spec.index > 0) allObjLayers[spec.index - 1] else emptyList()

                for (region in allObjLayers[spec.index]) {
                    val decomp = ThinWallGenerator.decomposeArachneThinWalls(region, config)
                    for (thickRegion in decomp.thickCoreRegions) {
                        val (walls, coreRegions) = PlanarSlicer.generateWallsAndCore(thickRegion, config, spec.index, refPoint)
                        for (wall in walls) {
                            appendWallLoop(
                                segments = segments,
                                wallPoints = wall.points,
                                isOuterWall = wall.isOuterWall,
                                prevObjRegions = prevObjRegions,
                                spec = spec,
                                zFloat = zFloat,
                                layerH = layerH,
                                isFirstLayer = isFirstLayer,
                                maxFlow = maxFlow,
                                obj = obj,
                                filament = filament,
                            )
                            refPoint = wall.points.firstOrNull() ?: refPoint
                        }

                        if (config.gapFillEnabled && coreRegions.isNotEmpty()) {
                            val gapStrokes = ThinWallGenerator.generateGapFill(coreRegions, config)
                            appendVariableStrokes(
                                segments = segments,
                                strokes = gapStrokes,
                                moveType = MoveType.INNER_WALL,
                                baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.innerWallSpeedMmPerS,
                                zFloat = zFloat,
                                layerH = layerH,
                                maxFlow = maxFlow,
                                obj = obj,
                            )
                        }
                        appendInfill(
                            segments = segments,
                            spec = spec,
                            allObjLayers = allObjLayers,
                            prevObjRegions = prevObjRegions,
                            coreRegions = coreRegions,
                            obj = obj,
                            filament = filament,
                            zFloat = zFloat,
                            layerH = layerH,
                            isFirstLayer = isFirstLayer,
                            maxFlow = maxFlow,
                        )
                    }

                    if (decomp.thinWallStrokes.isNotEmpty()) {
                        appendVariableStrokes(
                            segments = segments,
                            strokes = decomp.thinWallStrokes,
                            moveType = MoveType.OUTER_WALL,
                            baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.outerWallSpeedMmPerS,
                            zFloat = zFloat,
                            layerH = layerH,
                            maxFlow = maxFlow,
                            obj = obj,
                        )
                    }
                }
            }
        }

        private fun appendWallLoop(
            segments: MutableList<ToolpathSegment>,
            wallPoints: List<Vec2>,
            isOuterWall: Boolean,
            prevObjRegions: List<PolygonRegion2D>,
            spec: LayerSliceSpec,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
            maxFlow: Double,
            obj: PlateObject,
            filament: FilamentPreset,
        ) {
            val width = if (isOuterWall) config.outerWallLineWidthMm else config.innerWallLineWidthMm
            val baseSpeed =
                when {
                    isFirstLayer -> config.firstLayerSpeedMmPerS
                    isOuterWall -> config.outerWallSpeedMmPerS
                    else -> config.innerWallSpeedMmPerS
                }
            val feed = capSpeed(baseSpeed, width, layerH, maxFlow)
            val moveType = if (isOuterWall) MoveType.OUTER_WALL else MoveType.INNER_WALL

            val useScarfSeam = isOuterWall && !isFirstLayer && config.seamPosition == SeamPosition.SCARF
            if (useScarfSeam && wallPoints.size >= 3) {
                appendScarfOuterWallLoop(
                    segments = segments,
                    points = wallPoints,
                    prevObjRegions = prevObjRegions,
                    zTop = spec.zTopMm,
                    layerH = layerH,
                    lineWidthMm = width,
                    baseFeedMmPerS = feed,
                    obj = obj,
                    filament = filament,
                )
            } else if (isOuterWall && !isFirstLayer && config.overhangSlowdownEnabled) {
                appendOverhangAwareOuterWallLoop(
                    segments = segments,
                    points = wallPoints,
                    prevObjRegions = prevObjRegions,
                    zFloat = zFloat,
                    layerH = layerH,
                    lineWidthMm = width,
                    baseFeedMmPerS = feed,
                    obj = obj,
                    filament = filament,
                )
            } else {
                appendLoopSegments(
                    segments,
                    wallPoints,
                    true,
                    zFloat,
                    layerH,
                    width,
                    feed,
                    moveType,
                    obj.amsSlot1Based,
                    obj.hotendIndex,
                )
            }
        }

        private fun appendScarfOuterWallLoop(
            segments: MutableList<ToolpathSegment>,
            points: List<Vec2>,
            prevObjRegions: List<PolygonRegion2D>,
            zTop: Double,
            layerH: Double,
            lineWidthMm: Double,
            baseFeedMmPerS: Double,
            obj: PlateObject,
            filament: FilamentPreset,
        ) {
            val closed = points + points.first()
            val cumDist = DoubleArray(closed.size)
            for (i in 1 until closed.size) {
                cumDist[i] = cumDist[i - 1] + closed[i - 1].distanceTo(closed[i])
            }
            val totalPerimeter = cumDist.last()
            if (totalPerimeter < MIN_SEG_LEN_MM * 4.0) {
                return
            }
            val scarfLen = config.scarfSeamLengthMm.coerceIn(1.0, totalPerimeter * 0.45)
            val stepCount = ceil(scarfLen / SCARF_MAX_STEP_MM).toInt().coerceAtLeast(SCARF_MIN_STEPS)
            val stepLen = scarfLen / stepCount.toDouble()

            // Pass 1: Ramp up flow (0 -> 1) and Z (zTop - layerH -> zTop) along [0..scarfLen]
            for (s in 0 until stepCount) {
                val d0 = s * stepLen
                val d1 = (s + 1) * stepLen
                val t0 = d0 / scarfLen
                val t1 = d1 / scarfLen
                val p0 = sampleClosedDistance(closed, cumDist, d0)
                val p1 = sampleClosedDistance(closed, cumDist, d1)
                val len = p0.distanceTo(p1)
                if (len >= MIN_SEG_LEN_MM) {
                    val flowScale = (0.5 * (t0 + t1)).coerceIn(SCARF_MIN_FLOW_SCALE, 1.0)
                    val z0 = (zTop - layerH * (1.0 - t0)).coerceAtLeast(0.0)
                    val z1 = (zTop - layerH * (1.0 - t1)).coerceAtLeast(0.0)
                    val (feed, fan, ratio) = evaluateOverhang((p0 + p1) * 0.5, prevObjRegions, lineWidthMm, baseFeedMmPerS, filament)
                    segments +=
                        ToolpathSegment(
                            startX = p0.x.toFloat(),
                            startY = p0.y.toFloat(),
                            startZ = z0.toFloat(),
                            endX = p1.x.toFloat(),
                            endY = p1.y.toFloat(),
                            endZ = z1.toFloat(),
                            moveType = MoveType.OUTER_WALL,
                            extrudedMm3 = len * lineWidthMm * layerH * flowScale,
                            feedrateMmPerS = feed,
                            amsSlot1Based = obj.amsSlot1Based,
                            hotendIndex = obj.hotendIndex,
                            fanPercentOverride = fan,
                            overhangRatio = ratio,
                        )
                }
            }

            // Pass 2: Full nominal loop from [scarfLen..totalPerimeter]
            val zFloat = zTop.toFloat()
            val startNode = sampleClosedDistance(closed, cumDist, scarfLen)
            val bodyPts = mutableListOf(startNode)
            for (i in 1 until closed.size) {
                if (cumDist[i] > scarfLen + MIN_SEG_LEN_MM) {
                    bodyPts += closed[i]
                }
            }
            appendOverhangAwareOpenPath(segments, bodyPts, prevObjRegions, zFloat, layerH, lineWidthMm, baseFeedMmPerS, obj, filament)

            // Pass 3: Tapered overlap tail from [0..scarfLen] ramping flow down (1 -> 0) at zTop
            for (s in 0 until stepCount) {
                val d0 = s * stepLen
                val d1 = (s + 1) * stepLen
                val tMid = 0.5 * ((d0 + d1) / scarfLen)
                val p0 = sampleClosedDistance(closed, cumDist, d0)
                val p1 = sampleClosedDistance(closed, cumDist, d1)
                val len = p0.distanceTo(p1)
                if (len >= MIN_SEG_LEN_MM) {
                    val flowScale = (1.0 - tMid).coerceIn(SCARF_MIN_FLOW_SCALE, 1.0)
                    val (feed, fan, ratio) = evaluateOverhang((p0 + p1) * 0.5, prevObjRegions, lineWidthMm, baseFeedMmPerS, filament)
                    segments +=
                        ToolpathSegment(
                            startX = p0.x.toFloat(),
                            startY = p0.y.toFloat(),
                            startZ = zFloat,
                            endX = p1.x.toFloat(),
                            endY = p1.y.toFloat(),
                            endZ = zFloat,
                            moveType = MoveType.OUTER_WALL,
                            extrudedMm3 = len * lineWidthMm * layerH * flowScale,
                            feedrateMmPerS = feed,
                            amsSlot1Based = obj.amsSlot1Based,
                            hotendIndex = obj.hotendIndex,
                            fanPercentOverride = fan,
                            overhangRatio = ratio,
                        )
                }
            }
        }

        private fun appendOverhangAwareOuterWallLoop(
            segments: MutableList<ToolpathSegment>,
            points: List<Vec2>,
            prevObjRegions: List<PolygonRegion2D>,
            zFloat: Float,
            layerH: Double,
            lineWidthMm: Double,
            baseFeedMmPerS: Double,
            obj: PlateObject,
            filament: FilamentPreset,
        ) {
            if (points.size < 2) return
            appendOverhangAwareOpenPath(
                segments = segments,
                points = points + points.first(),
                prevObjRegions = prevObjRegions,
                zFloat = zFloat,
                layerH = layerH,
                lineWidthMm = lineWidthMm,
                baseFeedMmPerS = baseFeedMmPerS,
                obj = obj,
                filament = filament,
            )
        }

        private fun appendOverhangAwareOpenPath(
            segments: MutableList<ToolpathSegment>,
            points: List<Vec2>,
            prevObjRegions: List<PolygonRegion2D>,
            zFloat: Float,
            layerH: Double,
            lineWidthMm: Double,
            baseFeedMmPerS: Double,
            obj: PlateObject,
            filament: FilamentPreset,
        ) {
            for (i in 0 until points.size - 1) {
                val a = points[i]
                val b = points[i + 1]
                val len = a.distanceTo(b)
                if (len < MIN_SEG_LEN_MM) continue
                val subCount =
                    if (config.overhangSlowdownEnabled && prevObjRegions.isNotEmpty() && len > OVERHANG_SUBDIV_LEN_MM) {
                        ceil(len / OVERHANG_SUBDIV_LEN_MM).toInt().coerceAtMost(12)
                    } else {
                        1
                    }
                val ab = b - a
                for (s in 0 until subCount) {
                    val p0 = if (s == 0) a else a + ab * (s.toDouble() / subCount.toDouble())
                    val p1 = if (s == subCount - 1) b else a + ab * ((s + 1).toDouble() / subCount.toDouble())
                    val subLen = p0.distanceTo(p1)
                    if (subLen < MIN_SEG_LEN_MM) continue
                    val (feed, fan, ratio) = evaluateOverhang((p0 + p1) * 0.5, prevObjRegions, lineWidthMm, baseFeedMmPerS, filament)
                    segments +=
                        ToolpathSegment(
                            startX = p0.x.toFloat(),
                            startY = p0.y.toFloat(),
                            startZ = zFloat,
                            endX = p1.x.toFloat(),
                            endY = p1.y.toFloat(),
                            endZ = zFloat,
                            moveType = MoveType.OUTER_WALL,
                            extrudedMm3 = subLen * lineWidthMm * layerH,
                            feedrateMmPerS = feed,
                            amsSlot1Based = obj.amsSlot1Based,
                            hotendIndex = obj.hotendIndex,
                            fanPercentOverride = fan,
                            overhangRatio = ratio,
                        )
                }
            }
        }

        private fun evaluateOverhang(
            mid: Vec2,
            prevObjRegions: List<PolygonRegion2D>,
            lineWidthMm: Double,
            baseFeedMmPerS: Double,
            filament: FilamentPreset,
        ): Triple<Double, Int?, Double> {
            if (!config.overhangSlowdownEnabled || prevObjRegions.isEmpty()) {
                return Triple(baseFeedMmPerS, null, 0.0)
            }
            for (region in prevObjRegions) {
                if (Polygon2D.pointInRegion(mid, region)) {
                    return Triple(baseFeedMmPerS, null, 0.0)
                }
            }
            val overhangDist = prevObjRegions.minOf { Polygon2D.signedDistanceToRegion(mid, it) }
            val threshold = OVERHANG_DIST_THRESHOLD_FACTOR * lineWidthMm
            if (overhangDist <= threshold) {
                return Triple(baseFeedMmPerS, null, 0.0)
            }
            val ratio = ((overhangDist - threshold) / (lineWidthMm * (1.0 - OVERHANG_DIST_THRESHOLD_FACTOR))).coerceIn(0.0, 1.0)
            val speedFactor = (1.0 - OVERHANG_MAX_SPEED_DROP * ratio).coerceIn(0.25, 1.0)
            val feed = (baseFeedMmPerS * speedFactor).coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
            val targetFan = (config.fanMaxPercent + (100 - config.fanMaxPercent) * ratio).toInt()
            val clampedFan = clampCoolingFanForMaterial(targetFan, filament)
            return Triple(feed, clampedFan, ratio)
        }

        private fun appendVariableStrokes(
            segments: MutableList<ToolpathSegment>,
            strokes: List<VariableWidthStroke>,
            moveType: MoveType,
            baseSpeed: Double,
            zFloat: Float,
            layerH: Double,
            maxFlow: Double,
            obj: PlateObject,
        ) {
            for (stroke in strokes) {
                val pts = stroke.points
                for (i in 0 until pts.size - 1) {
                    val p0 = pts[i]
                    val p1 = pts[i + 1]
                    val len = p0.pos.distanceTo(p1.pos)
                    if (len < MIN_SEG_LEN_MM) continue
                    val avgW = 0.5 * (p0.lineWidthMm + p1.lineWidthMm)
                    val feed = capSpeed(baseSpeed, avgW, layerH, maxFlow)
                    segments +=
                        ToolpathSegment(
                            startX = p0.pos.x.toFloat(),
                            startY = p0.pos.y.toFloat(),
                            startZ = zFloat,
                            endX = p1.pos.x.toFloat(),
                            endY = p1.pos.y.toFloat(),
                            endZ = zFloat,
                            moveType = moveType,
                            extrudedMm3 = len * avgW * layerH,
                            feedrateMmPerS = feed,
                            amsSlot1Based = obj.amsSlot1Based,
                            hotendIndex = obj.hotendIndex,
                        )
                }
            }
        }

        private fun appendInfill(
            segments: MutableList<ToolpathSegment>,
            spec: LayerSliceSpec,
            allObjLayers: List<List<PolygonRegion2D>>,
            prevObjRegions: List<PolygonRegion2D>,
            coreRegions: List<PolygonRegion2D>,
            obj: PlateObject,
            filament: FilamentPreset,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
            maxFlow: Double,
        ) {
            val infillResult = SkinAndInfillGenerator.generate(spec.index, spec.zTopMm, allObjLayers, coreRegions, config)
            val skinBase = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.topSurfaceSpeedMmPerS
            val skinFeed = capSpeed(skinBase, config.topSurfaceLineWidthMm, layerH, maxFlow)
            val bridgeFlowRatio = config.bridgeFlowRatio.coerceIn(0.5, 1.5)
            val bridgeFeed = capSpeed(config.bridgeSpeedMmPerS, config.topSurfaceLineWidthMm, layerH, maxFlow)
            val bridgeFan = clampCoolingFanForMaterial(config.bridgeFanPercent, filament)

            for (path in infillResult.skinPaths) {
                for (i in 0 until path.size - 1) {
                    val a = path[i]
                    val b = path[i + 1]
                    val len = a.distanceTo(b)
                    if (len < MIN_SEG_LEN_MM) continue
                    val mid = (a + b) * 0.5
                    val isBridge = !isFirstLayer && prevObjRegions.none { Polygon2D.pointInRegion(mid, it) }
                    val flowMult = if (isBridge) bridgeFlowRatio else 1.0
                    val feed = if (isBridge) bridgeFeed else skinFeed
                    val fan = if (isBridge) bridgeFan else null
                    segments +=
                        ToolpathSegment(
                            startX = a.x.toFloat(),
                            startY = a.y.toFloat(),
                            startZ = zFloat,
                            endX = b.x.toFloat(),
                            endY = b.y.toFloat(),
                            endZ = zFloat,
                            moveType = MoveType.TOP_BOTTOM_SKIN,
                            extrudedMm3 = len * config.topSurfaceLineWidthMm * layerH * flowMult,
                            feedrateMmPerS = feed,
                            amsSlot1Based = obj.amsSlot1Based,
                            hotendIndex = obj.hotendIndex,
                            fanPercentOverride = fan,
                            isBridge = isBridge,
                        )
                }
            }

            val sparseBase = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.sparseInfillSpeedMmPerS
            val sparseFeed = capSpeed(sparseBase, config.sparseInfillLineWidthMm, layerH, maxFlow)
            for (path in infillResult.sparsePaths) {
                appendLoopSegments(
                    segments,
                    path,
                    false,
                    zFloat,
                    layerH,
                    config.sparseInfillLineWidthMm,
                    sparseFeed,
                    MoveType.SPARSE_INFILL,
                    obj.amsSlot1Based,
                    obj.hotendIndex,
                )
            }
        }

        private fun resolveFilament(slot1Based: Int): FilamentPreset =
            config.amsSlots.firstOrNull { it.slot1Based == slot1Based }?.resolvedFilament()
                ?: config.activeFilament()

        private fun clampCoolingFanForMaterial(requestedPercent: Int, filament: FilamentPreset): Int {
            val coerced = requestedPercent.coerceIn(0, 100)
            return if (filament.materialFamily.uppercase() in WARP_PRONE_FAMILIES) {
                val cap = maxOf(config.fanMaxPercent, WARP_PRONE_MIN_COOLING_BOOST).coerceAtMost(WARP_PRONE_MAX_COOLING_FAN_CAP)
                minOf(coerced, cap)
            } else {
                coerced
            }
        }
    }

    private fun clampConfigToPrinter(config: SlicerConfig, printer: PrinterPreset): SlicerConfig {
        val resolvedHotend = if (!printer.isDualNozzle) HotendMode.SINGLE else config.hotendMode
        val resolvedChamber = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0
        val clampedLayerTemps =
            config.layerTempOverridesC.mapValues { (_, temp) -> temp.coerceIn(0, printer.maxNozzleTempC) }
        return config.copy(
            hotendMode = resolvedHotend,
            nozzleTempFirstLayerC = config.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC),
            nozzleTempOtherLayersC = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC),
            bedTempFirstLayerC = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC),
            bedTempOtherLayersC = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC),
            chamberTempC = resolvedChamber,
            layerTempOverridesC = clampedLayerTemps,
        )
    }

    private fun choosePrimeTowerRect(bounds: BoundingBox3, objectBounds: List<BoundingBox3>, requestedWidthMm: Double): Rect2D? {
        val maxW = bounds.sizeX - 2.0 * PRIME_TOWER_MARGIN_MM
        val maxH = bounds.sizeY - 2.0 * PRIME_TOWER_MARGIN_MM
        if (maxW < 8.0 || maxH < 8.0) {
            return null
        }
        val w = requestedWidthMm.coerceIn(10.0, maxW.coerceAtLeast(10.0)).coerceAtMost(maxW)
        val h = PRIME_TOWER_DEFAULT_DEPTH_MM.coerceAtMost(maxH)
        val xMin = bounds.min.x + PRIME_TOWER_MARGIN_MM
        val xMax = bounds.max.x - PRIME_TOWER_MARGIN_MM - w
        val yMin = bounds.min.y + PRIME_TOWER_MARGIN_MM
        val yMax = bounds.max.y - PRIME_TOWER_MARGIN_MM - h
        val xMid = (xMin + xMax) * 0.5
        val yMid = (yMin + yMax) * 0.5

        val occupied = objectBounds.map { Rect2D(it.min.x, it.min.y, it.max.x, it.max.y) }
        val fixedCandidates =
            listOf(
                // 4 corners
                Rect2D(xMax, yMax, xMax + w, yMax + h),
                Rect2D(xMin, yMax, xMin + w, yMax + h),
                Rect2D(xMax, yMin, xMax + w, yMin + h),
                Rect2D(xMin, yMin, xMin + w, yMin + h),
                // 4 edge midpoints
                Rect2D(xMid, yMax, xMid + w, yMax + h),
                Rect2D(xMid, yMin, xMid + w, yMin + h),
                Rect2D(xMin, yMid, xMin + w, yMid + h),
                Rect2D(xMax, yMid, xMax + w, yMid + h),
            )
        fixedCandidates.firstOrNull { cand -> isFreeCandidate(cand, occupied) }?.let { return it }

        // Sparse interior grid scan
        val stepX = maxOf(w * 0.5, PRIME_TOWER_GRID_MIN_STEP_MM)
        val stepY = maxOf(h * 0.5, PRIME_TOWER_GRID_MIN_STEP_MM)
        var y = yMin
        while (y <= yMax) {
            var x = xMin
            while (x <= xMax) {
                val cand = Rect2D(x, y, x + w, y + h)
                if (isFreeCandidate(cand, occupied)) {
                    return cand
                }
                x += stepX
            }
            y += stepY
        }
        return null
    }

    private fun isFreeCandidate(candidate: Rect2D, occupied: List<Rect2D>): Boolean =
        occupied.none { it.intersects(candidate, pad = PRIME_TOWER_COLLISION_PAD_MM) }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw SlicerException.Cancelled()
        }
    }

    private data class WorldObjectData(val plateObject: PlateObject, val worldMesh: Mesh3D, val bounds: BoundingBox3)

    companion object {
        private fun sampleClosedDistance(closed: List<Vec2>, cumDist: DoubleArray, dist: Double): Vec2 {
            val d = dist.coerceIn(0.0, cumDist.last())
            for (i in 1 until cumDist.size) {
                if (d <= cumDist[i] + MIN_SEG_LEN_MM) {
                    val segLen = (cumDist[i] - cumDist[i - 1]).coerceAtLeast(MIN_SEG_LEN_MM)
                    val t = ((d - cumDist[i - 1]) / segLen).coerceIn(0.0, 1.0)
                    return closed[i - 1] + (closed[i] - closed[i - 1]) * t
                }
            }
            return closed.last()
        }

        private fun appendLoopSegments(
            target: MutableList<ToolpathSegment>,
            points: List<Vec2>,
            closed: Boolean,
            z: Float,
            layerHeightMm: Double,
            lineWidthMm: Double,
            feedrateMmPerS: Double,
            moveType: MoveType,
            amsSlot1Based: Int,
            hotendIndex: Int,
        ) {
            if (points.size < 2) {
                return
            }
            val edgeCount = if (closed) points.size else points.size - 1
            for (i in 0 until edgeCount) {
                val a = points[i]
                val b = points[(i + 1) % points.size]
                val len = a.distanceTo(b)
                if (len >= MIN_SEG_LEN_MM) {
                    val extrudedMm3 = len * lineWidthMm * layerHeightMm
                    target +=
                        ToolpathSegment(
                            startX = a.x.toFloat(),
                            startY = a.y.toFloat(),
                            startZ = z,
                            endX = b.x.toFloat(),
                            endY = b.y.toFloat(),
                            endZ = z,
                            moveType = moveType,
                            extrudedMm3 = extrudedMm3,
                            feedrateMmPerS = feedrateMmPerS,
                            amsSlot1Based = amsSlot1Based,
                            hotendIndex = hotendIndex,
                        )
                }
            }
        }

        private fun capSpeed(targetSpeedMmPerS: Double, lineWidthMm: Double, layerHeightMm: Double, maxVolumetricFlow: Double): Double {
            val crossSection = (lineWidthMm * layerHeightMm).coerceAtLeast(MIN_SEG_LEN_MM)
            val flowCapSpeed = maxVolumetricFlow.coerceAtLeast(0.5) / crossSection
            return minOf(targetSpeedMmPerS, flowCapSpeed).coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        }
    }
}
