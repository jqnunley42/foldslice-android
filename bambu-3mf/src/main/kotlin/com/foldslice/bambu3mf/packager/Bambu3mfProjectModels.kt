package com.foldslice.bambu3mf.packager

import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig

/**
 * Input descriptor for a single build plate inside a multi-plate `.gcode.3mf` project archive.
 *
 * When [slicedPlate] is `null`, the packager omits G-code/MD5 entries and `slice_info.config`
 * output for that plate while still preserving its geometry, metadata, and top-down mesh thumbnail.
 */
data class PackagedPlateInput(
    val plateIndex1Based: Int,
    val plateName: String,
    val slicedPlate: SlicedPlate?,
    val objects: List<PlateObject>,
)

/**
 * Build plate restored from a `.gcode.3mf` / `.3mf` project archive by [Bambu3mfProjectReader].
 */
data class ImportedPlate(val plateIndex1Based: Int, val plateName: String, val objects: List<PlateObject>)

/**
 * Complete multi-plate project snapshot restored from a `.gcode.3mf` / `.3mf` archive.
 */
data class ImportedBambuProject(val plates: List<ImportedPlate>, val config: SlicerConfig, val warnings: List<String>)
