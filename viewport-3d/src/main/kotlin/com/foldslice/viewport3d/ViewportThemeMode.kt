package com.foldslice.viewport3d

enum class ViewportThemeMode(
    val displayName: String,
    val clearRed: Float,
    val clearGreen: Float,
    val clearBlue: Float,
) {
    LIGHT(
        displayName = "Light",
        clearRed = 0.953f,
        clearGreen = 0.961f,
        clearBlue = 0.973f,
    ),
    DARK(
        displayName = "Dark",
        clearRed = 0.078f,
        clearGreen = 0.094f,
        clearBlue = 0.122f,
    ),
    AMOLED_BLACK(
        displayName = "AMOLED Black",
        clearRed = 0.0f,
        clearGreen = 0.0f,
        clearBlue = 0.0f,
    ),
}
