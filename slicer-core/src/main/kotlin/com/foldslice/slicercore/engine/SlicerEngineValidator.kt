package com.foldslice.slicercore.engine

import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerWarning
import com.foldslice.slicercore.model.SlicerWarningCode

object SlicerEngineValidator {
    fun preSliceWarnings(objects: List<PlateObject>, config: SlicerConfig): List<SlicerWarning> {
        val warnings = mutableListOf<SlicerWarning>()
        val usedSlots =
            if (objects.isNotEmpty()) {
                objects.map { it.amsSlot1Based }.toSortedSet()
            } else {
                sortedSetOf(config.activeAmsSlot1Based)
            }
        val slotsByIndex = config.amsSlots.associateBy { it.slot1Based }

        for (slot in usedSlots) {
            val slotConfig = slotsByIndex[slot]
            if (slotConfig == null) {
                warnings +=
                    SlicerWarning(
                        code = SlicerWarningCode.AMS_SLOT_MISMATCH,
                        message = "Object references AMS slot $slot which is not configured; falling back to active filament.",
                    )
            }
            val filament = slotConfig?.resolvedFilament() ?: config.activeFilament()
            if (filament.requiresHardenedNozzle && !config.nozzleIsHardened) {
                warnings +=
                    SlicerWarning(
                        code = SlicerWarningCode.HARDENED_NOZZLE_REQUIRED,
                        message =
                        "Slot $slot (${filament.displayName}) requires a hardened steel nozzle, " +
                            "but the active nozzle is configured as non-hardened.",
                    )
            }
        }
        return warnings
    }
}
