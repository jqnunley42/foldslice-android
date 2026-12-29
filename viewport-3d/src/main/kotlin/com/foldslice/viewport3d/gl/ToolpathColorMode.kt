package com.foldslice.viewport3d.gl

/**
 * Coloring strategy used when packing [com.foldslice.slicercore.model.SlicedPlate] toolpaths for preview.
 */
enum class ToolpathColorMode(val displayName: String) {
    FEATURE_TYPE("Feature"),
    SPEED_MM_PER_S("Speed"),
    VOLUMETRIC_FLOW_MM3_PER_S("Flow"),
}
