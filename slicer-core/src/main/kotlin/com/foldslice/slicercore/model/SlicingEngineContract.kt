package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class SlicingProgress(val fraction: Float, val stage: String)

interface SlicingEngine {
    fun slice(
        plateName: String,
        objects: List<PlateObject>,
        config: SlicerConfig,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, String) -> Unit = { _, _ -> },
        outputGcodeFile: File? = null,
    ): SlicedPlate
}
