package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val RajDevDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = ObsidianCanvas,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = SoftCyanTint,
    secondary = SaffronGold,
    onSecondary = ObsidianCanvas,
    secondaryContainer = DeepAmberContainer,
    onSecondaryContainer = SoftAmberTint,
    tertiary = SignalEmerald,
    onTertiary = ObsidianCanvas,
    tertiaryContainer = DeepEmeraldContainer,
    onTertiaryContainer = SignalEmerald,
    error = CoralPulse,
    onError = ObsidianCanvas,
    errorContainer = DeepCoralContainer,
    onErrorContainer = CrispWhite,
    background = ObsidianCanvas,
    onBackground = CrispWhite,
    surface = MidnightSlate,
    onSurface = CrispWhite,
    surfaceVariant = GraphiteSurface,
    onSurfaceVariant = MutedSilver,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = MidnightSlate,
    surfaceContainer = GraphiteSurface,
    surfaceContainerHigh = ElevatedSlate,
    surfaceContainerHighest = HairlineBorder,
    outline = HairlineBorder,
    outlineVariant = SubtleSlate,
)

private val RajDevLightColorScheme = lightColorScheme(
    primary = LightCyanPrimary,
    onPrimary = LightStudioSurface,
    primaryContainer = SoftCyanTint,
    onPrimaryContainer = LightInk,
    secondary = LightAmberSecondary,
    onSecondary = LightStudioSurface,
    secondaryContainer = SoftAmberTint,
    onSecondaryContainer = LightInk,
    tertiary = DeepEmeraldContainer,
    onTertiary = LightStudioSurface,
    error = CoralPulse,
    onError = LightStudioSurface,
    background = LightStudioCanvas,
    onBackground = LightInk,
    surface = LightStudioSurface,
    onSurface = LightInk,
    surfaceVariant = LightStudioVariant,
    onSurfaceVariant = LightMutedInk,
    outline = SubtleSlate,
)

val RajDevShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun RajDevTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) RajDevDarkColorScheme else RajDevLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = RajDevShapes,
        content = content
    )
}
