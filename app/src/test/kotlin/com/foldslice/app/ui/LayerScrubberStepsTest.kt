package com.foldslice.app.ui

import com.foldslice.app.ui.components.FREECAD_APPROVAL_PREVIEW_MAX_CHARS
import com.foldslice.app.ui.components.computeLayerSliderSteps
import com.foldslice.app.ui.components.formatFreeCadApprovalPreview
import com.foldslice.app.ui.components.scalePercentForTargetDimensionMm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LayerScrubberStepsTest {
    @Test
    fun computesDiscreteStepsUpToThresholdAndSuppressesAbove() {
        assertEquals(0, computeLayerSliderSteps(0))
        assertEquals(0, computeLayerSliderSteps(1))
        assertEquals(0, computeLayerSliderSteps(2))
        assertEquals(8, computeLayerSliderSteps(10))
        assertEquals(38, computeLayerSliderSteps(40))
        assertEquals(0, computeLayerSliderSteps(41))
        assertEquals(0, computeLayerSliderSteps(1500))
    }

    @Test
    fun computesExactScalePercentForTargetDimensionMmAndClampsBounds() {
        assertEquals(177.5, scalePercentForTargetDimensionMm(baseDimensionMm = 20.0, targetDimensionMm = 35.5), 1e-6)
        assertEquals(10.0, scalePercentForTargetDimensionMm(baseDimensionMm = 20.0, targetDimensionMm = 0.5), 1e-6)
        assertEquals(500.0, scalePercentForTargetDimensionMm(baseDimensionMm = 20.0, targetDimensionMm = 250.0), 1e-6)
        assertEquals(100.0, scalePercentForTargetDimensionMm(baseDimensionMm = 0.0, targetDimensionMm = 25.0), 1e-6)
    }

    @Test
    fun formatsFreeCadApprovalPreviewWithExactTruncationFooterAboveLimit() {
        val shortScript = "import FreeCAD, Part\nbox = Part.makeBox(10, 20, 30)\n"
        val shortPreview = formatFreeCadApprovalPreview(shortScript)
        assertEquals(shortScript, shortPreview.previewText)
        assertNull(shortPreview.truncationFooter)

        val longScript = "x = 1\n".repeat(900) // 5,400 chars > 4,000 limit
        val longPreview = formatFreeCadApprovalPreview(longScript)
        assertEquals(FREECAD_APPROVAL_PREVIEW_MAX_CHARS, longPreview.previewText.length)
        assertEquals(longScript.take(FREECAD_APPROVAL_PREVIEW_MAX_CHARS), longPreview.previewText)
        assertEquals("Truncated preview — ${longScript.length} total chars", longPreview.truncationFooter)
    }
}
