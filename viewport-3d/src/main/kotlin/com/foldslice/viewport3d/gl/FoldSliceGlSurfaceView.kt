package com.foldslice.viewport3d.gl

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.foldslice.viewport3d.ui.ViewportGestureDetector
import com.foldslice.viewport3d.ui.ViewportGestureListener
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.hypot

/**
 * OpenGL ES 3.0 [GLSurfaceView] configured for battery-efficient on-demand rendering
 * (`RENDERMODE_WHEN_DIRTY`), EGL context retention across foldable posture changes,
 * and a resilient MSAA-to-16-bit-depth `EGLConfigChooser`.
 */
class FoldSliceGlSurfaceView(context: Context) : GLSurfaceView(context) {
    private val renderer = FoldSliceGlRenderer()
    private val gestureDetector: ViewportGestureDetector
    private val touchSlopPx: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var clickCandidate: Boolean = false
    private var touchDownX: Float = 0.0f
    private var touchDownY: Float = 0.0f

    private var onObjectSelected: (String?) -> Unit = {}
    private var onFacePickedForLayFlat: (objectId: String, triangleIndex: Int) -> Unit = { _, _ -> }
    private var onObjectDraggedOnPlate: (objectId: String, newX: Double, newY: Double) -> Unit = { _, _, _ -> }
    private var onObjectDragFinished: (objectId: String) -> Unit = {}

    init {
        setEGLContextClientVersion(GLES_MAJOR_VERSION)
        setEGLConfigChooser(ResilientEglConfigChooser())
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        isFocusable = true
        isFocusableInTouchMode = true

        gestureDetector =
            ViewportGestureDetector(
                context = context,
                listener =
                object : ViewportGestureListener {
                    override fun onOrbit(deltaAzimuthRad: Double, deltaElevationRad: Double) {
                        queueEvent {
                            renderer.orbit(deltaAzimuthRad, deltaElevationRad)
                            requestRender()
                        }
                    }

                    override fun onZoom(scaleFactor: Double) {
                        queueEvent {
                            renderer.zoom(scaleFactor)
                            requestRender()
                        }
                    }

                    override fun onPan(deltaScreenX: Float, deltaScreenY: Float) {
                        queueEvent {
                            renderer.pan(deltaScreenX, deltaScreenY)
                            requestRender()
                        }
                    }

                    override fun onDoubleTapReset() {
                        resetCamera()
                    }

                    override fun onSingleTap(screenX: Float, screenY: Float) {
                        queueEvent {
                            val hit = renderer.pickAtScreenPoint(screenX, screenY)
                            val layFlatMode = renderer.isLayFlatPickMode()
                            post {
                                if (layFlatMode) {
                                    if (hit != null) {
                                        onFacePickedForLayFlat(hit.objectId, hit.triangleIndex)
                                    }
                                } else {
                                    onObjectSelected(hit?.objectId)
                                }
                            }
                        }
                    }

                    override fun onDragStart(
                        downX: Float,
                        downY: Float,
                        currentX: Float,
                        currentY: Float,
                        deltaAzimuthRad: Double,
                        deltaElevationRad: Double,
                    ) {
                        queueEvent {
                            val move =
                                renderer.handleDragStart(
                                    downX = downX,
                                    downY = downY,
                                    currentX = currentX,
                                    currentY = currentY,
                                    deltaAzimuthRad = deltaAzimuthRad,
                                    deltaElevationRad = deltaElevationRad,
                                )
                            if (move != null) {
                                post {
                                    onObjectDraggedOnPlate(move.objectId, move.newX, move.newY)
                                }
                            }
                            requestRender()
                        }
                    }

                    override fun onDragMove(screenX: Float, screenY: Float, deltaAzimuthRad: Double, deltaElevationRad: Double) {
                        queueEvent {
                            val move =
                                renderer.handleDragMove(
                                    currentX = screenX,
                                    currentY = screenY,
                                    deltaAzimuthRad = deltaAzimuthRad,
                                    deltaElevationRad = deltaElevationRad,
                                )
                            if (move != null) {
                                post {
                                    onObjectDraggedOnPlate(move.objectId, move.newX, move.newY)
                                }
                            }
                            requestRender()
                        }
                    }

                    override fun onDragEnd() {
                        queueEvent {
                            val finishedId = renderer.handleDragEnd()
                            if (finishedId != null) {
                                post {
                                    onObjectDragFinished(finishedId)
                                }
                                requestRender()
                            }
                        }
                    }
                },
            )
    }

    fun setCallbacks(
        onObjectSelected: (String?) -> Unit,
        onFacePickedForLayFlat: (objectId: String, triangleIndex: Int) -> Unit,
        onObjectDraggedOnPlate: (objectId: String, newX: Double, newY: Double) -> Unit = { _, _, _ -> },
        onObjectDragFinished: (objectId: String) -> Unit = {},
    ) {
        this.onObjectSelected = onObjectSelected
        this.onFacePickedForLayFlat = onFacePickedForLayFlat
        this.onObjectDraggedOnPlate = onObjectDraggedOnPlate
        this.onObjectDragFinished = onObjectDragFinished
    }

    fun updateRenderState(state: ViewportRenderState) {
        queueEvent {
            renderer.updateState(state)
            val cancelledDragId = renderer.consumeCancelledDragObjectId()
            if (cancelledDragId != null) {
                post {
                    onObjectDragFinished(cancelledDragId)
                }
            }
            requestRender()
        }
    }

    fun resetCamera() {
        queueEvent {
            renderer.resetCamera()
            requestRender()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clickCandidate = true
                touchDownX = event.x
                touchDownY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                clickCandidate = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1 || hypot(event.x - touchDownX, event.y - touchDownY) >= touchSlopPx) {
                    clickCandidate = false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (clickCandidate) {
                    clickCandidate = false
                    performClick()
                }
            }
        }
        return gestureDetector.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    private class ResilientEglConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (spec in CONFIG_SPECS) {
                val chosen = findMatchingConfig(egl, display, spec)
                if (chosen != null) {
                    return chosen
                }
            }
            error("No compatible OpenGL ES 3.0 RGBA8888 EGL configuration found on this device.")
        }

        private fun findMatchingConfig(egl: EGL10, display: EGLDisplay, spec: ConfigSpec): EGLConfig? {
            val countArray = IntArray(1)
            val attribs = spec.toAttribArray()
            if (!egl.eglChooseConfig(display, attribs, null, 0, countArray) || countArray[0] <= 0) {
                return null
            }
            val configs = arrayOfNulls<EGLConfig>(countArray[0])
            if (!egl.eglChooseConfig(display, attribs, configs, configs.size, countArray)) {
                return null
            }
            val value = IntArray(1)
            for (i in 0 until countArray[0]) {
                val cfg = configs[i] ?: continue
                val r = queryAttrib(egl, display, cfg, EGL10.EGL_RED_SIZE, value)
                val g = queryAttrib(egl, display, cfg, EGL10.EGL_GREEN_SIZE, value)
                val b = queryAttrib(egl, display, cfg, EGL10.EGL_BLUE_SIZE, value)
                val a = queryAttrib(egl, display, cfg, EGL10.EGL_ALPHA_SIZE, value)
                val d = queryAttrib(egl, display, cfg, EGL10.EGL_DEPTH_SIZE, value)
                val samples = queryAttrib(egl, display, cfg, EGL10.EGL_SAMPLES, value)
                val meetsColor = r == RGBA_CHANNEL_BITS && g == RGBA_CHANNEL_BITS && b == RGBA_CHANNEL_BITS && a == RGBA_CHANNEL_BITS
                val meetsDepth = d >= spec.depthBits
                val meetsSamples = samples >= spec.minSamples
                if (meetsColor && meetsDepth && meetsSamples) {
                    return cfg
                }
            }
            return null
        }

        private fun queryAttrib(egl: EGL10, display: EGLDisplay, config: EGLConfig, attrib: Int, scratch: IntArray): Int =
            if (egl.eglGetConfigAttrib(display, config, attrib, scratch)) scratch[0] else 0
    }

    private data class ConfigSpec(val depthBits: Int, val minSamples: Int, val renderableType: Int) {
        fun toAttribArray(): IntArray = if (minSamples > 0) {
            intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE,
                renderableType,
                EGL10.EGL_RED_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_GREEN_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_BLUE_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_ALPHA_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_DEPTH_SIZE,
                depthBits,
                EGL10.EGL_STENCIL_SIZE,
                0,
                EGL10.EGL_SAMPLE_BUFFERS,
                1,
                EGL10.EGL_SAMPLES,
                minSamples,
                EGL10.EGL_NONE,
            )
        } else {
            intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE,
                renderableType,
                EGL10.EGL_RED_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_GREEN_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_BLUE_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_ALPHA_SIZE,
                RGBA_CHANNEL_BITS,
                EGL10.EGL_DEPTH_SIZE,
                depthBits,
                EGL10.EGL_STENCIL_SIZE,
                0,
                EGL10.EGL_NONE,
            )
        }
    }

    private companion object {
        private const val GLES_MAJOR_VERSION: Int = 3
        private const val RGBA_CHANNEL_BITS: Int = 8
        private const val DEPTH_HIGH_BITS: Int = 24
        private const val DEPTH_FALLBACK_BITS: Int = 16
        private const val MSAA_SAMPLES: Int = 4

        private val CONFIG_SPECS: List<ConfigSpec> =
            listOf(
                ConfigSpec(depthBits = DEPTH_HIGH_BITS, minSamples = MSAA_SAMPLES, renderableType = EGLExt.EGL_OPENGL_ES3_BIT_KHR),
                ConfigSpec(depthBits = DEPTH_HIGH_BITS, minSamples = MSAA_SAMPLES, renderableType = EGL14.EGL_OPENGL_ES2_BIT),
                ConfigSpec(depthBits = DEPTH_HIGH_BITS, minSamples = 0, renderableType = EGLExt.EGL_OPENGL_ES3_BIT_KHR),
                ConfigSpec(depthBits = DEPTH_HIGH_BITS, minSamples = 0, renderableType = EGL14.EGL_OPENGL_ES2_BIT),
                ConfigSpec(depthBits = DEPTH_FALLBACK_BITS, minSamples = 0, renderableType = EGLExt.EGL_OPENGL_ES3_BIT_KHR),
                ConfigSpec(depthBits = DEPTH_FALLBACK_BITS, minSamples = 0, renderableType = EGL14.EGL_OPENGL_ES2_BIT),
            )
    }
}
