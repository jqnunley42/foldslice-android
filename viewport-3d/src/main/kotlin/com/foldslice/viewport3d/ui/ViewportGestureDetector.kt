package com.foldslice.viewport3d.ui

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Callbacks emitted by [ViewportGestureDetector] for camera navigation, raycast picking,
 * and optional 1-finger on-bed object dragging.
 */
interface ViewportGestureListener {
    fun onOrbit(deltaAzimuthRad: Double, deltaElevationRad: Double)

    fun onZoom(scaleFactor: Double)

    fun onPan(deltaScreenX: Float, deltaScreenY: Float)

    fun onDoubleTapReset()

    fun onSingleTap(screenX: Float, screenY: Float)

    fun onDragStart(downX: Float, downY: Float, currentX: Float, currentY: Float, deltaAzimuthRad: Double, deltaElevationRad: Double) {
        onOrbit(deltaAzimuthRad, deltaElevationRad)
    }

    fun onDragMove(screenX: Float, screenY: Float, deltaAzimuthRad: Double, deltaElevationRad: Double) {
        onOrbit(deltaAzimuthRad, deltaElevationRad)
    }

    fun onDragEnd() = Unit
}

/**
 * Multi-touch gesture controller supporting foldable screens and phones:
 * - 1-finger drag dispatches drag-start/move/end events so callers can either drag a raycast-hit
 *   object across the build plate or orbit the turntable camera seamlessly.
 * - 2-finger pinch simultaneously zooms and pans along the build-plate `XY` plane.
 * - Double-tap resets to the isometric printer-fitted camera pose.
 * - Confirmed single-tap emits exact screen coordinates for object selection or Lay Flat face picking.
 */
class ViewportGestureDetector(context: Context, private val listener: ViewportGestureListener) {
    private val touchSlopPx: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var activeSinglePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downSingleX: Float = 0.0f
    private var downSingleY: Float = 0.0f
    private var lastSingleX: Float = 0.0f
    private var lastSingleY: Float = 0.0f
    private var isDraggingSingleFinger: Boolean = false

    private var hadMultiTouch: Boolean = false
    private var prevMultiSpanPx: Float = 0.0f
    private var prevMultiFocusX: Float = 0.0f
    private var prevMultiFocusY: Float = 0.0f

    private val tapDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (!hadMultiTouch) {
                        listener.onSingleTap(e.x, e.y)
                        return true
                    }
                    return false
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (!hadMultiTouch) {
                        listener.onDoubleTapReset()
                        return true
                    }
                    return false
                }
            },
        )

    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handleActionDown(event)
                tapDetector.onTouchEvent(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!hadMultiTouch) {
                    val cancelEvent = MotionEvent.obtain(event)
                    try {
                        cancelEvent.action = MotionEvent.ACTION_CANCEL
                        tapDetector.onTouchEvent(cancelEvent)
                    } finally {
                        cancelEvent.recycle()
                    }
                }
                handlePointerDown(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!hadMultiTouch && event.pointerCount < 2) {
                    tapDetector.onTouchEvent(event)
                }
                handleActionMove(event)
            }
            MotionEvent.ACTION_POINTER_UP -> handlePointerUp(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!hadMultiTouch) {
                    tapDetector.onTouchEvent(event)
                }
                if (isDraggingSingleFinger) {
                    isDraggingSingleFinger = false
                    listener.onDragEnd()
                }
                resetGestureState()
            }
        }
        return true
    }

    private fun handleActionDown(event: MotionEvent) {
        hadMultiTouch = false
        isDraggingSingleFinger = false
        activeSinglePointerId = event.getPointerId(0)
        downSingleX = event.getX(0)
        downSingleY = event.getY(0)
        lastSingleX = downSingleX
        lastSingleY = downSingleY
        prevMultiSpanPx = 0.0f
    }

    private fun handlePointerDown(event: MotionEvent) {
        hadMultiTouch = true
        if (isDraggingSingleFinger) {
            isDraggingSingleFinger = false
            listener.onDragEnd()
        }
        if (event.pointerCount >= 2) {
            captureMultiTouchAnchor(event)
        }
    }

    private fun handleActionMove(event: MotionEvent) {
        if (event.pointerCount >= 2) {
            hadMultiTouch = true
            handleMultiTouchMove(event)
            return
        }

        if (hadMultiTouch) {
            return
        }

        val pointerIndex = event.findPointerIndex(activeSinglePointerId)
        if (pointerIndex < 0) {
            return
        }

        val currentX = event.getX(pointerIndex)
        val currentY = event.getY(pointerIndex)
        val dx = currentX - lastSingleX
        val dy = currentY - lastSingleY

        // Dragging right rotates camera eye left (-az) so model turns right with the finger.
        // Dragging down raises camera elevation (+el) so the top face tilts toward the viewer.
        val deltaAzimuthRad = -dx.toDouble() * ORBIT_RAD_PER_PX
        val deltaElevationRad = dy.toDouble() * ORBIT_RAD_PER_PX

        if (!isDraggingSingleFinger) {
            if (hypot(dx, dy) < touchSlopPx) {
                return
            }
            isDraggingSingleFinger = true
            lastSingleX = currentX
            lastSingleY = currentY
            listener.onDragStart(
                downX = downSingleX,
                downY = downSingleY,
                currentX = currentX,
                currentY = currentY,
                deltaAzimuthRad = deltaAzimuthRad,
                deltaElevationRad = deltaElevationRad,
            )
            return
        }

        lastSingleX = currentX
        lastSingleY = currentY
        listener.onDragMove(
            screenX = currentX,
            screenY = currentY,
            deltaAzimuthRad = deltaAzimuthRad,
            deltaElevationRad = deltaElevationRad,
        )
    }

    private fun handlePointerUp(event: MotionEvent) {
        val remainingPointers = event.pointerCount - 1
        if (remainingPointers >= 2) {
            val liftedIndex = event.actionIndex
            captureMultiTouchAnchor(event, excludedIndex = liftedIndex)
        } else {
            prevMultiSpanPx = 0.0f
        }
    }

    private fun handleMultiTouchMove(event: MotionEvent) {
        val x0 = event.getX(0)
        val y0 = event.getY(0)
        val x1 = event.getX(1)
        val y1 = event.getY(1)

        val focusX = (x0 + x1) * HALF_FACTOR
        val focusY = (y0 + y1) * HALF_FACTOR
        val spanPx = hypot(x1 - x0, y1 - y0)

        if (prevMultiSpanPx > MIN_PINCH_SPAN_PX && spanPx > MIN_PINCH_SPAN_PX) {
            val scaleFactor = (spanPx / prevMultiSpanPx).toDouble()
            listener.onZoom(scaleFactor)
            val deltaX = focusX - prevMultiFocusX
            val deltaY = focusY - prevMultiFocusY
            if (deltaX != 0.0f || deltaY != 0.0f) {
                listener.onPan(deltaX, deltaY)
            }
        }

        prevMultiSpanPx = spanPx
        prevMultiFocusX = focusX
        prevMultiFocusY = focusY
    }

    private fun captureMultiTouchAnchor(event: MotionEvent, excludedIndex: Int = -1) {
        var firstIdx = -1
        var secondIdx = -1
        for (i in 0 until event.pointerCount) {
            if (i != excludedIndex) {
                if (firstIdx < 0) {
                    firstIdx = i
                } else {
                    secondIdx = i
                    break
                }
            }
        }
        if (firstIdx < 0 || secondIdx < 0) {
            prevMultiSpanPx = 0.0f
            return
        }
        val x0 = event.getX(firstIdx)
        val y0 = event.getY(firstIdx)
        val x1 = event.getX(secondIdx)
        val y1 = event.getY(secondIdx)
        prevMultiFocusX = (x0 + x1) * HALF_FACTOR
        prevMultiFocusY = (y0 + y1) * HALF_FACTOR
        prevMultiSpanPx = hypot(x1 - x0, y1 - y0)
    }

    private fun resetGestureState() {
        activeSinglePointerId = MotionEvent.INVALID_POINTER_ID
        isDraggingSingleFinger = false
        hadMultiTouch = false
        prevMultiSpanPx = 0.0f
    }

    private companion object {
        private const val ORBIT_RAD_PER_PX: Double = 0.0065
        private const val HALF_FACTOR: Float = 0.5f
        private const val MIN_PINCH_SPAN_PX: Float = 8.0f
    }
}
