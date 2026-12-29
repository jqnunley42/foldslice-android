package com.foldslice.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.foldslice.app.data.AppThemeMode
import com.foldslice.viewport3d.ViewportThemeMode

private val AmoledSurfaceLowest = Color(0xFF000000)
private val AmoledSurfaceLow = Color(0xFF060606)
private val AmoledSurfaceContainer = Color(0xFF0B0B0B)
private val AmoledSurfaceHigh = Color(0xFF141414)
private val AmoledSurfaceHighest = Color(0xFF1E1E1E)
private val AmoledOutlineVariant = Color(0xFF2B2B2B)

private const val RGB_HEX_LENGTH = 6
private const val HEX_BASE = 16
private const val OPAQUE_ALPHA = 0xFF000000L
private val DefaultFilamentGreen = Color(0xFF00AE42)

/**
 * Feature-type toolpath colors kept synchronized with `ToolpathBufferBuilder` in `:viewport-3d`.
 */
object ToolpathColors {
    val OuterWall = Color(0xFFFF7043)
    val InnerWall = Color(0xFFFFCA28)
    val TopBottomSkin = Color(0xFFEF5350)
    val SparseInfill = Color(0xFFAB47BC)
    val Support = Color(0xFF26A69A)
    val SkirtBrim = Color(0xFF29B6F6)
    val PrimeTower = Color(0xFFFFA726)
    val Travel = Color(0xFF4DD0E1)
}

val LocalViewportThemeMode = staticCompositionLocalOf { ViewportThemeMode.DARK }

fun AppThemeMode.toViewportThemeMode(isSystemDark: Boolean): ViewportThemeMode = when (this) {
    AppThemeMode.SYSTEM -> if (isSystemDark) ViewportThemeMode.DARK else ViewportThemeMode.LIGHT
    AppThemeMode.LIGHT -> ViewportThemeMode.LIGHT
    AppThemeMode.DARK -> ViewportThemeMode.DARK
    AppThemeMode.AMOLED_PURE_BLACK -> ViewportThemeMode.AMOLED_BLACK
}

fun parseHexColor(hex: String, fallback: Color = DefaultFilamentGreen): Color {
    val cleaned = hex.trim().removePrefix("#")
    if (cleaned.length != RGB_HEX_LENGTH || !cleaned.all(::isAsciiHexDigit)) {
        return fallback
    }
    val parsed = cleaned.toLongOrNull(HEX_BASE) ?: return fallback
    return Color((OPAQUE_ALPHA or parsed).toInt())
}

private fun isAsciiHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

private fun ColorScheme.withAmoledBlackSurfaces(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceBright = AmoledSurfaceHigh,
    surfaceContainerLowest = AmoledSurfaceLowest,
    surfaceContainerLow = AmoledSurfaceLow,
    surfaceContainer = AmoledSurfaceContainer,
    surfaceContainerHigh = AmoledSurfaceHigh,
    surfaceContainerHighest = AmoledSurfaceHighest,
    surfaceVariant = AmoledSurfaceHigh,
    outlineVariant = AmoledOutlineVariant,
)

private val FoldSliceTypography =
    Typography().let { base ->
        base.copy(
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }

@Composable
fun FoldSliceTheme(themeMode: AppThemeMode, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val colorScheme =
        when (themeMode) {
            AppThemeMode.SYSTEM -> if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            AppThemeMode.LIGHT -> dynamicLightColorScheme(context)
            AppThemeMode.DARK -> dynamicDarkColorScheme(context)
            AppThemeMode.AMOLED_PURE_BLACK -> dynamicDarkColorScheme(context).withAmoledBlackSurfaces()
        }
    val viewportMode = themeMode.toViewportThemeMode(isSystemDark = systemDark)

    CompositionLocalProvider(LocalViewportThemeMode provides viewportMode) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FoldSliceTypography,
            content = content,
        )
    }
}
