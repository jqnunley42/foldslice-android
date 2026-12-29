package com.foldslice.app.ui

import com.foldslice.app.ui.components.computeLayerSliderSteps
import org.junit.Assert.assertEquals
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
}
