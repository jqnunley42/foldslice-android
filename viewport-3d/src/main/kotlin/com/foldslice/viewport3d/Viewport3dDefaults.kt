package com.foldslice.viewport3d

object Viewport3dDefaults {
    const val DEFAULT_FOV_Y_DEG: Float = 45.0f
    const val DEFAULT_NEAR_PLANE_MM: Float = 1.0f
    const val DEFAULT_FAR_PLANE_MM: Float = 2500.0f
    const val BUILD_PLATE_GRID_STEP_MM: Float = 20.0f

    const val BUILD_PLATE_MINOR_GRID_MM: Float = 10.0f
    const val BUILD_PLATE_MAJOR_GRID_MM: Float = 50.0f

    const val MIN_CAMERA_ELEVATION_DEG: Double = 5.0
    const val MAX_CAMERA_ELEVATION_DEG: Double = 88.0
    const val MIN_CAMERA_DISTANCE_MM: Double = 30.0
    const val MAX_CAMERA_DISTANCE_MM: Double = 1500.0

    const val DEFAULT_OVERHANG_THRESHOLD_DEG: Double = 45.0
    const val OVERHANG_MIN_Z_MM: Float = 0.25f
}
