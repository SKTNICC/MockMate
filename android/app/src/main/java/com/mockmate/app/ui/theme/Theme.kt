package com.mockmate.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal enum class AppearanceMode(val label: String) {
    System("跟随系统"),
    Light("浅色"),
    Dark("深色"),
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF2168B6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E5F8),
    onPrimaryContainer = Color(0xFF1C5391),
    secondary = Color(0xFF426A60),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE8E4),
    onSecondaryContainer = Color(0xFF355A51),
    tertiary = Color(0xFF795C35),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEEE6D9),
    onTertiaryContainer = Color(0xFF715634),
    error = Color(0xFF923E4A),
    errorContainer = Color(0xFFEFDEE1),
    onErrorContainer = Color(0xFF7E3540),
    background = Color(0xFFEBEFF3),
    onBackground = Color(0xFF34495A),
    surface = Color(0xFFEBEFF3),
    onSurface = Color(0xFF34495A),
    surfaceVariant = Color(0xFFE6EDF4),
    onSurfaceVariant = Color(0xFF4B6174),
    outline = Color(0xFF657C8E),
    outlineVariant = Color(0xFFC9D4DF),
    surfaceContainer = Color(0xFFEBEFF3),
    surfaceContainerHigh = Color(0xFFF0F4F8),
    surfaceContainerHighest = Color(0xFFE6EDF4),
    inverseSurface = Color(0xFF34495A),
    inverseOnSurface = Color(0xFFF3F7FB),
    inversePrimary = Color(0xFF8EC1FA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8EC1FA),
    onPrimary = Color(0xFF172B43),
    primaryContainer = Color(0xFF28486D),
    onPrimaryContainer = Color(0xFFC5E0FF),
    secondary = Color(0xFFA5C8BA),
    onSecondary = Color(0xFF203B32),
    secondaryContainer = Color(0xFF2D4640),
    onSecondaryContainer = Color(0xFFB9D8CB),
    tertiary = Color(0xFFD4BD97),
    onTertiary = Color(0xFF45361D),
    tertiaryContainer = Color(0xFF4B4234),
    onTertiaryContainer = Color(0xFFE9D3B2),
    error = Color(0xFFE3A7B0),
    onError = Color(0xFF512B33),
    errorContainer = Color(0xFF50313B),
    onErrorContainer = Color(0xFFF1C0C8),
    background = Color(0xFF26323F),
    onBackground = Color(0xFFE2EAF3),
    surface = Color(0xFF26323F),
    onSurface = Color(0xFFE2EAF3),
    surfaceVariant = Color(0xFF2D3B4B),
    onSurfaceVariant = Color(0xFFA6B7C9),
    outline = Color(0xFF9AAFC3),
    outlineVariant = Color(0xFF435363),
    surfaceContainer = Color(0xFF26323F),
    surfaceContainerHigh = Color(0xFF2D3B4B),
    surfaceContainerHighest = Color(0xFF364657),
    inverseSurface = Color(0xFFDCE7F2),
    inverseOnSurface = Color(0xFF26323F),
    inversePrimary = Color(0xFF2168B6),
)

@Immutable
internal data class PorcelainColors(
    val faceLight: Color,
    val faceDark: Color,
    val highlight: Color,
    val shadow: Color,
    val recess: Color,
    val actionLight: Color,
    val actionDark: Color,
    val actionRim: Color,
)

private val LightPorcelain = PorcelainColors(
    faceLight = Color(0xFFF6F9FB),
    faceDark = Color(0xFFE3EAF1),
    highlight = Color(0xFFFAFCFE),
    shadow = Color(0xFF889AAF),
    recess = Color(0xFFDEE6EF),
    actionLight = Color(0xFF2076CF),
    actionDark = Color(0xFF1F63AE),
    actionRim = Color(0xFF4A91E0),
)

private val DarkPorcelain = PorcelainColors(
    faceLight = Color(0xFF2D3C4B),
    faceDark = Color(0xFF222F3B),
    highlight = Color(0xFF45586B),
    shadow = Color(0xFF0E1822),
    recess = Color(0xFF192530),
    actionLight = Color(0xFF2B73C6),
    actionDark = Color(0xFF205CA5),
    actionRim = Color(0xFF4B92DF),
)

internal val LocalPorcelainColors = staticCompositionLocalOf { LightPorcelain }

private val DefaultTypography = Typography()
private val PorcelainTypography = Typography(
    headlineMedium = DefaultTypography.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.sp,
    ),
    titleLarge = DefaultTypography.titleLarge.copy(
        fontSize = 21.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Bold,
    ),
    titleMedium = DefaultTypography.titleMedium.copy(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleSmall = DefaultTypography.titleSmall.copy(fontSize = 16.sp, lineHeight = 23.sp),
    bodyLarge = DefaultTypography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 27.sp, letterSpacing = 0.sp),
    bodyMedium = DefaultTypography.bodyMedium.copy(fontSize = 16.sp, lineHeight = 25.sp, letterSpacing = 0.sp),
    bodySmall = DefaultTypography.bodySmall.copy(fontSize = 14.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    labelLarge = DefaultTypography.labelLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
    labelMedium = DefaultTypography.labelMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    labelSmall = DefaultTypography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
)

@Composable
fun MockMateTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPorcelainColors provides if (darkTheme) DarkPorcelain else LightPorcelain) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = PorcelainTypography,
            content = content,
        )
    }
}
