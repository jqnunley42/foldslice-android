package com.foldslice.bambu3mf.thumbnail

import com.foldslice.slicercore.model.AmsSlotConfig
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.ToolpathBuffer
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin orthographic top-down RGBA software rasterizer for Bambu `.gcode.3mf`
 * `Metadata/plate_<i>.png` thumbnails.
 *
 * Uses zero `java.awt.*`, `javax.imageio.*`, or `android.graphics.*` dependencies.
 */
object PlateThumbnailRenderer {
    const val DEFAULT_WIDTH: Int = 512
    const val DEFAULT_HEIGHT: Int = 512

    private const val FLOATS_PER_SEGMENT: Int = 6
    private const val BYTE_MASK: Int = 0xFF
    private const val PLATE_PADDING_FRACTION: Double = 0.08
    private const val PLATE_CORNER_RADIUS_FRACTION: Double = 0.04
    private const val MINOR_GRID_MM: Double = 10.0
    private const val MAJOR_GRID_MM: Double = 50.0
    private const val ORIGIN_AXIS_MM: Double = 18.0
    private const val DUAL_DASH_PERIOD_PX: Int = 10
    private const val DUAL_DASH_ON_PX: Int = 6
    private const val SHADOW_OFFSET_Y_PX: Int = 6
    private const val BORDER_THICKNESS_PX: Double = 1.6
    private const val Z_EPSILON: Double = 1e-6
    private const val BARY_EPSILON: Double = -1e-5
    private const val MIN_SHADE: Double = 0.48
    private const val Z_SHADE_SPAN: Double = 0.52
    private const val AMBIENT_STRENGTH: Double = 0.28
    private const val DIFFUSE_STRENGTH: Double = 0.62
    private const val SPECULAR_STRENGTH: Double = 0.18
    private const val SPECULAR_POWER: Double = 24.0
    private const val MESH_Z_LIFT: Double = 0.15
    private const val DEFAULT_DIM_FLOOR: Double = 1.0
    private const val ORIGIN_DOT_RADIUS_PX: Int = 2
    private const val ORIGIN_DOT_RADIUS_SQ: Int = 4
    private const val SKIN_ACCENT_MIX: Double = 0.15
    private const val INNER_WALL_SHADE: Double = 0.85
    private const val INFILL_SHADE: Double = 0.72
    private const val MULTIPLE_EPSILON: Double = 1e-4

    private val BG_COLOR: Int = PngEncoder.packRgba(0x10, 0x13, 0x17)
    private val SHADOW_COLOR: Int = PngEncoder.packRgba(0x06, 0x08, 0x0B, 0xB0)
    private val PLATE_TOP_COLOR: Int = PngEncoder.packRgba(0x23, 0x28, 0x30)
    private val PLATE_BOTTOM_COLOR: Int = PngEncoder.packRgba(0x19, 0x1D, 0x24)
    private val PLATE_BORDER_COLOR: Int = PngEncoder.packRgba(0x40, 0x4A, 0x58)
    private val MINOR_GRID_COLOR: Int = PngEncoder.packRgba(0x36, 0x40, 0x4E, 0x6E)
    private val MAJOR_GRID_COLOR: Int = PngEncoder.packRgba(0x4F, 0x5C, 0x6E, 0xAA)
    private val DUAL_LEFT_ONLY_TINT: Int = PngEncoder.packRgba(0x29, 0xB6, 0xF6, 0x24)
    private val DUAL_RIGHT_ONLY_TINT: Int = PngEncoder.packRgba(0xFF, 0xA7, 0x26, 0x24)
    private val DUAL_BOUNDARY_COLOR: Int = PngEncoder.packRgba(0xFF, 0xB3, 0x00, 0xDC)
    private val ORIGIN_X_COLOR: Int = PngEncoder.packRgba(0xEF, 0x53, 0x50, 0xE6)
    private val ORIGIN_Y_COLOR: Int = PngEncoder.packRgba(0x66, 0xBB, 0x6A, 0xE6)
    private val ORIGIN_DOT_COLOR: Int = PngEncoder.packRgba(0xFF, 0xFF, 0xFF, 0xF0)
    private val DEFAULT_FILAMENT_COLOR: Int = PngEncoder.packRgba(0x00, 0xAE, 0x42)
    private val SUPPORT_COLOR: Int = PngEncoder.packRgba(0x26, 0xA6, 0x9A)
    private val SKIRT_BRIM_COLOR: Int = PngEncoder.packRgba(0x29, 0xB6, 0xF6)
    private val PRIME_TOWER_COLOR: Int = PngEncoder.packRgba(0xFF, 0xA7, 0x26)
    private val OUTLINE_FALLBACK_COLOR: Int = PngEncoder.packRgba(0xFF, 0x70, 0x43)

    private val LIGHT_DIR: Vec3 = Vec3(-0.35, 0.45, 0.82).normalized()
    private val VIEW_DIR: Vec3 = Vec3.UNIT_Z
    private val HALF_VEC: Vec3 = (LIGHT_DIR + VIEW_DIR).normalized()

    fun renderPlateThumbnail(
        slicedPlate: SlicedPlate,
        objects: List<PlateObject>,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): ByteArray {
        val pixels = renderToRgbaPixels(slicedPlate, objects, width, height)
        return PngEncoder.encodeRgba(width, height, pixels)
    }

    /**
     * Renders a top-down mesh-fallback thumbnail for an unsliced plate using [printer] and [config].
     */
    fun renderPlateThumbnail(
        printer: PrinterPreset,
        config: SlicerConfig,
        objects: List<PlateObject>,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): ByteArray {
        val pixels = renderToRgbaPixels(printer, config, objects, width, height)
        return PngEncoder.encodeRgba(width, height, pixels)
    }

    fun renderToRgbaPixels(
        slicedPlate: SlicedPlate,
        objects: List<PlateObject>,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): IntArray {
        require(width > 0) { "Thumbnail width must be positive, got $width" }
        require(height > 0) { "Thumbnail height must be positive, got $height" }

        val canvas = RgbaCanvas(width, height, BG_COLOR)
        val printer = slicedPlate.printerPreset
        val projection = PlateProjection.create(width, height, printer)

        drawBuildPlate(canvas, projection, printer)
        val slotColors = buildSlotColorMap(slicedPlate.config.amsSlots)
        val drewToolpaths = drawToolpathBuffer(canvas, projection, slicedPlate.toolpathBuffer, slotColors)
        if (!drewToolpaths) {
            drawObjectsTopDown(canvas, projection, objects, slotColors)
        }

        drawOriginAccent(canvas, projection)
        return canvas.pixels
    }

    fun renderToRgbaPixels(
        printer: PrinterPreset,
        config: SlicerConfig,
        objects: List<PlateObject>,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): IntArray {
        require(width > 0) { "Thumbnail width must be positive, got $width" }
        require(height > 0) { "Thumbnail height must be positive, got $height" }

        val canvas = RgbaCanvas(width, height, BG_COLOR)
        val projection = PlateProjection.create(width, height, printer)
        drawBuildPlate(canvas, projection, printer)
        val slotColors = buildSlotColorMap(config.amsSlots)
        drawObjectsTopDown(canvas, projection, objects, slotColors)
        drawOriginAccent(canvas, projection)
        return canvas.pixels
    }

    private fun buildSlotColorMap(slots: List<AmsSlotConfig>): Map<Int, Int> {
        val map = LinkedHashMap<Int, Int>(slots.size)
        for (slot in slots) {
            map[slot.slot1Based] = PngEncoder.parseHexColor(slot.resolvedColorHex(), DEFAULT_FILAMENT_COLOR)
        }
        return map
    }

    private fun isPrintableFinite(buffer: ToolpathBuffer, segIdx: Int): Boolean {
        val moveType = buffer.moveTypeAt(segIdx)
        if (moveType == MoveType.TRAVEL) {
            return false
        }
        val base = segIdx * FLOATS_PER_SEGMENT
        val ep = buffer.endpointsMm
        return ep[base].isFinite() &&
            ep[base + 1].isFinite() &&
            ep[base + 2].isFinite() &&
            ep[base + 3].isFinite() &&
            ep[base + 4].isFinite() &&
            ep[base + 5].isFinite()
    }

    private fun drawBuildPlate(canvas: RgbaCanvas, proj: PlateProjection, printer: PrinterPreset) {
        val plateMinX = proj.plateLeftPx
        val plateMaxX = proj.plateRightPx
        val plateMinY = proj.plateTopPx
        val plateMaxY = proj.plateBottomPx
        val radius = min(plateMaxX - plateMinX, plateMaxY - plateMinY) * PLATE_CORNER_RADIUS_FRACTION

        drawPlateShadow(canvas, plateMinX, plateMinY, plateMaxX, plateMaxY, radius)
        drawPlateSurfaceAndZones(canvas, proj, printer, radius)
        drawPlateGrid(canvas, proj, printer, radius)
        drawDualNozzleBoundaries(canvas, proj, printer, radius)
        drawPlateBorder(canvas, plateMinX, plateMinY, plateMaxX, plateMaxY, radius)
    }

    private fun drawPlateShadow(canvas: RgbaCanvas, minX: Double, minY: Double, maxX: Double, maxY: Double, radius: Double) {
        val startX = floor(minX).toInt().coerceIn(0, canvas.width - 1)
        val endX = ceil(maxX).toInt().coerceIn(0, canvas.width - 1)
        val startY = floor(minY + SHADOW_OFFSET_Y_PX).toInt().coerceIn(0, canvas.height - 1)
        val endY = ceil(maxY + SHADOW_OFFSET_Y_PX).toInt().coerceIn(0, canvas.height - 1)
        for (py in startY..endY) {
            val worldPy = py - SHADOW_OFFSET_Y_PX
            for (px in startX..endX) {
                if (isInsideRoundedRect(px + 0.5, worldPy + 0.5, minX, minY, maxX, maxY, radius)) {
                    canvas.blendPixel(px, py, SHADOW_COLOR)
                }
            }
        }
    }

    private fun drawPlateSurfaceAndZones(canvas: RgbaCanvas, proj: PlateProjection, printer: PrinterPreset, radius: Double) {
        val startX = floor(proj.plateLeftPx).toInt().coerceIn(0, canvas.width - 1)
        val endX = ceil(proj.plateRightPx).toInt().coerceIn(0, canvas.width - 1)
        val startY = floor(proj.plateTopPx).toInt().coerceIn(0, canvas.height - 1)
        val endY = ceil(proj.plateBottomPx).toInt().coerceIn(0, canvas.height - 1)
        val heightSpan = (proj.plateBottomPx - proj.plateTopPx).coerceAtLeast(DEFAULT_DIM_FLOOR)

        val overlapStartX = printer.dualOverlapOffsetXMm
        val overlapEndX = printer.dualOverlapOffsetXMm + printer.dualOverlapWidthMm

        for (py in startY..endY) {
            val t = ((py + 0.5 - proj.plateTopPx) / heightSpan).coerceIn(0.0, 1.0)
            val baseColor = lerpColor(PLATE_TOP_COLOR, PLATE_BOTTOM_COLOR, t)
            for (px in startX..endX) {
                if (isInsideRoundedRect(
                        px + 0.5,
                        py + 0.5,
                        proj.plateLeftPx,
                        proj.plateTopPx,
                        proj.plateRightPx,
                        proj.plateBottomPx,
                        radius,
                    )
                ) {
                    canvas.setPixel(px, py, baseColor)
                    if (printer.isDualNozzle) {
                        val mmX = proj.pxToMmX(px + 0.5)
                        if (mmX < overlapStartX) {
                            canvas.blendPixel(px, py, DUAL_LEFT_ONLY_TINT)
                        } else if (mmX > overlapEndX) {
                            canvas.blendPixel(px, py, DUAL_RIGHT_ONLY_TINT)
                        }
                    }
                }
            }
        }
    }

    private fun drawPlateGrid(canvas: RgbaCanvas, proj: PlateProjection, printer: PrinterPreset, radius: Double) {
        val clip = RoundedRectClip(proj.plateLeftPx, proj.plateTopPx, proj.plateRightPx, proj.plateBottomPx, radius)
        drawVerticalGridLines(canvas, proj, printer, MINOR_GRID_MM, MINOR_GRID_COLOR, clip, skipMajor = true)
        drawHorizontalGridLines(canvas, proj, printer, MINOR_GRID_MM, MINOR_GRID_COLOR, clip, skipMajor = true)
        drawVerticalGridLines(canvas, proj, printer, MAJOR_GRID_MM, MAJOR_GRID_COLOR, clip, skipMajor = false)
        drawHorizontalGridLines(canvas, proj, printer, MAJOR_GRID_MM, MAJOR_GRID_COLOR, clip, skipMajor = false)
    }

    private fun drawVerticalGridLines(
        canvas: RgbaCanvas,
        proj: PlateProjection,
        printer: PrinterPreset,
        stepMm: Double,
        color: Int,
        clip: RoundedRectClip,
        skipMajor: Boolean,
    ) {
        val topY = ceil(proj.plateTopPx).toInt().coerceIn(0, canvas.height - 1)
        val bottomY = floor(proj.plateBottomPx).toInt().coerceIn(0, canvas.height - 1)
        var xMm = stepMm
        while (xMm < printer.printableWidthMm - Z_EPSILON) {
            if (!skipMajor || !isMultipleOf(xMm, MAJOR_GRID_MM)) {
                val px = proj.mmToPxX(xMm).roundToInt()
                for (py in topY..bottomY) {
                    if (clip.contains(px + 0.5, py + 0.5)) {
                        canvas.blendPixel(px, py, color)
                    }
                }
            }
            xMm += stepMm
        }
    }

    private fun drawHorizontalGridLines(
        canvas: RgbaCanvas,
        proj: PlateProjection,
        printer: PrinterPreset,
        stepMm: Double,
        color: Int,
        clip: RoundedRectClip,
        skipMajor: Boolean,
    ) {
        val leftX = ceil(proj.plateLeftPx).toInt().coerceIn(0, canvas.width - 1)
        val rightX = floor(proj.plateRightPx).toInt().coerceIn(0, canvas.width - 1)
        var yMm = stepMm
        while (yMm < printer.printableDepthMm - Z_EPSILON) {
            if (!skipMajor || !isMultipleOf(yMm, MAJOR_GRID_MM)) {
                val py = proj.mmToPxY(yMm).roundToInt()
                for (px in leftX..rightX) {
                    if (clip.contains(px + 0.5, py + 0.5)) {
                        canvas.blendPixel(px, py, color)
                    }
                }
            }
            yMm += stepMm
        }
    }

    private fun drawDualNozzleBoundaries(canvas: RgbaCanvas, proj: PlateProjection, printer: PrinterPreset, radius: Double) {
        if (!printer.isDualNozzle) {
            return
        }
        val clip = RoundedRectClip(proj.plateLeftPx, proj.plateTopPx, proj.plateRightPx, proj.plateBottomPx, radius)
        val boundariesMm =
            listOf(
                printer.dualOverlapOffsetXMm,
                printer.dualOverlapOffsetXMm + printer.dualOverlapWidthMm,
            )
        val topY = ceil(proj.plateTopPx).toInt().coerceIn(0, canvas.height - 1)
        val bottomY = floor(proj.plateBottomPx).toInt().coerceIn(0, canvas.height - 1)
        for (boundaryMm in boundariesMm) {
            if (boundaryMm > Z_EPSILON && boundaryMm < printer.printableWidthMm - Z_EPSILON) {
                val px = proj.mmToPxX(boundaryMm).roundToInt()
                for (py in topY..bottomY) {
                    val isDashOn = ((py - topY) % DUAL_DASH_PERIOD_PX) < DUAL_DASH_ON_PX
                    if (isDashOn && clip.contains(px + 0.5, py + 0.5)) {
                        canvas.blendPixel(px, py, DUAL_BOUNDARY_COLOR)
                        canvas.blendPixel(px + 1, py, DUAL_BOUNDARY_COLOR)
                    }
                }
            }
        }
    }

    private fun drawPlateBorder(canvas: RgbaCanvas, minX: Double, minY: Double, maxX: Double, maxY: Double, radius: Double) {
        val startX = floor(minX - 2.0).toInt().coerceIn(0, canvas.width - 1)
        val endX = ceil(maxX + 2.0).toInt().coerceIn(0, canvas.width - 1)
        val startY = floor(minY - 2.0).toInt().coerceIn(0, canvas.height - 1)
        val endY = ceil(maxY + 2.0).toInt().coerceIn(0, canvas.height - 1)
        for (py in startY..endY) {
            for (px in startX..endX) {
                val dist = abs(roundedRectSignedDistance(px + 0.5, py + 0.5, minX, minY, maxX, maxY, radius))
                if (dist <= BORDER_THICKNESS_PX) {
                    val alpha = ((1.0 - dist / BORDER_THICKNESS_PX) * PngEncoder.FULL_ALPHA).roundToInt()
                    val r = PngEncoder.unpackRed(PLATE_BORDER_COLOR)
                    val g = PngEncoder.unpackGreen(PLATE_BORDER_COLOR)
                    val b = PngEncoder.unpackBlue(PLATE_BORDER_COLOR)
                    canvas.blendPixel(px, py, PngEncoder.packRgba(r, g, b, alpha))
                }
            }
        }
    }

    private fun drawOriginAccent(canvas: RgbaCanvas, proj: PlateProjection) {
        val ox = proj.mmToPxX(0.0)
        val oy = proj.mmToPxY(0.0)
        val xEnd = proj.mmToPxX(ORIGIN_AXIS_MM)
        val yEnd = proj.mmToPxY(ORIGIN_AXIS_MM)
        canvas.drawLine(ox, oy, xEnd, oy, ORIGIN_X_COLOR, thick = true)
        canvas.drawLine(ox, oy, ox, yEnd, ORIGIN_Y_COLOR, thick = true)
        val dotX = ox.roundToInt()
        val dotY = oy.roundToInt()
        for (dy in -ORIGIN_DOT_RADIUS_PX..ORIGIN_DOT_RADIUS_PX) {
            for (dx in -ORIGIN_DOT_RADIUS_PX..ORIGIN_DOT_RADIUS_PX) {
                if (dx * dx + dy * dy <= ORIGIN_DOT_RADIUS_SQ) {
                    canvas.blendPixel(dotX + dx, dotY + dy, ORIGIN_DOT_COLOR)
                }
            }
        }
    }

    private fun drawToolpathBuffer(canvas: RgbaCanvas, proj: PlateProjection, buffer: ToolpathBuffer, slotColors: Map<Int, Int>): Boolean {
        if (buffer.segmentCount == 0) {
            return false
        }
        val layerCount = if (buffer.layerCount > 0) buffer.layerCount else 1
        var drewAny = false
        val ep = buffer.endpointsMm
        val slots = buffer.amsSlots1Based

        for (layerIdx in 0 until layerCount) {
            val startSeg = if (buffer.layerCount > 0) buffer.startSegmentForLayer(layerIdx) else 0
            val endSeg = if (buffer.layerCount > 0) buffer.endSegmentForLayer(layerIdx) else buffer.segmentCount
            val zNorm = if (layerCount <= 1) 1.0 else (layerIdx.toDouble() / (layerCount - 1).toDouble()).coerceIn(0.0, 1.0)
            val shade = MIN_SHADE + Z_SHADE_SPAN * zNorm

            for (segIdx in startSeg until endSeg) {
                if (!isPrintableFinite(buffer, segIdx)) {
                    continue
                }
                val moveType = buffer.moveTypeAt(segIdx)
                val base = segIdx * FLOATS_PER_SEGMENT
                val amsSlot1Based = slots[segIdx].toInt() and BYTE_MASK
                val baseColor = resolveSegmentColor(moveType, amsSlot1Based, slotColors)
                val shadedColor = scaleRgb(baseColor, shade)
                val isThick =
                    moveType == MoveType.OUTER_WALL ||
                        moveType == MoveType.TOP_BOTTOM_SKIN ||
                        moveType == MoveType.PRIME_TOWER

                canvas.drawLine(
                    x0 = proj.mmToPxX(ep[base].toDouble()),
                    y0 = proj.mmToPxY(ep[base + 1].toDouble()),
                    x1 = proj.mmToPxX(ep[base + 3].toDouble()),
                    y1 = proj.mmToPxY(ep[base + 4].toDouble()),
                    color = shadedColor,
                    thick = isThick,
                )
                drewAny = true
            }
        }
        return drewAny
    }

    private fun resolveSegmentColor(moveType: MoveType, amsSlot1Based: Int, slotColors: Map<Int, Int>): Int {
        val filamentColor = slotColors[amsSlot1Based] ?: DEFAULT_FILAMENT_COLOR
        return when (moveType) {
            MoveType.OUTER_WALL -> filamentColor
            MoveType.TOP_BOTTOM_SKIN -> lerpColor(filamentColor, OUTLINE_FALLBACK_COLOR, SKIN_ACCENT_MIX)
            MoveType.INNER_WALL -> scaleRgb(filamentColor, INNER_WALL_SHADE)
            MoveType.SPARSE_INFILL -> scaleRgb(filamentColor, INFILL_SHADE)
            MoveType.SUPPORT -> SUPPORT_COLOR
            MoveType.SKIRT_BRIM -> SKIRT_BRIM_COLOR
            MoveType.PRIME_TOWER -> PRIME_TOWER_COLOR
            MoveType.TRAVEL -> filamentColor
        }
    }

    private fun drawObjectsTopDown(canvas: RgbaCanvas, proj: PlateProjection, objects: List<PlateObject>, slotColors: Map<Int, Int>) {
        val renderTris = ArrayList<ColoredTriangle>()
        var minZ = Double.POSITIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY

        for (obj in objects) {
            val mesh = obj.transformedMesh()
            val baseColor = slotColors[obj.amsSlot1Based] ?: DEFAULT_FILAMENT_COLOR
            val hasPositiveZ = mesh.triangles.any { it.unitNormal.z > Z_EPSILON }
            for (tri in mesh.triangles) {
                val n = tri.unitNormal
                val visible =
                    n.lengthSquared > Z_EPSILON &&
                        if (hasPositiveZ) n.z > Z_EPSILON else abs(n.z) > Z_EPSILON
                if (visible) {
                    val orientedNormal = if (n.z < 0.0) -n else n
                    renderTris += ColoredTriangle(tri, orientedNormal, baseColor)
                    if (tri.minZ < minZ) minZ = tri.minZ
                    if (tri.maxZ > maxZ) maxZ = tri.maxZ
                }
            }
        }

        if (renderTris.isEmpty()) {
            return
        }

        val zBuffer = FloatArray(canvas.width * canvas.height) { Float.NEGATIVE_INFINITY }
        val zSpan = (maxZ - minZ).coerceAtLeast(Z_EPSILON)

        for (item in renderTris) {
            val tri = item.triangle
            val x0 = proj.mmToPxX(tri.v0.x)
            val y0 = proj.mmToPxY(tri.v0.y)
            val x1 = proj.mmToPxX(tri.v1.x)
            val y1 = proj.mmToPxY(tri.v1.y)
            val x2 = proj.mmToPxX(tri.v2.x)
            val y2 = proj.mmToPxY(tri.v2.y)
            val zNorm = if (maxZ - minZ <= Z_EPSILON) 1.0 else ((tri.centroid.z - minZ) / zSpan).coerceIn(0.0, 1.0)
            val shade = computeMeshShade(item.normal, zNorm)
            val color = shadeMeshColor(item.baseColor, shade)
            rasterizeTriangle(canvas, zBuffer, x0, y0, tri.v0.z, x1, y1, tri.v1.z, x2, y2, tri.v2.z, color)
        }
    }

    private fun computeMeshShade(normal: Vec3, zNorm: Double): Double {
        val ndotl = max(0.0, normal.dot(LIGHT_DIR))
        val ndoth = max(0.0, normal.dot(HALF_VEC))
        val specular = SPECULAR_STRENGTH * ndoth.pow(SPECULAR_POWER)
        return AMBIENT_STRENGTH + DIFFUSE_STRENGTH * ndotl + MESH_Z_LIFT * zNorm + specular
    }

    private fun shadeMeshColor(baseColor: Int, shade: Double): Int {
        val r = (PngEncoder.unpackRed(baseColor) * shade).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        val g = (PngEncoder.unpackGreen(baseColor) * shade).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        val b = (PngEncoder.unpackBlue(baseColor) * shade).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        return PngEncoder.packRgba(r, g, b, PngEncoder.FULL_ALPHA)
    }

    private fun rasterizeTriangle(
        canvas: RgbaCanvas,
        zBuffer: FloatArray,
        x0: Double,
        y0: Double,
        z0: Double,
        x1: Double,
        y1: Double,
        z1: Double,
        x2: Double,
        y2: Double,
        z2: Double,
        color: Int,
    ) {
        val denom = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
        if (abs(denom) <= Z_EPSILON) {
            return
        }
        val minX = floor(minOf(x0, x1, x2)).toInt().coerceIn(0, canvas.width - 1)
        val maxX = ceil(maxOf(x0, x1, x2)).toInt().coerceIn(0, canvas.width - 1)
        val minY = floor(minOf(y0, y1, y2)).toInt().coerceIn(0, canvas.height - 1)
        val maxY = ceil(maxOf(y0, y1, y2)).toInt().coerceIn(0, canvas.height - 1)

        val invDenom = 1.0 / denom
        for (py in minY..maxY) {
            val sampleY = py + 0.5
            for (px in minX..maxX) {
                val sampleX = px + 0.5
                val w0 = ((y1 - y2) * (sampleX - x2) + (x2 - x1) * (sampleY - y2)) * invDenom
                val w1 = ((y2 - y0) * (sampleX - x2) + (x0 - x2) * (sampleY - y2)) * invDenom
                val w2 = 1.0 - w0 - w1
                if (w0 >= BARY_EPSILON && w1 >= BARY_EPSILON && w2 >= BARY_EPSILON) {
                    val z = (w0 * z0 + w1 * z1 + w2 * z2).toFloat()
                    val idx = py * canvas.width + px
                    if (z > zBuffer[idx]) {
                        zBuffer[idx] = z
                        canvas.pixels[idx] = color
                    }
                }
            }
        }
    }

    private fun isInsideRoundedRect(
        x: Double,
        y: Double,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double,
        radius: Double,
    ): Boolean = roundedRectSignedDistance(x, y, minX, minY, maxX, maxY, radius) <= 0.0

    private fun roundedRectSignedDistance(
        x: Double,
        y: Double,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double,
        radius: Double,
    ): Double {
        val halfW = (maxX - minX) * 0.5
        val halfH = (maxY - minY) * 0.5
        val cx = minX + halfW
        val cy = minY + halfH
        val clampedR = radius.coerceIn(0.0, min(halfW, halfH))
        val qx = abs(x - cx) - (halfW - clampedR)
        val qy = abs(y - cy) - (halfH - clampedR)
        val outsideX = max(qx, 0.0)
        val outsideY = max(qy, 0.0)
        val outsideDist = kotlin.math.sqrt(outsideX * outsideX + outsideY * outsideY)
        val insideDist = min(max(qx, qy), 0.0)
        return outsideDist + insideDist - clampedR
    }

    private fun isMultipleOf(value: Double, step: Double): Boolean {
        val ratio = value / step
        return abs(ratio - ratio.roundToInt()) <= MULTIPLE_EPSILON
    }

    private fun lerpColor(a: Int, b: Int, t: Double): Int {
        val ct = t.coerceIn(0.0, 1.0)
        val r = (PngEncoder.unpackRed(a) * (1.0 - ct) + PngEncoder.unpackRed(b) * ct).roundToInt()
        val g = (PngEncoder.unpackGreen(a) * (1.0 - ct) + PngEncoder.unpackGreen(b) * ct).roundToInt()
        val bl = (PngEncoder.unpackBlue(a) * (1.0 - ct) + PngEncoder.unpackBlue(b) * ct).roundToInt()
        val al = (PngEncoder.unpackAlpha(a) * (1.0 - ct) + PngEncoder.unpackAlpha(b) * ct).roundToInt()
        return PngEncoder.packRgba(r, g, bl, al)
    }

    private fun scaleRgb(color: Int, factor: Double): Int {
        val r = (PngEncoder.unpackRed(color) * factor).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        val g = (PngEncoder.unpackGreen(color) * factor).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        val b = (PngEncoder.unpackBlue(color) * factor).roundToInt().coerceIn(0, PngEncoder.FULL_ALPHA)
        return PngEncoder.packRgba(r, g, b, PngEncoder.unpackAlpha(color))
    }

    private data class RoundedRectClip(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double, val radius: Double) {
        fun contains(x: Double, y: Double): Boolean = isInsideRoundedRect(x, y, minX, minY, maxX, maxY, radius)
    }

    private data class ColoredTriangle(val triangle: Triangle, val normal: Vec3, val baseColor: Int)

    private data class PlateProjection(
        val plateLeftPx: Double,
        val plateRightPx: Double,
        val plateTopPx: Double,
        val plateBottomPx: Double,
        val scalePxPerMm: Double,
        val plateDepthMm: Double,
    ) {
        fun mmToPxX(xMm: Double): Double = plateLeftPx + xMm * scalePxPerMm

        fun mmToPxY(yMm: Double): Double = plateTopPx + (plateDepthMm - yMm) * scalePxPerMm

        fun pxToMmX(px: Double): Double = (px - plateLeftPx) / scalePxPerMm

        companion object {
            fun create(width: Int, height: Int, printer: PrinterPreset): PlateProjection {
                val plateW = printer.printableWidthMm.coerceAtLeast(DEFAULT_DIM_FLOOR)
                val plateD = printer.printableDepthMm.coerceAtLeast(DEFAULT_DIM_FLOOR)
                val padX = width * PLATE_PADDING_FRACTION
                val padY = height * PLATE_PADDING_FRACTION
                val availW = (width - 2.0 * padX).coerceAtLeast(DEFAULT_DIM_FLOOR)
                val availH = (height - 2.0 * padY).coerceAtLeast(DEFAULT_DIM_FLOOR)
                val scale = min(availW / plateW, availH / plateD)
                val drawW = plateW * scale
                val drawH = plateD * scale
                val left = (width - drawW) * 0.5
                val top = (height - drawH) * 0.5
                return PlateProjection(
                    plateLeftPx = left,
                    plateRightPx = left + drawW,
                    plateTopPx = top,
                    plateBottomPx = top + drawH,
                    scalePxPerMm = scale,
                    plateDepthMm = plateD,
                )
            }
        }
    }

    private class RgbaCanvas(val width: Int, val height: Int, fillColor: Int) {
        val pixels: IntArray = IntArray(width * height) { fillColor }

        fun setPixel(x: Int, y: Int, rgba: Int) {
            if (x in 0 until width && y in 0 until height) {
                pixels[y * width + x] = rgba
            }
        }

        fun blendPixel(x: Int, y: Int, srcRgba: Int) {
            if (x !in 0 until width || y !in 0 until height) {
                return
            }
            val idx = y * width + x
            pixels[idx] =
                PngEncoder.blendOver(
                    dstRgba = pixels[idx],
                    srcRed = PngEncoder.unpackRed(srcRgba),
                    srcGreen = PngEncoder.unpackGreen(srcRgba),
                    srcBlue = PngEncoder.unpackBlue(srcRgba),
                    srcAlpha = PngEncoder.unpackAlpha(srcRgba),
                )
        }

        fun drawLine(x0: Double, y0: Double, x1: Double, y1: Double, color: Int, thick: Boolean) {
            val ix0 = x0.roundToInt()
            val iy0 = y0.roundToInt()
            val ix1 = x1.roundToInt()
            val iy1 = y1.roundToInt()

            var cx = ix0
            var cy = iy0
            val dx = abs(ix1 - ix0)
            val dy = abs(iy1 - iy0)
            val sx = if (ix0 < ix1) 1 else -1
            val sy = if (iy0 < iy1) 1 else -1
            var err = dx - dy

            while (true) {
                if (thick) {
                    blendPixel(cx, cy, color)
                    blendPixel(cx + 1, cy, color)
                    blendPixel(cx, cy + 1, color)
                } else {
                    blendPixel(cx, cy, color)
                }
                if (cx == ix1 && cy == iy1) {
                    break
                }
                val e2 = err * 2
                if (e2 > -dy) {
                    err -= dy
                    cx += sx
                }
                if (e2 < dx) {
                    err += dx
                    cy += sy
                }
            }
        }
    }
}
