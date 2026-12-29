package com.foldslice.slicercore.engine

import com.foldslice.slicercore.gcode.BambuGcodeEmitter
import com.foldslice.slicercore.gcode.CustomGcodeValidator
import com.foldslice.slicercore.infill.SkinAndInfillGenerator
import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicingEngine
import com.foldslice.slicercore.model.ToolpathSegment
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.slice.LayerSliceSpec
import com.foldslice.slicercore.slice.PlanarSlicer
import com.foldslice.slicercore.slice.PolygonRegion2D
import com.foldslice.slicercore.slice.Rect2D
import com.foldslice.slicercore.support.LayerSupportPaths
import com.foldslice.slicercore.support.SupportGenerator

private const val BOUNDS_TOLERANCE_MM: Double = 1e-3
private const val MIN_FEEDRATE_MM_PER_S: Double = 1.0
private const val MIN_SEG_LEN_MM: Double = 1e-4
private const val PRIME_TOWER_MARGIN_MM: Double = 4.0
private const val PRIME_TOWER_DEFAULT_DEPTH_MM: Double = 12.0
private const val PROGRESS_VALIDATE: Float = 0.05f
private const val PROGRESS_SLICE: Float = 0.15f
private const val PROGRESS_SUPPORT: Float = 0.35f
private const val PROGRESS_PLAN_BASE: Float = 0.40f
private const val PROGRESS_PLAN_SPAN: Float = 0.50f
private const val PROGRESS_EMIT: Float = 0.92f

class FoldSliceEngine : SlicingEngine {
    override fun slice(
        plateName: String,
        objects: List<PlateObject>,
        config: SlicerConfig,
        isCancelled: () -> Boolean,
        onProgress: (Float, String) -> Unit,
    ): SlicedPlate {
        checkCancelled(isCancelled)
        if (objects.isEmpty()) {
            throw SlicerException.InvalidGeometry("Cannot slice an empty build plate.")
        }

        val printer = config.resolvedPrinter()
        val effectiveConfig = clampConfigToPrinter(config, printer)
        val printableBounds = printer.effectivePrintableBounds(effectiveConfig.hotendMode)

        val customStartLines =
            CustomGcodeValidator.validate(effectiveConfig.customStartGcode, printer, effectiveConfig.hotendMode, "Custom start G-code")
        val customEndLines =
            CustomGcodeValidator.validate(effectiveConfig.customEndGcode, printer, effectiveConfig.hotendMode, "Custom end G-code")

        onProgress(PROGRESS_VALIDATE, "Validating geometry & bounds")
        val worldMeshes = validateAndTransformObjects(objects, printableBounds, isCancelled)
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
        val supportsByLayer =
            SupportGenerator.generate(
                meshes = worldMeshes.map { it.worldMesh },
                schedule = schedule,
                combinedLayerRegions = combinedLayerRegions,
                printableBounds = printableBounds,
                config = effectiveConfig,
            )
        val adhesionLoops =
            PlanarSlicer.generateAdhesionLoops(
                layer0Regions = combinedLayerRegions.firstOrNull().orEmpty(),
                objectBounds = worldMeshes.map { it.bounds },
                config = effectiveConfig,
            )
        val primeTowerRect = resolvePrimeTowerRect(worldMeshes, printableBounds, effectiveConfig)

        val context =
            LayerBuildContext(
                worldMeshes = worldMeshes,
                regionsPerObjectPerLayer = regionsPerObjectPerLayer,
                supportsByLayer = supportsByLayer,
                adhesionLoops = adhesionLoops,
                primeTowerRect = primeTowerRect,
                config = effectiveConfig,
            )
        val layers =
            schedule.map { spec ->
                checkCancelled(isCancelled)
                val fraction = PROGRESS_PLAN_BASE + PROGRESS_PLAN_SPAN * (spec.index.toFloat() / schedule.size.toFloat())
                onProgress(fraction, "Planning layer ${spec.index + 1} / ${schedule.size}")
                context.buildLayer(spec)
            }

        checkCancelled(isCancelled)
        onProgress(PROGRESS_EMIT, "Emitting Bambu G-code")
        val emitted =
            BambuGcodeEmitter.emit(plateName, printer, effectiveConfig, layers, customStartLines, customEndLines)

        onProgress(1.0f, "Complete")
        return SlicedPlate(
            plateName = plateName,
            printerPreset = printer,
            config = effectiveConfig,
            layers = layers,
            gcode = emitted.gcode,
            summary = emitted.summary,
        )
    }

    private fun validateAndTransformObjects(
        objects: List<PlateObject>,
        printableBounds: BoundingBox3,
        isCancelled: () -> Boolean,
    ): List<WorldObjectData> =
        objects.map { obj ->
            checkCancelled(isCancelled)
            val worldMesh = obj.transformedMesh()
            if (worldMesh.triangles.isEmpty()) {
                throw SlicerException.InvalidGeometry("Object '${obj.name}' has no triangles to slice.")
            }
            val bounds = worldMesh.bounds
            if (!bounds.isWithin(printableBounds, BOUNDS_TOLERANCE_MM)) {
                throw SlicerException.OutOfPrintableBounds(
                    objectName = obj.name,
                    objectBounds = bounds,
                    printableBounds = printableBounds,
                )
            }
            WorldObjectData(plateObject = obj, worldMesh = worldMesh, bounds = bounds)
        }

    private fun resolvePrimeTowerRect(
        worldMeshes: List<WorldObjectData>,
        printableBounds: BoundingBox3,
        config: SlicerConfig,
    ): Rect2D? {
        val uniqueSlots = worldMeshes.map { it.plateObject.amsSlot1Based }.toSet()
        val uniqueHotends = worldMeshes.map { it.plateObject.hotendIndex }.toSet()
        val needsPrimeTower =
            config.primeTowerEnabled &&
                (uniqueSlots.size > 1 || (uniqueHotends.size > 1 && config.hotendMode == HotendMode.DUAL))
        return if (needsPrimeTower) {
            choosePrimeTowerRect(printableBounds, worldMeshes.map { it.bounds }, config.primeTowerWidthMm)
        } else {
            null
        }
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
            val segments = mutableListOf<ToolpathSegment>()

            if (isFirstLayer) {
                appendAdhesion(segments, zFloat, layerH)
            }
            appendSupports(segments, spec.index, zFloat, layerH, isFirstLayer)
            appendPrimeTower(segments, zFloat, layerH, isFirstLayer)
            appendObjects(segments, spec, zFloat, layerH, isFirstLayer)

            return SlicedLayer(index = spec.index, zHeightMm = spec.zTopMm, layerHeightMm = layerH, segments = segments)
        }

        private fun appendAdhesion(
            segments: MutableList<ToolpathSegment>,
            zFloat: Float,
            layerH: Double,
        ) {
            val speed = capSpeed(config.firstLayerSpeedMmPerS, config.defaultLineWidthMm, layerH, config)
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
        ) {
            val layerSupports = supportsByLayer[layerIdx] ?: return
            val baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.supportSpeedMmPerS
            val supSpeed = capSpeed(baseSpeed, config.defaultLineWidthMm, layerH, config)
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
        ) {
            val rect = primeTowerRect ?: return
            val baseSpeed = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.innerWallSpeedMmPerS
            val ptSpeed = capSpeed(baseSpeed, config.defaultLineWidthMm, layerH, config)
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
        ) {
            for (objIdx in worldMeshes.indices) {
                val obj = worldMeshes[objIdx].plateObject
                val allObjLayers = regionsPerObjectPerLayer[objIdx]
                for (region in allObjLayers[spec.index]) {
                    val (walls, coreRegions) = PlanarSlicer.generateWallsAndCore(region, config, spec.index, refPoint)
                    for (wall in walls) {
                        val width = if (wall.isOuterWall) config.outerWallLineWidthMm else config.innerWallLineWidthMm
                        val baseSpeed =
                            when {
                                isFirstLayer -> config.firstLayerSpeedMmPerS
                                wall.isOuterWall -> config.outerWallSpeedMmPerS
                                else -> config.innerWallSpeedMmPerS
                            }
                        val feed = capSpeed(baseSpeed, width, layerH, config)
                        val moveType = if (wall.isOuterWall) MoveType.OUTER_WALL else MoveType.INNER_WALL
                        appendLoopSegments(
                            segments,
                            wall.points,
                            true,
                            zFloat,
                            layerH,
                            width,
                            feed,
                            moveType,
                            obj.amsSlot1Based,
                            obj.hotendIndex,
                        )
                        refPoint = wall.points.firstOrNull() ?: refPoint
                    }
                    appendInfill(segments, spec, allObjLayers, coreRegions, obj, zFloat, layerH, isFirstLayer)
                }
            }
        }

        private fun appendInfill(
            segments: MutableList<ToolpathSegment>,
            spec: LayerSliceSpec,
            allObjLayers: List<List<PolygonRegion2D>>,
            coreRegions: List<PolygonRegion2D>,
            obj: PlateObject,
            zFloat: Float,
            layerH: Double,
            isFirstLayer: Boolean,
        ) {
            val infillResult = SkinAndInfillGenerator.generate(spec.index, spec.zTopMm, allObjLayers, coreRegions, config)
            val skinBase = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.topSurfaceSpeedMmPerS
            val skinFeed = capSpeed(skinBase, config.topSurfaceLineWidthMm, layerH, config)
            for (path in infillResult.skinPaths) {
                appendLoopSegments(
                    segments,
                    path,
                    false,
                    zFloat,
                    layerH,
                    config.topSurfaceLineWidthMm,
                    skinFeed,
                    MoveType.TOP_BOTTOM_SKIN,
                    obj.amsSlot1Based,
                    obj.hotendIndex,
                )
            }
            val sparseBase = if (isFirstLayer) config.firstLayerSpeedMmPerS else config.sparseInfillSpeedMmPerS
            val sparseFeed = capSpeed(sparseBase, config.sparseInfillLineWidthMm, layerH, config)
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
    }

    private fun clampConfigToPrinter(
        config: SlicerConfig,
        printer: PrinterPreset,
    ): SlicerConfig {
        val resolvedHotend = if (!printer.isDualNozzle) HotendMode.SINGLE else config.hotendMode
        val resolvedChamber = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0
        return config.copy(
            hotendMode = resolvedHotend,
            nozzleTempFirstLayerC = config.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC),
            nozzleTempOtherLayersC = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC),
            bedTempFirstLayerC = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC),
            bedTempOtherLayersC = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC),
            chamberTempC = resolvedChamber,
        )
    }

    private fun choosePrimeTowerRect(
        bounds: BoundingBox3,
        objectBounds: List<BoundingBox3>,
        requestedWidthMm: Double,
    ): Rect2D? {
        val w = requestedWidthMm.coerceIn(10.0, (bounds.sizeX - 2 * PRIME_TOWER_MARGIN_MM).coerceAtLeast(10.0))
        val h = PRIME_TOWER_DEFAULT_DEPTH_MM.coerceAtMost((bounds.sizeY - 2 * PRIME_TOWER_MARGIN_MM).coerceAtLeast(8.0))
        val candidates =
            listOf(
                Rect2D(
                    bounds.max.x - PRIME_TOWER_MARGIN_MM - w,
                    bounds.max.y - PRIME_TOWER_MARGIN_MM - h,
                    bounds.max.x - PRIME_TOWER_MARGIN_MM,
                    bounds.max.y - PRIME_TOWER_MARGIN_MM,
                ),
                Rect2D(
                    bounds.min.x + PRIME_TOWER_MARGIN_MM,
                    bounds.max.y - PRIME_TOWER_MARGIN_MM - h,
                    bounds.min.x + PRIME_TOWER_MARGIN_MM + w,
                    bounds.max.y - PRIME_TOWER_MARGIN_MM,
                ),
                Rect2D(
                    bounds.max.x - PRIME_TOWER_MARGIN_MM - w,
                    bounds.min.y + PRIME_TOWER_MARGIN_MM,
                    bounds.max.x - PRIME_TOWER_MARGIN_MM,
                    bounds.min.y + PRIME_TOWER_MARGIN_MM + h,
                ),
                Rect2D(
                    bounds.min.x + PRIME_TOWER_MARGIN_MM,
                    bounds.min.y + PRIME_TOWER_MARGIN_MM,
                    bounds.min.x + PRIME_TOWER_MARGIN_MM + w,
                    bounds.min.y + PRIME_TOWER_MARGIN_MM + h,
                ),
            )
        val occupied = objectBounds.map { Rect2D(it.min.x, it.min.y, it.max.x, it.max.y) }
        return candidates.firstOrNull { cand -> occupied.none { it.intersects(cand, pad = 2.0) } }
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw SlicerException.Cancelled()
        }
    }

    private data class WorldObjectData(
        val plateObject: PlateObject,
        val worldMesh: Mesh3D,
        val bounds: BoundingBox3,
    )

    companion object {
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

        private fun capSpeed(
            targetSpeedMmPerS: Double,
            lineWidthMm: Double,
            layerHeightMm: Double,
            config: SlicerConfig,
        ): Double {
            val crossSection = (lineWidthMm * layerHeightMm).coerceAtLeast(MIN_SEG_LEN_MM)
            val flowCapSpeed = config.maxVolumetricFlowMm3PerS / crossSection
            return minOf(targetSpeedMmPerS, flowCapSpeed).coerceAtLeast(MIN_FEEDRATE_MM_PER_S)
        }
    }
}
