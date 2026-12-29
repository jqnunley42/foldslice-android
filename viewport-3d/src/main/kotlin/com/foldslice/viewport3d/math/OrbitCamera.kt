package com.foldslice.viewport3d.math

import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.Vec3
import com.foldslice.viewport3d.Viewport3dDefaults
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure-Kotlin spherical turntable camera orbiting around a 3D build-plate [target] (`Z`-up).
 *
 * - `azimuthRad`: horizontal angle around `+Z` (`-45 deg` isometric front-right default).
 * - `elevationRad`: angle above the `XY` build plate, strictly clamped to `[5 deg .. 88 deg]`.
 * - `distanceMm`: eye-to-target radius in millimeters, strictly clamped to `[30 mm .. 1500 mm]`.
 */
class OrbitCamera(
    initialPrinter: PrinterPreset = BuiltInPrinters.DEFAULT,
    val fovYDeg: Double = Viewport3dDefaults.DEFAULT_FOV_Y_DEG.toDouble(),
    val nearPlaneMm: Double = Viewport3dDefaults.DEFAULT_NEAR_PLANE_MM.toDouble(),
    val baseFarPlaneMm: Double = Viewport3dDefaults.DEFAULT_FAR_PLANE_MM.toDouble(),
) {
    var azimuthRad: Double = DEFAULT_ISOMETRIC_AZIMUTH_RAD
        private set

    var elevationRad: Double = DEFAULT_ISOMETRIC_ELEVATION_RAD
        private set

    var distanceMm: Double = DEFAULT_INITIAL_DISTANCE_MM
        private set

    var target: Vec3 = Vec3.ZERO
        private set

    init {
        fitToPrinter(initialPrinter)
    }

    /**
     * Resets the camera to a balanced front-right-top isometric view centered on [printer]'s build plate.
     */
    fun fitToPrinter(printer: PrinterPreset) {
        val centerX = printer.printableWidthMm * HALF_FACTOR
        val centerY = printer.printableDepthMm * HALF_FACTOR
        target = Vec3(x = centerX, y = centerY, z = 0.0)
        azimuthRad = DEFAULT_ISOMETRIC_AZIMUTH_RAD
        elevationRad = DEFAULT_ISOMETRIC_ELEVATION_RAD.coerceIn(MIN_ELEVATION_RAD, MAX_ELEVATION_RAD)

        val plateRadiusMm = hypot(printer.printableWidthMm, printer.printableDepthMm) * HALF_FACTOR
        val halfFovRad = Math.toRadians(fovYDeg * HALF_FACTOR)
        val idealDistanceMm = (plateRadiusMm / tan(halfFovRad)) * FIT_DISTANCE_MARGIN
        distanceMm = idealDistanceMm.coerceIn(MIN_DISTANCE_MM, MAX_DISTANCE_MM)
    }

    /**
     * Applies a spherical turntable orbit delta, wrapping azimuth to `[-PI, PI]`
     * and clamping elevation strictly to `[5 deg .. 88 deg]`.
     */
    fun orbit(
        deltaAzimuthRad: Double,
        deltaElevationRad: Double,
    ) {
        if (!deltaAzimuthRad.isFinite() || !deltaElevationRad.isFinite()) {
            return
        }
        azimuthRad = wrapAngleRad(azimuthRad + deltaAzimuthRad)
        elevationRad = (elevationRad + deltaElevationRad).coerceIn(MIN_ELEVATION_RAD, MAX_ELEVATION_RAD)
    }

    /**
     * Scales eye distance inversely by [scaleFactor] (`> 1.0` zooms in closer, `< 1.0` zooms out farther),
     * clamped strictly to `[30 mm .. 1500 mm]`.
     */
    fun zoom(scaleFactor: Double) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0.0) {
            return
        }
        val clampedScale = scaleFactor.coerceIn(MIN_ZOOM_STEP_SCALE, MAX_ZOOM_STEP_SCALE)
        distanceMm = (distanceMm / clampedScale).coerceIn(MIN_DISTANCE_MM, MAX_DISTANCE_MM)
    }

    /**
     * Translates [target] across the `XY` build-plate plane (`Z` preserved) in proportion to
     * screen-space drag deltas and current camera distance.
     */
    fun panOnPlate(
        deltaScreenX: Float,
        deltaScreenY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        if (viewportWidth <= 0 || viewportHeight <= 0) {
            return
        }
        if (!deltaScreenX.isFinite() || !deltaScreenY.isFinite()) {
            return
        }

        val halfFovRad = Math.toRadians(fovYDeg * HALF_FACTOR)
        val mmPerPixel = (VIEW_SPAN_FACTOR * distanceMm * tan(halfFovRad)) / viewportHeight.toDouble()

        val rightXY = Vec3(x = -sin(azimuthRad), y = cos(azimuthRad), z = 0.0)
        val forwardXY = Vec3(x = -cos(azimuthRad), y = -sin(azimuthRad), z = 0.0)
        val elevationProjection = sin(elevationRad).coerceAtLeast(MIN_PAN_ELEVATION_SIN)

        val worldDelta =
            rightXY * (-deltaScreenX.toDouble() * mmPerPixel) +
                forwardXY * ((deltaScreenY.toDouble() * mmPerPixel) / elevationProjection)

        target =
            Vec3(
                x = (target.x + worldDelta.x).coerceIn(-MAX_PAN_COORD_ABS_MM, MAX_PAN_COORD_ABS_MM),
                y = (target.y + worldDelta.y).coerceIn(-MAX_PAN_COORD_ABS_MM, MAX_PAN_COORD_ABS_MM),
                z = target.z,
            )
    }

    /**
     * Updates camera spherical coordinates directly with all safety clamps enforced.
     */
    fun setPose(
        azimuthRad: Double = this.azimuthRad,
        elevationRad: Double = this.elevationRad,
        distanceMm: Double = this.distanceMm,
        target: Vec3 = this.target,
    ) {
        if (azimuthRad.isFinite()) {
            this.azimuthRad = wrapAngleRad(azimuthRad)
        }
        if (elevationRad.isFinite()) {
            this.elevationRad = elevationRad.coerceIn(MIN_ELEVATION_RAD, MAX_ELEVATION_RAD)
        }
        if (distanceMm.isFinite()) {
            this.distanceMm = distanceMm.coerceIn(MIN_DISTANCE_MM, MAX_DISTANCE_MM)
        }
        if (target.isFinite) {
            this.target = target
        }
    }

    fun eyePosition(): Vec3 {
        val horizontalRadius = distanceMm * cos(elevationRad)
        return Vec3(
            x = target.x + horizontalRadius * cos(azimuthRad),
            y = target.y + horizontalRadius * sin(azimuthRad),
            z = target.z + distanceMm * sin(elevationRad),
        )
    }

    fun viewMatrix(): FloatArray = Mat4.lookAt(eye = eyePosition(), target = target, worldUp = Vec3.UNIT_Z)

    fun projectionMatrix(aspectRatio: Float): FloatArray {
        val safeAspect =
            if (aspectRatio.isFinite() && aspectRatio >= MIN_VALID_ASPECT) {
                aspectRatio.toDouble()
            } else {
                1.0
            }
        val dynamicFarPlane = maxOf(baseFarPlaneMm, distanceMm * FAR_PLANE_DISTANCE_MULTIPLIER + FAR_PLANE_BUFFER_MM)
        return Mat4.perspective(
            fovYRad = Math.toRadians(fovYDeg),
            aspectRatio = safeAspect,
            nearMm = nearPlaneMm,
            farMm = dynamicFarPlane,
        )
    }

    fun viewProjectionMatrix(aspectRatio: Float): FloatArray =
        Mat4.multiply(
            lhs = projectionMatrix(aspectRatio),
            rhs = viewMatrix(),
        )

    private fun wrapAngleRad(angleRad: Double): Double {
        var wrapped = angleRad % TWO_PI
        if (wrapped > PI) {
            wrapped -= TWO_PI
        } else if (wrapped < -PI) {
            wrapped += TWO_PI
        }
        return wrapped
    }

    companion object {
        const val MIN_DISTANCE_MM: Double = Viewport3dDefaults.MIN_CAMERA_DISTANCE_MM
        const val MAX_DISTANCE_MM: Double = Viewport3dDefaults.MAX_CAMERA_DISTANCE_MM

        val MIN_ELEVATION_RAD: Double = Math.toRadians(Viewport3dDefaults.MIN_CAMERA_ELEVATION_DEG)
        val MAX_ELEVATION_RAD: Double = Math.toRadians(Viewport3dDefaults.MAX_CAMERA_ELEVATION_DEG)

        val DEFAULT_ISOMETRIC_AZIMUTH_RAD: Double = -PI * 0.25
        val DEFAULT_ISOMETRIC_ELEVATION_RAD: Double = atan(1.0 / sqrt(2.0))

        private const val DEFAULT_INITIAL_DISTANCE_MM: Double = 500.0
        private const val HALF_FACTOR: Double = 0.5
        private const val VIEW_SPAN_FACTOR: Double = 2.0
        private const val FIT_DISTANCE_MARGIN: Double = 1.25
        private const val TWO_PI: Double = 2.0 * PI
        private const val MIN_ZOOM_STEP_SCALE: Double = 0.1
        private const val MAX_ZOOM_STEP_SCALE: Double = 10.0
        private const val MIN_PAN_ELEVATION_SIN: Double = 0.35
        private const val MAX_PAN_COORD_ABS_MM: Double = 3000.0
        private const val MIN_VALID_ASPECT: Float = 0.05f
        private const val FAR_PLANE_DISTANCE_MULTIPLIER: Double = 2.5
        private const val FAR_PLANE_BUFFER_MM: Double = 600.0
    }
}
