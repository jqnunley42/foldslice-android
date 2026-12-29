package com.foldslice.viewport3d.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.viewport3d.Viewport3dDefaults
import com.foldslice.viewport3d.ViewportThemeMode
import com.foldslice.viewport3d.gl.FoldSliceGlSurfaceView
import com.foldslice.viewport3d.gl.ToolpathColorMode
import com.foldslice.viewport3d.gl.ViewportRenderState

/**
 * Interactive OpenGL ES 3.0 3D build-plate, mesh, overhang heat-tint, and layer-clipped toolpath
 * viewport wrapped for Jetpack Compose with lifecycle-safe GL resume/pause handling.
 */
@Composable
fun BuildPlateViewport(
    printer: PrinterPreset,
    objects: List<PlateObject>,
    selectedObjectId: String?,
    hotendMode: HotendMode,
    themeMode: ViewportThemeMode,
    slicedPlate: SlicedPlate?,
    selectedLayerIndex: Int,
    showToolpathPreview: Boolean,
    showTravelMoves: Boolean,
    showOverhangHeatTint: Boolean,
    onObjectSelected: (String?) -> Unit,
    onFacePickedForLayFlat: (objectId: String, triangleIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    overhangThresholdDeg: Double = Viewport3dDefaults.DEFAULT_OVERHANG_THRESHOLD_DEG,
    isLayFlatPickMode: Boolean = false,
    slotColorsHex: Map<Int, String> = emptyMap(),
    ghostMeshesInToolpathMode: Boolean = true,
    resetCameraTrigger: Int = 0,
    contentDescription: String = "3D Build Plate Viewport",
    colorMode: ToolpathColorMode = ToolpathColorMode.FEATURE_TYPE,
    isDragMoveMode: Boolean = false,
    onObjectDraggedOnPlate: (objectId: String, newX: Double, newY: Double) -> Unit = { _, _, _ -> },
    onObjectDragFinished: (objectId: String) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnObjectSelected by rememberUpdatedState(onObjectSelected)
    val currentOnFacePickedForLayFlat by rememberUpdatedState(onFacePickedForLayFlat)
    val currentOnObjectDraggedOnPlate by rememberUpdatedState(onObjectDraggedOnPlate)
    val currentOnObjectDragFinished by rememberUpdatedState(onObjectDragFinished)

    val glSurfaceView =
        remember(context) {
            FoldSliceGlSurfaceView(context)
        }

    var lastResetTrigger by remember { mutableIntStateOf(resetCameraTrigger) }
    LaunchedEffect(resetCameraTrigger, glSurfaceView) {
        if (resetCameraTrigger != lastResetTrigger) {
            lastResetTrigger = resetCameraTrigger
            glSurfaceView.resetCamera()
        }
    }

    val renderState =
        remember(
            printer,
            objects,
            selectedObjectId,
            hotendMode,
            themeMode,
            slicedPlate,
            selectedLayerIndex,
            showToolpathPreview,
            showTravelMoves,
            showOverhangHeatTint,
            overhangThresholdDeg,
            isLayFlatPickMode,
            slotColorsHex,
            ghostMeshesInToolpathMode,
            colorMode,
            isDragMoveMode,
        ) {
            ViewportRenderState(
                printer = printer,
                objects = objects,
                selectedObjectId = selectedObjectId,
                hotendMode = hotendMode,
                themeMode = themeMode,
                slicedPlate = slicedPlate,
                selectedLayerIndex = selectedLayerIndex,
                showToolpathPreview = showToolpathPreview,
                showTravelMoves = showTravelMoves,
                showOverhangHeatTint = showOverhangHeatTint,
                overhangThresholdDeg = overhangThresholdDeg,
                isLayFlatPickMode = isLayFlatPickMode,
                slotColorsHex = slotColorsHex,
                ghostMeshesInToolpathMode = ghostMeshesInToolpathMode,
                colorMode = colorMode,
                isDragMoveMode = isDragMoveMode,
            )
        }

    DisposableEffect(lifecycleOwner, glSurfaceView) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> glSurfaceView.onResume()
                    Lifecycle.Event.ON_PAUSE -> glSurfaceView.onPause()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            glSurfaceView.onResume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glSurfaceView.onPause()
        }
    }

    AndroidView(
        modifier =
        modifier.semantics {
            this.contentDescription = contentDescription
        },
        factory = {
            glSurfaceView.apply {
                setCallbacks(
                    onObjectSelected = { objectId -> currentOnObjectSelected(objectId) },
                    onFacePickedForLayFlat = { objectId, triangleIndex ->
                        currentOnFacePickedForLayFlat(objectId, triangleIndex)
                    },
                    onObjectDraggedOnPlate = { objectId, newX, newY ->
                        currentOnObjectDraggedOnPlate(objectId, newX, newY)
                    },
                    onObjectDragFinished = { objectId ->
                        currentOnObjectDragFinished(objectId)
                    },
                )
                updateRenderState(renderState)
            }
        },
        update = { view ->
            view.setCallbacks(
                onObjectSelected = { objectId -> currentOnObjectSelected(objectId) },
                onFacePickedForLayFlat = { objectId, triangleIndex ->
                    currentOnFacePickedForLayFlat(objectId, triangleIndex)
                },
                onObjectDraggedOnPlate = { objectId, newX, newY ->
                    currentOnObjectDraggedOnPlate(objectId, newX, newY)
                },
                onObjectDragFinished = { objectId ->
                    currentOnObjectDragFinished(objectId)
                },
            )
            view.updateRenderState(renderState)
        },
    )
}
