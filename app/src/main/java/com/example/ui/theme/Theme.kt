package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val StudioDarkColorScheme =
  darkColorScheme(
    primary = LedAmber,
    onPrimary = StudioBackground,
    primaryContainer = LedAmberDim,
    onPrimaryContainer = LedAmberGlow,
    secondary = StudioCyan,
    onSecondary = StudioBackground,
    secondaryContainer = StudioCyanDim,
    onSecondaryContainer = StudioCyan,
    tertiary = SignalEmerald,
    onTertiary = StudioBackground,
    tertiaryContainer = SignalEmeraldDim,
    onTertiaryContainer = SignalEmerald,
    error = BassCrimson,
    onError = TextPrimary,
    errorContainer = BassCrimsonDim,
    onErrorContainer = BassCrimson,
    background = StudioBackground,
    onBackground = TextPrimary,
    surface = StudioSurface,
    onSurface = TextPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = StudioBorder,
    outlineVariant = StudioSurfaceHighlight,
  )

private val StudioShapes =
  Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
  )

@Composable
fun KirovTransitTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = StudioDarkColorScheme,
    typography = Typography,
    shapes = StudioShapes,
    content = content,
  )
}
