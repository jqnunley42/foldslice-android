package com.foldslice.viewport3d.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.Vec2
import com.foldslice.viewport3d.Viewport3dDefaults
import com.foldslice.viewport3d.ViewportThemeMode
import com.foldslice.viewport3d.math.Mat4
import com.foldslice.viewport3d.math.ObjectHit
import com.foldslice.viewport3d.math.OrbitCamera
import com.foldslice.viewport3d.math.Ray3D
import com.foldslice.viewport3d.math.Raycaster
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.ceil

/**
 * Immutable snapshot pushed from Compose/UI onto the GL thread via `queueEvent`.
 */
data class ViewportRenderState(
    val printer: PrinterPreset = BuiltInPrinters.DEFAULT,
    val objects: List<PlateObject> = emptyList(),
    val selectedObjectId: String? = null,
    val hotendMode: HotendMode = if (BuiltInPrinters.DEFAULT.isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
    val themeMode: ViewportThemeMode = ViewportThemeMode.DARK,
    val slicedPlate: SlicedPlate? = null,
    val selectedLayerIndex: Int = 0,
    val showToolpathPreview: Boolean = false,
    val showTravelMoves: Boolean = false,
    val showOverhangHeatTint: Boolean = false,
    val overhangThresholdDeg: Double = Viewport3dDefaults.DEFAULT_OVERHANG_THRESHOLD_DEG,
    val isLayFlatPickMode: Boolean = false,
    val slotColorsHex: Map<Int, String> = emptyMap(),
    val ghostMeshesInToolpathMode: Boolean = true,
    val colorMode: ToolpathColorMode = ToolpathColorMode.FEATURE_TYPE,
    val isDragMoveMode: Boolean = false,
)

/**
 * OpenGL ES 3.0 renderer powering the FoldSlice build plate, dual-nozzle zone overlays,
 * Phong-lit 3D meshes with overhang angle heat-tint, and zero-allocation VBO toolpath layers.
 *
 * All mutable camera, state, and GPU handle fields are accessed exclusively on the GL thread.
 */
class FoldSliceGlRenderer(initialState: ViewportRenderState = ViewportRenderState()) : GLSurfaceView.Renderer {
    private val camera = OrbitCamera(initialPrinter = initialState.printer)
    private var state: ViewportRenderState = initialState
    private var preparedObjects: List<PreparedObjectDraw> = emptyList()

    private var viewportWidth: Int = 1
    private var viewportHeight: Int = 1
    private var maxLineWidthPx: Float = 1.0f

    private var colorProgram: ColorProgram? = null
    private var meshProgram: MeshProgram? = null

    private var plateKey: PlateCacheKey? = null
    private var plateGeometry: PackedPlateGeometry? = null
    private var plateVboId: Int = 0

    private val meshVbos = mutableMapOf<String, CachedMeshVbo>()

    private var uploadedPlateRef: SlicedPlate? = null
    private var uploadedColorMode: ToolpathColorMode = initialState.colorMode
    private var packedToolpath: PackedToolpathGeometry? = null
    private var toolpathAllVboId: Int = 0
    private var toolpathNoTravelVboId: Int = 0

    private var activeDrag: ActiveObjectDrag? = null
    private var pendingCancelledDragObjectId: String? = null

    private var isSurfaceReady: Boolean = false

    init {
        preparedObjects = prepareObjectDraws(initialState)
    }

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        // After EGL context recreation old GL handles are already invalid; drop them without deleting.
        colorProgram = null
        meshProgram = null
        plateVboId = 0
        plateKey = null
        plateGeometry = null
        meshVbos.clear()
        uploadedPlateRef = null
        uploadedColorMode = state.colorMode
        packedToolpath = null
        toolpathAllVboId = 0
        toolpathNoTravelVboId = 0
        activeDrag?.let { drag ->
            pendingCancelledDragObjectId = drag.objectId
            activeDrag = null
        }

        colorProgram = ColorProgram.create()
        meshProgram = MeshProgram.create()

        val lineWidthRange = FloatArray(2)
        GLES30.glGetFloatv(GLES30.GL_ALIASED_LINE_WIDTH_RANGE, lineWidthRange, 0)
        maxLineWidthPx = lineWidthRange[1].coerceAtLeast(1.0f)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        isSurfaceReady = true
        syncPlateBuffer()
        syncMeshBuffers()
        syncToolpathBuffers()
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(unused: GL10?) {
        val theme = state.themeMode
        GLES30.glClearColor(theme.clearRed, theme.clearGreen, theme.clearBlue, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (!isSurfaceReady) {
            return
        }

        val aspectRatio = viewportWidth.toFloat() / viewportHeight.toFloat()
        val viewProj = camera.viewProjectionMatrix(aspectRatio)
        val eye = camera.eyePosition()

        drawBuildPlateAndZones(viewProj)

        val hasToolpaths = state.showToolpathPreview && state.slicedPlate != null && packedToolpath != null
        if (hasToolpaths) {
            if (state.ghostMeshesInToolpathMode) {
                drawMeshes(viewProj = viewProj, eyeX = eye.x.toFloat(), eyeY = eye.y.toFloat(), eyeZ = eye.z.toFloat(), ghosted = true)
            }
            drawToolpaths(viewProj)
        } else {
            drawMeshes(viewProj = viewProj, eyeX = eye.x.toFloat(), eyeY = eye.y.toFloat(), eyeZ = eye.z.toFloat(), ghosted = false)
        }
    }

    fun updateState(newState: ViewportRenderState) {
        val previous = state
        val printerChanged = previous.printer != newState.printer
        val objectsChanged = previous.objects != newState.objects
        val boundsInputsChanged = printerChanged || previous.hotendMode != newState.hotendMode
        val colorsChanged = previous.slotColorsHex != newState.slotColorsHex

        state = newState

        val currentDrag = activeDrag
        if (currentDrag != null && shouldCancelActiveDrag(currentDrag, newState)) {
            pendingCancelledDragObjectId = currentDrag.objectId
            activeDrag = null
        }

        if (printerChanged) {
            camera.fitToPrinter(newState.printer)
        }

        if (objectsChanged || boundsInputsChanged || colorsChanged) {
            preparedObjects = prepareObjectDraws(newState)
        }

        if (isSurfaceReady) {
            syncPlateBuffer()
            if (objectsChanged) {
                syncMeshBuffers()
            }
            if (previous.slicedPlate !== newState.slicedPlate || previous.colorMode != newState.colorMode) {
                syncToolpathBuffers()
            }
        }
    }

    fun consumeCancelledDragObjectId(): String? {
        val id = pendingCancelledDragObjectId
        pendingCancelledDragObjectId = null
        return id
    }

    private fun shouldCancelActiveDrag(drag: ActiveObjectDrag, newState: ViewportRenderState): Boolean {
        if (!newState.isDragMoveMode || newState.isLayFlatPickMode) {
            return true
        }
        return newState.objects.none { it.id == drag.objectId }
    }

    fun orbit(deltaAzimuthRad: Double, deltaElevationRad: Double) {
        camera.orbit(deltaAzimuthRad, deltaElevationRad)
    }

    fun zoom(scaleFactor: Double) {
        camera.zoom(scaleFactor)
    }

    fun pan(deltaScreenX: Float, deltaScreenY: Float) {
        camera.panOnPlate(
            deltaScreenX = deltaScreenX,
            deltaScreenY = deltaScreenY,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
        )
    }

    fun resetCamera() {
        camera.fitToPrinter(state.printer)
    }

    fun isLayFlatPickMode(): Boolean = state.isLayFlatPickMode

    fun pickAtScreenPoint(touchX: Float, touchY: Float): ObjectHit? {
        if (state.objects.isEmpty()) {
            return null
        }
        return Raycaster.pickObject(screenRayAt(touchX, touchY), state.objects)
    }

    internal fun handleDragStart(
        downX: Float,
        downY: Float,
        currentX: Float,
        currentY: Float,
        deltaAzimuthRad: Double,
        deltaElevationRad: Double,
    ): DragMoveResult? {
        if (!state.isDragMoveMode || state.isLayFlatPickMode || state.objects.isEmpty()) {
            activeDrag = null
            camera.orbit(deltaAzimuthRad, deltaElevationRad)
            return null
        }
        val downRay = screenRayAt(downX, downY)
        val hit = Raycaster.pickObject(downRay, state.objects)
        val grabPoint = if (hit != null) Raycaster.intersectPlatePlaneZ0(downRay) else null
        val targetObj = if (hit != null && grabPoint != null) state.objects.firstOrNull { it.id == hit.objectId } else null

        if (grabPoint == null || targetObj == null) {
            activeDrag = null
            camera.orbit(deltaAzimuthRad, deltaElevationRad)
            return null
        }

        activeDrag =
            ActiveObjectDrag(
                objectId = targetObj.id,
                grabOffsetX = targetObj.transform.translationX - grabPoint.x,
                grabOffsetY = targetObj.transform.translationY - grabPoint.y,
                lastEmittedX = targetObj.transform.translationX,
                lastEmittedY = targetObj.transform.translationY,
            )
        return updateActiveDragPosition(currentX, currentY)
    }

    internal fun handleDragMove(currentX: Float, currentY: Float, deltaAzimuthRad: Double, deltaElevationRad: Double): DragMoveResult? {
        if (activeDrag == null) {
            camera.orbit(deltaAzimuthRad, deltaElevationRad)
            return null
        }
        return updateActiveDragPosition(currentX, currentY)
    }

    internal fun handleDragEnd(): String? {
        val finishedId = activeDrag?.objectId ?: return null
        activeDrag = null
        preparedObjects = prepareObjectDraws(state)
        return finishedId
    }

    private fun screenRayAt(touchX: Float, touchY: Float): Ray3D {
        val aspectRatio = viewportWidth.toFloat() / viewportHeight.toFloat()
        val viewProj = camera.viewProjectionMatrix(aspectRatio)
        return Raycaster.screenToWorldRay(
            touchX = touchX,
            touchY = touchY,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            viewProjectionMatrix = viewProj,
        )
    }

    private fun updateActiveDragPosition(screenX: Float, screenY: Float): DragMoveResult? {
        val drag = activeDrag ?: return null
        val hitPoint = Raycaster.intersectPlatePlaneZ0(screenRayAt(screenX, screenY)) ?: return null
        val clamped = clampDraggedPlatePosition(hitPoint.x + drag.grabOffsetX, hitPoint.y + drag.grabOffsetY, state.printer)
        if (clamped.x == drag.lastEmittedX && clamped.y == drag.lastEmittedY) {
            return null
        }
        drag.lastEmittedX = clamped.x
        drag.lastEmittedY = clamped.y

        // Update the cached draw transform immediately so dragging tracks smoothly even before Compose recomposes.
        val sourceObj = state.objects.firstOrNull { it.id == drag.objectId }
        if (sourceObj != null) {
            val previewObj = sourceObj.copy(transform = sourceObj.transform.copy(translationX = clamped.x, translationY = clamped.y))
            val modelMatrix = previewObj.transform.toColumnMajorFloatMatrix()
            val normalMatrix = Mat4.normalMatrix3x3(modelMatrix)
            val isOutOfBounds = isObjectOutOfBounds(previewObj, state.printer, state.hotendMode)
            preparedObjects =
                preparedObjects.map { draw ->
                    if (draw.objectId == drag.objectId) {
                        draw.copy(
                            modelMatrix = modelMatrix,
                            normalMatrix = normalMatrix,
                            isOutOfBounds = isOutOfBounds,
                        )
                    } else {
                        draw
                    }
                }
        }
        return DragMoveResult(objectId = drag.objectId, newX = clamped.x, newY = clamped.y)
    }

    private fun drawBuildPlateAndZones(viewProj: FloatArray) {
        val program = colorProgram ?: return
        val geom = plateGeometry ?: return
        if (plateVboId == 0) {
            return
        }

        GLES30.glUseProgram(program.programId)
        GLES30.glUniformMatrix4fv(program.uViewProjLoc, 1, false, viewProj, 0)
        GLES30.glUniform1f(program.uBrightnessLoc, 1.0f)
        GLES30.glUniform1f(program.uHighlightMixLoc, 0.0f)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, plateVboId)
        bindColorVertexAttributes()

        // Opaque base plate quads
        if (geom.opaqueTriangleVertexCount > 0) {
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, geom.opaqueTriangleStart, geom.opaqueTriangleVertexCount)
        }

        // Translucent dual-nozzle overlap, left-only & right-reach zone quads
        if (geom.overlayTriangleVertexCount > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glDepthMask(false)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, geom.overlayTriangleStart, geom.overlayTriangleVertexCount)
            GLES30.glDepthMask(true)
        }

        // Grid, borders, build volume frame, and origin axes
        if (geom.thinLineVertexCount > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glLineWidth(1.0f)
            GLES30.glDrawArrays(GLES30.GL_LINES, geom.thinLineStart, geom.thinLineVertexCount)
        }
        if (geom.accentLineVertexCount > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glLineWidth(ACCENT_LINE_WIDTH_PX.coerceAtMost(maxLineWidthPx))
            GLES30.glDrawArrays(GLES30.GL_LINES, geom.accentLineStart, geom.accentLineVertexCount)
        }

        GLES30.glDisableVertexAttribArray(ColorProgram.POSITION_LOCATION)
        GLES30.glDisableVertexAttribArray(ColorProgram.COLOR_LOCATION)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(0)
    }

    private fun drawMeshes(viewProj: FloatArray, eyeX: Float, eyeY: Float, eyeZ: Float, ghosted: Boolean) {
        val program = meshProgram ?: return
        if (preparedObjects.isEmpty()) {
            return
        }

        val theme = state.themeMode
        val skyColor = if (theme == ViewportThemeMode.LIGHT) LIGHT_SKY_RGB else DARK_SKY_RGB
        val groundColor = if (theme == ViewportThemeMode.LIGHT) LIGHT_GROUND_RGB else DARK_GROUND_RGB
        val alpha = if (ghosted) GHOST_MESH_ALPHA else 1.0f

        GLES30.glUseProgram(program.programId)
        GLES30.glUniformMatrix4fv(program.uViewProjLoc, 1, false, viewProj, 0)
        GLES30.glUniform3f(program.uCameraPosLoc, eyeX, eyeY, eyeZ)
        GLES30.glUniform1f(program.uAlphaLoc, alpha)
        GLES30.glUniform1f(program.uShowOverhangHeatTintLoc, if (state.showOverhangHeatTint && !ghosted) 1.0f else 0.0f)
        GLES30.glUniform1f(program.uOverhangThresholdDegLoc, state.overhangThresholdDeg.toFloat())
        GLES30.glUniform1f(program.uOverhangMinZMmLoc, Viewport3dDefaults.OVERHANG_MIN_Z_MM)
        GLES30.glUniform3f(program.uSelectionAccentColorLoc, SELECTION_ACCENT_RGB[0], SELECTION_ACCENT_RGB[1], SELECTION_ACCENT_RGB[2])
        GLES30.glUniform3f(program.uWarningRedColorLoc, WARNING_RED_RGB[0], WARNING_RED_RGB[1], WARNING_RED_RGB[2])
        GLES30.glUniform3f(program.uAmbientSkyColorLoc, skyColor[0], skyColor[1], skyColor[2])
        GLES30.glUniform3f(program.uAmbientGroundColorLoc, groundColor[0], groundColor[1], groundColor[2])

        if (ghosted) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glDepthMask(false)
        } else {
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDepthMask(true)
        }

        GLES30.glEnableVertexAttribArray(MeshProgram.POSITION_LOCATION)
        GLES30.glEnableVertexAttribArray(MeshProgram.NORMAL_LOCATION)

        for (prepared in preparedObjects) {
            val cached = meshVbos[prepared.objectId]
            if (cached != null && cached.vertexCount > 0) {
                val isSelected = prepared.objectId == state.selectedObjectId
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cached.vboId)
                GLES30.glVertexAttribPointer(
                    MeshProgram.POSITION_LOCATION,
                    POSITION_COMPONENTS,
                    GLES30.GL_FLOAT,
                    false,
                    MeshProgram.STRIDE_BYTES,
                    0,
                )
                GLES30.glVertexAttribPointer(
                    MeshProgram.NORMAL_LOCATION,
                    NORMAL_COMPONENTS,
                    GLES30.GL_FLOAT,
                    false,
                    MeshProgram.STRIDE_BYTES,
                    MeshProgram.NORMAL_OFFSET_BYTES,
                )

                GLES30.glUniformMatrix4fv(program.uModelLoc, 1, false, prepared.modelMatrix, 0)
                GLES30.glUniformMatrix3fv(program.uNormalMatrixLoc, 1, false, prepared.normalMatrix, 0)
                GLES30.glUniform3f(program.uBaseColorLoc, prepared.baseRgb[0], prepared.baseRgb[1], prepared.baseRgb[2])
                GLES30.glUniform1f(program.uIsSelectedLoc, if (isSelected) 1.0f else 0.0f)
                GLES30.glUniform1f(program.uIsOutOfBoundsLoc, if (prepared.isOutOfBounds) 1.0f else 0.0f)

                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, cached.vertexCount)
            }
        }

        if (ghosted) {
            GLES30.glDepthMask(true)
        }
        GLES30.glDisableVertexAttribArray(MeshProgram.POSITION_LOCATION)
        GLES30.glDisableVertexAttribArray(MeshProgram.NORMAL_LOCATION)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(0)
    }

    private fun drawToolpaths(viewProj: FloatArray) {
        val program = colorProgram ?: return
        val packed = packedToolpath ?: return
        val includeTravel = state.showTravelMoves
        val vboId = if (includeTravel) toolpathAllVboId else toolpathNoTravelVboId
        if (vboId == 0) {
            return
        }

        val endVertex = packed.endVertexForLayer(state.selectedLayerIndex, includeTravel)
        if (endVertex <= 0) {
            return
        }
        val activeStartVertex = packed.startVertexForLayer(state.selectedLayerIndex, includeTravel)

        GLES30.glUseProgram(program.programId)
        GLES30.glUniformMatrix4fv(program.uViewProjLoc, 1, false, viewProj, 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        bindColorVertexAttributes()

        // Lower completed layers slightly dimmed so the active top slice layer stands out clearly
        if (activeStartVertex > 0) {
            GLES30.glLineWidth(TOOLPATH_LOWER_LINE_WIDTH_PX.coerceAtMost(maxLineWidthPx))
            GLES30.glUniform1f(program.uBrightnessLoc, LOWER_LAYER_BRIGHTNESS)
            GLES30.glUniform1f(program.uHighlightMixLoc, 0.0f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, activeStartVertex)
        }

        val activeCount = endVertex - activeStartVertex
        if (activeCount > 0) {
            GLES30.glLineWidth(TOOLPATH_ACTIVE_LINE_WIDTH_PX.coerceAtMost(maxLineWidthPx))
            GLES30.glUniform1f(program.uBrightnessLoc, ACTIVE_LAYER_BRIGHTNESS)
            GLES30.glUniform1f(program.uHighlightMixLoc, ACTIVE_LAYER_HIGHLIGHT_MIX)
            GLES30.glDrawArrays(GLES30.GL_LINES, activeStartVertex, activeCount)
        }

        GLES30.glDisableVertexAttribArray(ColorProgram.POSITION_LOCATION)
        GLES30.glDisableVertexAttribArray(ColorProgram.COLOR_LOCATION)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(0)
    }

    private fun bindColorVertexAttributes() {
        GLES30.glEnableVertexAttribArray(ColorProgram.POSITION_LOCATION)
        GLES30.glEnableVertexAttribArray(ColorProgram.COLOR_LOCATION)
        GLES30.glVertexAttribPointer(
            ColorProgram.POSITION_LOCATION,
            POSITION_COMPONENTS,
            GLES30.GL_FLOAT,
            false,
            ToolpathBufferBuilder.STRIDE_BYTES,
            0,
        )
        GLES30.glVertexAttribPointer(
            ColorProgram.COLOR_LOCATION,
            COLOR_COMPONENTS,
            GLES30.GL_FLOAT,
            false,
            ToolpathBufferBuilder.STRIDE_BYTES,
            COLOR_OFFSET_BYTES,
        )
    }

    private fun syncPlateBuffer() {
        val nextKey = PlateCacheKey(state.printer, state.themeMode, state.hotendMode)
        if (nextKey == plateKey && plateVboId != 0) {
            return
        }
        val geometry = buildBuildPlateGeometry(state.printer, state.themeMode, state.hotendMode)
        if (plateVboId != 0) {
            deleteBuffer(plateVboId)
        }
        plateVboId = uploadStaticFloatBuffer(geometry.vertexData)
        plateGeometry = geometry
        plateKey = nextKey
    }

    private fun syncMeshBuffers() {
        val activeIds = state.objects.mapTo(mutableSetOf()) { it.id }
        val iterator = meshVbos.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeIds) {
                deleteBuffer(entry.value.vboId)
                iterator.remove()
            }
        }

        for (obj in state.objects) {
            val existing = meshVbos[obj.id]
            if (existing != null && existing.sourceMesh === obj.mesh) {
                continue
            }
            if (existing != null) {
                deleteBuffer(existing.vboId)
            }
            val packed = packMeshVertices(obj.mesh)
            val vboId = if (packed.isNotEmpty()) uploadStaticFloatBuffer(packed) else 0
            meshVbos[obj.id] =
                CachedMeshVbo(
                    sourceMesh = obj.mesh,
                    vboId = vboId,
                    vertexCount = packed.size / MeshProgram.FLOATS_PER_VERTEX,
                )
        }
    }

    private fun syncToolpathBuffers() {
        val nextPlate = state.slicedPlate
        val nextColorMode = state.colorMode
        if (nextPlate === uploadedPlateRef && nextColorMode == uploadedColorMode) {
            return
        }
        if (toolpathAllVboId != 0) {
            deleteBuffer(toolpathAllVboId)
            toolpathAllVboId = 0
        }
        if (toolpathNoTravelVboId != 0) {
            deleteBuffer(toolpathNoTravelVboId)
            toolpathNoTravelVboId = 0
        }
        packedToolpath = null
        uploadedPlateRef = nextPlate
        uploadedColorMode = nextColorMode

        if (nextPlate == null) {
            return
        }
        val packed = ToolpathBufferBuilder.build(nextPlate, nextColorMode)
        packedToolpath = packed
        if (packed.vertexData.isNotEmpty()) {
            toolpathAllVboId = uploadStaticFloatBuffer(packed.vertexData)
        }
        if (packed.layerNoTravelVertexData.isNotEmpty()) {
            toolpathNoTravelVboId = uploadStaticFloatBuffer(packed.layerNoTravelVertexData)
        }
    }

    private fun prepareObjectDraws(renderState: ViewportRenderState): List<PreparedObjectDraw> {
        val slotDefaults = defaultSlotHexMap()
        return renderState.objects.map { obj ->
            val modelMatrix = obj.transform.toColumnMajorFloatMatrix()
            val normalMatrix = Mat4.normalMatrix3x3(modelMatrix)
            val hex = renderState.slotColorsHex[obj.amsSlot1Based] ?: slotDefaults[obj.amsSlot1Based] ?: DEFAULT_MESH_HEX
            val isOutOfBounds = isObjectOutOfBounds(obj, renderState.printer, renderState.hotendMode)
            PreparedObjectDraw(
                objectId = obj.id,
                modelMatrix = modelMatrix,
                normalMatrix = normalMatrix,
                baseRgb = parseHexRgb(hex),
                isOutOfBounds = isOutOfBounds,
            )
        }
    }

    private fun uploadStaticFloatBuffer(data: FloatArray): Int {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        val vboId = ids[0]
        if (vboId == 0) {
            return 0
        }
        val floatBuffer = createDirectFloatBuffer(data)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            data.size * ToolpathBufferBuilder.BYTES_PER_FLOAT,
            floatBuffer,
            GLES30.GL_STATIC_DRAW,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return vboId
    }

    private fun deleteBuffer(vboId: Int) {
        if (vboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
        }
    }

    private fun createDirectFloatBuffer(data: FloatArray): FloatBuffer = ByteBuffer
        .allocateDirect(data.size * ToolpathBufferBuilder.BYTES_PER_FLOAT)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(data)
            position(0)
        }

    private data class PlateCacheKey(val printer: PrinterPreset, val themeMode: ViewportThemeMode, val hotendMode: HotendMode)

    private data class CachedMeshVbo(val sourceMesh: Mesh3D, val vboId: Int, val vertexCount: Int)

    private data class PreparedObjectDraw(
        val objectId: String,
        val modelMatrix: FloatArray,
        val normalMatrix: FloatArray,
        val baseRgb: FloatArray,
        val isOutOfBounds: Boolean,
    )

    internal companion object {
        private const val POSITION_COMPONENTS: Int = 3
        private const val COLOR_COMPONENTS: Int = 4
        private const val NORMAL_COMPONENTS: Int = 3
        private const val COLOR_OFFSET_BYTES: Int = POSITION_COMPONENTS * ToolpathBufferBuilder.BYTES_PER_FLOAT

        private const val PLATE_Z_MM: Float = -0.08f
        private const val ZONE_Z_MM: Float = -0.04f
        private const val MINOR_GRID_Z_MM: Float = -0.02f
        private const val MAJOR_GRID_Z_MM: Float = -0.01f
        private const val BORDER_Z_MM: Float = 0.02f
        private const val AXIS_LENGTH_MM: Float = 28.0f
        private const val AXIS_Z_OFFSET_MM: Float = 0.06f

        private const val GHOST_MESH_ALPHA: Float = 0.16f
        private const val LOWER_LAYER_BRIGHTNESS: Float = 0.78f
        private const val ACTIVE_LAYER_BRIGHTNESS: Float = 1.18f
        private const val ACTIVE_LAYER_HIGHLIGHT_MIX: Float = 0.24f

        private const val ACCENT_LINE_WIDTH_PX: Float = 2.2f
        private const val TOOLPATH_LOWER_LINE_WIDTH_PX: Float = 1.5f
        private const val TOOLPATH_ACTIVE_LINE_WIDTH_PX: Float = 3.0f

        private const val DEFAULT_MESH_HEX: String = "#00AE42"
        private const val GRID_EPSILON_MM: Float = 0.01f
        private const val HEX_BASE: Int = 16
        private const val HEX_RGB_LENGTH: Int = 6
        private const val HEX_ARGB_LENGTH: Int = 8
        private const val RED_SHIFT: Int = 16
        private const val GREEN_SHIFT: Int = 8
        private const val BYTE_MASK: Int = 0xFF
        private const val CHANNEL_MAX: Float = 255.0f

        private val DEFAULT_MESH_RGB: FloatArray = floatArrayOf(0.0f, 0.682f, 0.259f)
        private val SELECTION_ACCENT_RGB: FloatArray = floatArrayOf(0.0f, 0.84f, 0.62f)
        private val WARNING_RED_RGB: FloatArray = floatArrayOf(0.96f, 0.19f, 0.19f)
        private val LIGHT_SKY_RGB: FloatArray = floatArrayOf(1.0f, 1.0f, 1.0f)
        private val LIGHT_GROUND_RGB: FloatArray = floatArrayOf(0.76f, 0.79f, 0.84f)
        private val DARK_SKY_RGB: FloatArray = floatArrayOf(0.86f, 0.90f, 0.97f)
        private val DARK_GROUND_RGB: FloatArray = floatArrayOf(0.32f, 0.36f, 0.42f)

        internal fun packMeshVertices(mesh: Mesh3D): FloatArray {
            val triangles = mesh.triangles
            if (triangles.isEmpty()) {
                return FloatArray(0)
            }
            val out = FloatArray(triangles.size * 3 * MeshProgram.FLOATS_PER_VERTEX)
            var offset = 0
            for (tri in triangles) {
                val n = tri.unitNormal
                val nx = n.x.toFloat()
                val ny = n.y.toFloat()
                val nz = n.z.toFloat()

                out[offset++] = tri.v0.x.toFloat()
                out[offset++] = tri.v0.y.toFloat()
                out[offset++] = tri.v0.z.toFloat()
                out[offset++] = nx
                out[offset++] = ny
                out[offset++] = nz

                out[offset++] = tri.v1.x.toFloat()
                out[offset++] = tri.v1.y.toFloat()
                out[offset++] = tri.v1.z.toFloat()
                out[offset++] = nx
                out[offset++] = ny
                out[offset++] = nz

                out[offset++] = tri.v2.x.toFloat()
                out[offset++] = tri.v2.y.toFloat()
                out[offset++] = tri.v2.z.toFloat()
                out[offset++] = nx
                out[offset++] = ny
                out[offset++] = nz
            }
            return out
        }

        internal fun parseHexRgb(hex: String): FloatArray {
            val cleaned = hex.trim().removePrefix("#")
            val rgbDigits =
                when (cleaned.length) {
                    HEX_RGB_LENGTH -> cleaned
                    HEX_ARGB_LENGTH -> cleaned.substring(2)
                    else -> return DEFAULT_MESH_RGB.copyOf()
                }
            if (!cleaned.all(::isAsciiHexDigit)) {
                return DEFAULT_MESH_RGB.copyOf()
            }
            val parsed = rgbDigits.toIntOrNull(HEX_BASE) ?: return DEFAULT_MESH_RGB.copyOf()
            return floatArrayOf(
                ((parsed shr RED_SHIFT) and BYTE_MASK) / CHANNEL_MAX,
                ((parsed shr GREEN_SHIFT) and BYTE_MASK) / CHANNEL_MAX,
                (parsed and BYTE_MASK) / CHANNEL_MAX,
            )
        }

        private fun isAsciiHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

        private fun defaultSlotHexMap(): Map<Int, String> =
            BuiltInFilaments.defaultAmsSlots().associate { it.slot1Based to it.resolvedColorHex() }

        internal const val DRAG_OUTSIDE_MARGIN_MM: Double = 50.0

        internal fun computeDualNozzleZones(printer: PrinterPreset): DualNozzleZones {
            val width = printer.printableWidthMm
            val dualBounds = printer.effectivePrintableBounds(HotendMode.DUAL)
            val rightBounds = printer.effectivePrintableBounds(HotendMode.RIGHT)
            val overlapStartX = dualBounds.min.x.coerceIn(0.0, width)
            val overlapEndX = dualBounds.max.x.coerceIn(overlapStartX, width)
            val rightEndX = rightBounds.max.x.coerceIn(overlapStartX, width)
            return DualNozzleZones(
                leftOnlyEndX = overlapStartX.toFloat(),
                overlapStartX = overlapStartX.toFloat(),
                overlapEndX = overlapEndX.toFloat(),
                rightEndX = rightEndX.toFloat(),
                envelopeRightX = width.toFloat(),
            )
        }

        internal fun isObjectOutOfBounds(obj: PlateObject, printer: PrinterPreset, hotendMode: HotendMode): Boolean {
            val objectBounds = printer.effectiveBoundsForHotendIndex(obj.hotendIndex, hotendMode)
            return !obj.worldBounds().isWithin(objectBounds)
        }

        internal fun clampDraggedPlatePosition(rawX: Double, rawY: Double, printer: PrinterPreset): Vec2 = Vec2(
            x = rawX.coerceIn(-DRAG_OUTSIDE_MARGIN_MM, printer.printableWidthMm + DRAG_OUTSIDE_MARGIN_MM),
            y = rawY.coerceIn(-DRAG_OUTSIDE_MARGIN_MM, printer.printableDepthMm + DRAG_OUTSIDE_MARGIN_MM),
        )

        internal fun buildBuildPlateGeometry(
            printer: PrinterPreset,
            theme: ViewportThemeMode,
            hotendMode: HotendMode,
        ): PackedPlateGeometry {
            val palette = PlatePalette.forTheme(theme)
            val width = printer.printableWidthMm.toFloat()
            val depth = printer.printableDepthMm.toFloat()
            val height = printer.printableHeightMm.toFloat()

            val opaqueTris = FloatArrayBuilder()
            val overlayTris = FloatArrayBuilder()
            val thinLines = FloatArrayBuilder()
            val accentLines = FloatArrayBuilder()

            // Base build plate quad (left nozzle / standard plate)
            opaqueTris.appendQuadXY(0.0f, width, 0.0f, depth, PLATE_Z_MM, palette.plateColor)

            // Dual-nozzle overlap, left-only & right-reach zone cues clamped strictly to printableWidthMm
            val zones = computeDualNozzleZones(printer)
            if (printer.isDualNozzle) {
                if (zones.leftOnlyEndX > GRID_EPSILON_MM) {
                    overlayTris.appendQuadXY(0.0f, zones.leftOnlyEndX, 0.0f, depth, ZONE_Z_MM, palette.leftOnlyZoneColor)
                }
                if (zones.overlapEndX > zones.overlapStartX + GRID_EPSILON_MM) {
                    overlayTris.appendQuadXY(
                        zones.overlapStartX,
                        zones.overlapEndX,
                        0.0f,
                        depth,
                        ZONE_Z_MM,
                        palette.dualOverlapZoneColor,
                    )
                    accentLines.appendLine(
                        zones.overlapStartX,
                        0.0f,
                        BORDER_Z_MM,
                        zones.overlapStartX,
                        depth,
                        BORDER_Z_MM,
                        palette.dualBorderColor,
                    )
                    accentLines.appendLine(
                        zones.overlapEndX,
                        0.0f,
                        BORDER_Z_MM,
                        zones.overlapEndX,
                        depth,
                        BORDER_Z_MM,
                        palette.dualBorderColor,
                    )
                }
                if (zones.rightEndX > zones.overlapEndX + GRID_EPSILON_MM) {
                    overlayTris.appendQuadXY(zones.overlapEndX, zones.rightEndX, 0.0f, depth, ZONE_Z_MM, palette.rightReachZoneColor)
                    accentLines.appendRectXY(zones.overlapEndX, zones.rightEndX, 0.0f, depth, BORDER_Z_MM, palette.rightReachBorderColor)
                }
            }

            // 10mm minor & 50mm major grid lines
            appendGridLines(thinLines, width, depth, Viewport3dDefaults.BUILD_PLATE_MINOR_GRID_MM, MINOR_GRID_Z_MM, palette.minorGridColor)
            appendGridLines(thinLines, width, depth, Viewport3dDefaults.BUILD_PLATE_MAJOR_GRID_MM, MAJOR_GRID_Z_MM, palette.majorGridColor)

            // Subtle build volume envelope wireframe clamped to printable plate width
            appendBuildVolumeWireframe(thinLines, 0.0f, zones.envelopeRightX, 0.0f, depth, height, palette.volumeFrameColor)

            // Active hotend printable bounds highlight
            val activeBounds = printer.effectivePrintableBounds(hotendMode)
            accentLines.appendRectXY(
                x0 = activeBounds.min.x.toFloat(),
                x1 = activeBounds.max.x.toFloat(),
                y0 = activeBounds.min.y.toFloat(),
                y1 = activeBounds.max.y.toFloat(),
                z = BORDER_Z_MM,
                rgba = palette.activeBoundsBorderColor,
            )

            // X / Y / Z origin axes
            val axisLen = AXIS_LENGTH_MM.coerceAtMost(minOf(width, depth) * 0.25f)
            accentLines.appendLine(0.0f, 0.0f, AXIS_Z_OFFSET_MM, axisLen, 0.0f, AXIS_Z_OFFSET_MM, palette.axisXColor)
            accentLines.appendLine(0.0f, 0.0f, AXIS_Z_OFFSET_MM, 0.0f, axisLen, AXIS_Z_OFFSET_MM, palette.axisYColor)
            accentLines.appendLine(0.0f, 0.0f, AXIS_Z_OFFSET_MM, 0.0f, 0.0f, axisLen + AXIS_Z_OFFSET_MM, palette.axisZColor)

            val floatsPerVertex = ToolpathBufferBuilder.FLOATS_PER_VERTEX
            val opaqueVertCount = opaqueTris.size / floatsPerVertex
            val overlayVertCount = overlayTris.size / floatsPerVertex
            val thinVertCount = thinLines.size / floatsPerVertex
            val accentVertCount = accentLines.size / floatsPerVertex

            val combined = FloatArray(opaqueTris.size + overlayTris.size + thinLines.size + accentLines.size)
            var cursor = 0
            cursor = opaqueTris.copyInto(combined, cursor)
            cursor = overlayTris.copyInto(combined, cursor)
            cursor = thinLines.copyInto(combined, cursor)
            accentLines.copyInto(combined, cursor)

            return PackedPlateGeometry(
                vertexData = combined,
                opaqueTriangleStart = 0,
                opaqueTriangleVertexCount = opaqueVertCount,
                overlayTriangleStart = opaqueVertCount,
                overlayTriangleVertexCount = overlayVertCount,
                thinLineStart = opaqueVertCount + overlayVertCount,
                thinLineVertexCount = thinVertCount,
                accentLineStart = opaqueVertCount + overlayVertCount + thinVertCount,
                accentLineVertexCount = accentVertCount,
            )
        }

        private fun appendGridLines(out: FloatArrayBuilder, width: Float, depth: Float, stepMm: Float, z: Float, rgba: FloatArray) {
            val majorStep = Viewport3dDefaults.BUILD_PLATE_MAJOR_GRID_MM
            val isMinorPass = stepMm < majorStep - GRID_EPSILON_MM
            val xSteps = ceil((width / stepMm).toDouble()).toInt()
            for (i in 0..xSteps) {
                val x = (i * stepMm).coerceAtMost(width)
                if (isMinorPass && isMultipleOf(x, majorStep)) {
                    continue
                }
                out.appendLine(x, 0.0f, z, x, depth, z, rgba)
            }
            val ySteps = ceil((depth / stepMm).toDouble()).toInt()
            for (i in 0..ySteps) {
                val y = (i * stepMm).coerceAtMost(depth)
                if (isMinorPass && isMultipleOf(y, majorStep)) {
                    continue
                }
                out.appendLine(0.0f, y, z, width, y, z, rgba)
            }
        }

        private fun appendBuildVolumeWireframe(
            out: FloatArrayBuilder,
            x0: Float,
            x1: Float,
            y0: Float,
            y1: Float,
            zTop: Float,
            rgba: FloatArray,
        ) {
            out.appendLine(x0, y0, 0.0f, x0, y0, zTop, rgba)
            out.appendLine(x1, y0, 0.0f, x1, y0, zTop, rgba)
            out.appendLine(x1, y1, 0.0f, x1, y1, zTop, rgba)
            out.appendLine(x0, y1, 0.0f, x0, y1, zTop, rgba)
            out.appendRectXY(x0, x1, y0, y1, zTop, rgba)
        }

        private fun isMultipleOf(value: Float, step: Float): Boolean {
            val remainder = value % step
            return remainder < GRID_EPSILON_MM || (step - remainder) < GRID_EPSILON_MM
        }
    }
}

internal data class DualNozzleZones(
    val leftOnlyEndX: Float,
    val overlapStartX: Float,
    val overlapEndX: Float,
    val rightEndX: Float,
    val envelopeRightX: Float,
)

internal data class DragMoveResult(val objectId: String, val newX: Double, val newY: Double)

private data class ActiveObjectDrag(
    val objectId: String,
    val grabOffsetX: Double,
    val grabOffsetY: Double,
    var lastEmittedX: Double,
    var lastEmittedY: Double,
)

internal data class PackedPlateGeometry(
    val vertexData: FloatArray,
    val opaqueTriangleStart: Int,
    val opaqueTriangleVertexCount: Int,
    val overlayTriangleStart: Int,
    val overlayTriangleVertexCount: Int,
    val thinLineStart: Int,
    val thinLineVertexCount: Int,
    val accentLineStart: Int,
    val accentLineVertexCount: Int,
)

private class PlatePalette(
    val plateColor: FloatArray,
    val minorGridColor: FloatArray,
    val majorGridColor: FloatArray,
    val volumeFrameColor: FloatArray,
    val activeBoundsBorderColor: FloatArray,
    val leftOnlyZoneColor: FloatArray,
    val dualOverlapZoneColor: FloatArray,
    val dualBorderColor: FloatArray,
    val rightReachZoneColor: FloatArray,
    val rightReachBorderColor: FloatArray,
    val axisXColor: FloatArray,
    val axisYColor: FloatArray,
    val axisZColor: FloatArray,
) {
    companion object {
        private val LIGHT_PALETTE =
            PlatePalette(
                plateColor = floatArrayOf(0.878f, 0.902f, 0.933f, 1.0f),
                minorGridColor = floatArrayOf(0.66f, 0.70f, 0.76f, 0.45f),
                majorGridColor = floatArrayOf(0.45f, 0.51f, 0.59f, 0.78f),
                volumeFrameColor = floatArrayOf(0.42f, 0.48f, 0.56f, 0.28f),
                activeBoundsBorderColor = floatArrayOf(0.0f, 0.62f, 0.40f, 0.95f),
                leftOnlyZoneColor = floatArrayOf(0.95f, 0.65f, 0.15f, 0.20f),
                dualOverlapZoneColor = floatArrayOf(0.0f, 0.68f, 0.48f, 0.11f),
                dualBorderColor = floatArrayOf(0.0f, 0.58f, 0.42f, 0.72f),
                rightReachZoneColor = floatArrayOf(0.16f, 0.58f, 0.96f, 0.22f),
                rightReachBorderColor = floatArrayOf(0.12f, 0.48f, 0.88f, 0.85f),
                axisXColor = floatArrayOf(0.90f, 0.22f, 0.21f, 1.0f),
                axisYColor = floatArrayOf(0.22f, 0.65f, 0.26f, 1.0f),
                axisZColor = floatArrayOf(0.18f, 0.52f, 0.92f, 1.0f),
            )

        private val DARK_PALETTE =
            PlatePalette(
                plateColor = floatArrayOf(0.125f, 0.149f, 0.188f, 1.0f),
                minorGridColor = floatArrayOf(0.32f, 0.37f, 0.45f, 0.35f),
                majorGridColor = floatArrayOf(0.46f, 0.52f, 0.62f, 0.70f),
                volumeFrameColor = floatArrayOf(0.55f, 0.62f, 0.72f, 0.22f),
                activeBoundsBorderColor = floatArrayOf(0.0f, 0.82f, 0.56f, 0.95f),
                leftOnlyZoneColor = floatArrayOf(1.0f, 0.65f, 0.16f, 0.18f),
                dualOverlapZoneColor = floatArrayOf(0.0f, 0.80f, 0.56f, 0.09f),
                dualBorderColor = floatArrayOf(0.0f, 0.80f, 0.58f, 0.65f),
                rightReachZoneColor = floatArrayOf(0.20f, 0.68f, 1.0f, 0.20f),
                rightReachBorderColor = floatArrayOf(0.28f, 0.72f, 1.0f, 0.85f),
                axisXColor = floatArrayOf(0.94f, 0.33f, 0.31f, 1.0f),
                axisYColor = floatArrayOf(0.40f, 0.73f, 0.42f, 1.0f),
                axisZColor = floatArrayOf(0.26f, 0.65f, 0.96f, 1.0f),
            )

        private val AMOLED_PALETTE =
            PlatePalette(
                plateColor = floatArrayOf(0.043f, 0.051f, 0.063f, 1.0f),
                minorGridColor = floatArrayOf(0.22f, 0.26f, 0.32f, 0.35f),
                majorGridColor = floatArrayOf(0.36f, 0.42f, 0.50f, 0.68f),
                volumeFrameColor = floatArrayOf(0.44f, 0.50f, 0.58f, 0.18f),
                activeBoundsBorderColor = floatArrayOf(0.0f, 0.86f, 0.58f, 0.95f),
                leftOnlyZoneColor = floatArrayOf(1.0f, 0.64f, 0.15f, 0.16f),
                dualOverlapZoneColor = floatArrayOf(0.0f, 0.84f, 0.58f, 0.08f),
                dualBorderColor = floatArrayOf(0.0f, 0.84f, 0.58f, 0.62f),
                rightReachZoneColor = floatArrayOf(0.18f, 0.66f, 1.0f, 0.18f),
                rightReachBorderColor = floatArrayOf(0.28f, 0.72f, 1.0f, 0.82f),
                axisXColor = floatArrayOf(0.94f, 0.33f, 0.31f, 1.0f),
                axisYColor = floatArrayOf(0.40f, 0.73f, 0.42f, 1.0f),
                axisZColor = floatArrayOf(0.26f, 0.65f, 0.96f, 1.0f),
            )

        fun forTheme(theme: ViewportThemeMode): PlatePalette = when (theme) {
            ViewportThemeMode.LIGHT -> LIGHT_PALETTE
            ViewportThemeMode.DARK -> DARK_PALETTE
            ViewportThemeMode.AMOLED_BLACK -> AMOLED_PALETTE
        }
    }
}

private class FloatArrayBuilder(initialCapacity: Int = 256) {
    private var buffer = FloatArray(initialCapacity)
    var size: Int = 0
        private set

    fun appendVertex(x: Float, y: Float, z: Float, rgba: FloatArray) {
        ensureCapacity(ToolpathBufferBuilder.FLOATS_PER_VERTEX)
        buffer[size++] = x
        buffer[size++] = y
        buffer[size++] = z
        buffer[size++] = rgba[0]
        buffer[size++] = rgba[1]
        buffer[size++] = rgba[2]
        buffer[size++] = rgba[3]
    }

    fun appendLine(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, rgba: FloatArray) {
        appendVertex(x0, y0, z0, rgba)
        appendVertex(x1, y1, z1, rgba)
    }

    fun appendRectXY(x0: Float, x1: Float, y0: Float, y1: Float, z: Float, rgba: FloatArray) {
        appendLine(x0, y0, z, x1, y0, z, rgba)
        appendLine(x1, y0, z, x1, y1, z, rgba)
        appendLine(x1, y1, z, x0, y1, z, rgba)
        appendLine(x0, y1, z, x0, y0, z, rgba)
    }

    fun appendQuadXY(x0: Float, x1: Float, y0: Float, y1: Float, z: Float, rgba: FloatArray) {
        appendVertex(x0, y0, z, rgba)
        appendVertex(x1, y0, z, rgba)
        appendVertex(x1, y1, z, rgba)
        appendVertex(x0, y0, z, rgba)
        appendVertex(x1, y1, z, rgba)
        appendVertex(x0, y1, z, rgba)
    }

    fun copyInto(destination: FloatArray, destinationOffset: Int): Int {
        buffer.copyInto(destination, destinationOffset, 0, size)
        return destinationOffset + size
    }

    private fun ensureCapacity(additional: Int) {
        val needed = size + additional
        if (needed <= buffer.size) {
            return
        }
        val expanded = maxOf(buffer.size * 2, needed)
        buffer = buffer.copyOf(expanded)
    }
}
