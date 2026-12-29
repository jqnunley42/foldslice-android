package com.foldslice.slicercore.transform

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicerException

private const val BOUNDS_TOLERANCE_MM: Double = 1e-4

object AutoArranger {
    /**
     * Packs [objects] on the XY build plate inside `printer.effectivePrintableBounds(hotendMode)`
     * using skyline bottom-left bin packing, centers the packed cluster, and drops objects to `Z = 0`.
     */
    fun arrange(
        objects: List<PlateObject>,
        printer: PrinterPreset,
        hotendMode: HotendMode = if (printer.isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
        spacingMm: Double = 4.0,
    ): List<PlateObject> {
        if (objects.isEmpty()) {
            return emptyList()
        }
        if (!spacingMm.isFinite() || spacingMm < 0.0) {
            throw SlicerException.InvalidGeometry("Arrangement spacing must be finite and non-negative.")
        }

        val plateBounds = printer.effectivePrintableBounds(hotendMode)
        val items =
            objects.mapIndexed { idx, obj ->
                val bounds = obj.worldBounds()
                if (bounds.sizeZ > plateBounds.sizeZ + BOUNDS_TOLERANCE_MM) {
                    throw SlicerException.OutOfPrintableBounds(
                        objectName = obj.name,
                        objectBounds = bounds,
                        printableBounds = plateBounds,
                        message = "Object '${obj.name}' height (${bounds.sizeZ} mm) exceeds build height (${plateBounds.sizeZ} mm).",
                    )
                }
                if (bounds.sizeX > plateBounds.sizeX + BOUNDS_TOLERANCE_MM ||
                    bounds.sizeY > plateBounds.sizeY + BOUNDS_TOLERANCE_MM
                ) {
                    throw SlicerException.OutOfPrintableBounds(
                        objectName = obj.name,
                        objectBounds = bounds,
                        printableBounds = plateBounds,
                        message = "Object '${obj.name}' footprint exceeds printable plate bounds.",
                    )
                }
                PackItem(originalIndex = idx, obj = obj, bounds = bounds)
            }

        val sorted = items.sortedWith(compareByDescending<PackItem> { it.bounds.sizeY }.thenByDescending { it.bounds.sizeX })
        val placements = packSkyline(sorted, plateBounds.sizeX, plateBounds.sizeY, spacingMm)

        var clusterMaxX = 0.0
        var clusterMaxY = 0.0
        for (placement in placements) {
            clusterMaxX = maxOf(clusterMaxX, placement.x + placement.item.bounds.sizeX)
            clusterMaxY = maxOf(clusterMaxY, placement.y + placement.item.bounds.sizeY)
        }

        val offsetX = plateBounds.min.x + (plateBounds.sizeX - clusterMaxX) * 0.5
        val offsetY = plateBounds.min.y + (plateBounds.sizeY - clusterMaxY) * 0.5
        val result = arrayOfNulls<PlateObject>(objects.size)

        for (placement in placements) {
            val item = placement.item
            val targetMinX = offsetX + placement.x
            val targetMinY = offsetY + placement.y
            val dx = targetMinX - item.bounds.min.x
            val dy = targetMinY - item.bounds.min.y
            val dz = -item.bounds.min.z
            val arranged =
                item.obj.copy(
                    transform =
                        item.obj.transform.copy(
                            translationX = item.obj.transform.translationX + dx,
                            translationY = item.obj.transform.translationY + dy,
                            translationZ = item.obj.transform.translationZ + dz,
                        ),
                )
            val finalBounds = arranged.worldBounds()
            if (!finalBounds.isWithin(plateBounds, BOUNDS_TOLERANCE_MM)) {
                throw SlicerException.OutOfPrintableBounds(
                    objectName = arranged.name,
                    objectBounds = finalBounds,
                    printableBounds = plateBounds,
                )
            }
            result[item.originalIndex] = arranged
        }

        return result.map { requireNotNull(it) }
    }

    private fun packSkyline(
        items: List<PackItem>,
        binWidth: Double,
        binDepth: Double,
        spacingMm: Double,
    ): List<Placement> {
        val skyline = mutableListOf(SkylineNode(x = 0.0, y = 0.0, width = binWidth))
        val placements = ArrayList<Placement>(items.size)

        for (item in items) {
            val w = item.bounds.sizeX
            val h = item.bounds.sizeY
            val chosen =
                findBestSkylineSlot(skyline, w, h, binWidth, binDepth)
                    ?: throw SlicerException.OutOfPrintableBounds(
                        objectName = item.obj.name,
                        objectBounds = item.bounds,
                        message = "Objects cannot be arranged inside ${binWidth}x$binDepth mm printable area with ${spacingMm}mm spacing.",
                    )
            placements += Placement(item = item, x = chosen.x, y = chosen.y)
            insertSkylineSegment(
                skyline = skyline,
                startX = chosen.x,
                endX = (chosen.x + w + spacingMm).coerceAtMost(binWidth),
                topY = (chosen.y + h + spacingMm),
            )
        }
        return placements
    }

    private fun findBestSkylineSlot(
        skyline: List<SkylineNode>,
        w: Double,
        h: Double,
        binWidth: Double,
        binDepth: Double,
    ): Slot? {
        var best: Slot? = null
        for (i in skyline.indices) {
            val startX = skyline[i].x
            if (startX + w <= binWidth + BOUNDS_TOLERANCE_MM) {
                val maxY = maxSkylineHeightOver(skyline, i, startX + w)
                if (maxY + h <= binDepth + BOUNDS_TOLERANCE_MM) {
                    val candidate = Slot(x = startX, y = maxY)
                    if (isBetterSlot(candidate, best)) {
                        best = candidate
                    }
                }
            }
        }
        return best
    }

    private fun isBetterSlot(
        candidate: Slot,
        current: Slot?,
    ): Boolean {
        if (current == null) {
            return true
        }
        val strictlyLower = candidate.y < current.y - BOUNDS_TOLERANCE_MM
        val sameRowLeft = kotlin.math.abs(candidate.y - current.y) <= BOUNDS_TOLERANCE_MM && candidate.x < current.x
        return strictlyLower || sameRowLeft
    }

    private fun maxSkylineHeightOver(
        skyline: List<SkylineNode>,
        startIndex: Int,
        endX: Double,
    ): Double {
        var maxY = 0.0
        var i = startIndex
        while (i < skyline.size && skyline[i].x < endX - BOUNDS_TOLERANCE_MM) {
            maxY = maxOf(maxY, skyline[i].y)
            i += 1
        }
        return maxY
    }

    private fun insertSkylineSegment(
        skyline: MutableList<SkylineNode>,
        startX: Double,
        endX: Double,
        topY: Double,
    ) {
        val newNode = SkylineNode(x = startX, y = topY, width = (endX - startX).coerceAtLeast(0.0))
        val updated = mutableListOf<SkylineNode>()
        for (node in skyline) {
            val nodeEnd = node.x + node.width
            if (nodeEnd <= startX + BOUNDS_TOLERANCE_MM || node.x >= endX - BOUNDS_TOLERANCE_MM) {
                updated += node
            } else {
                if (node.x < startX - BOUNDS_TOLERANCE_MM) {
                    updated += SkylineNode(x = node.x, y = node.y, width = startX - node.x)
                }
                if (nodeEnd > endX + BOUNDS_TOLERANCE_MM) {
                    updated += SkylineNode(x = endX, y = node.y, width = nodeEnd - endX)
                }
            }
        }
        val insertIdx = updated.indexOfFirst { it.x >= startX }.let { if (it < 0) updated.size else it }
        updated.add(insertIdx, newNode)
        // Merge adjacent skyline nodes of equal height.
        skyline.clear()
        for (node in updated) {
            val prev = skyline.lastOrNull()
            if (prev != null && kotlin.math.abs(prev.y - node.y) <= BOUNDS_TOLERANCE_MM) {
                skyline[skyline.lastIndex] = prev.copy(width = prev.width + node.width)
            } else {
                skyline += node
            }
        }
    }

    private data class PackItem(
        val originalIndex: Int,
        val obj: PlateObject,
        val bounds: BoundingBox3,
    )

    private data class Placement(
        val item: PackItem,
        val x: Double,
        val y: Double,
    )

    private data class SkylineNode(
        val x: Double,
        val y: Double,
        val width: Double,
    )

    private data class Slot(
        val x: Double,
        val y: Double,
    )
}
