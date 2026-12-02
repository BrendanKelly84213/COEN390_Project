package com.example.frontend.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val AppLightColorScheme = lightColorScheme(
    primary = ForestGreen,
    onPrimary = Color.White,
    primaryContainer = lightGreen,
    onPrimaryContainer = Color(0xFF102A17),
    secondary = ForestGreenSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCECE0),
    onSecondaryContainer = Color(0xFF162B1B),
    tertiary = Color(0xFF3E6856),
    onTertiary = Color.White,
    background = sageGreen,
    onBackground = DarkInk,
    surface = Color.White,
    onSurface = DarkInk,
    surfaceVariant = SoftMintVariant,
    onSurfaceVariant = MutedInk,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF9FBF8),
    surfaceContainer = SoftMintSurface,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = SoftMintVariant,
    outline = Color(0xFF717D73),
    outlineVariant = Color(0xFFC5D0C7),
)

/**
 * Uses a consistent high-contrast light color scheme regardless of the device's
 * system dark-mode setting, matching [android.R.style.Theme_Material_Light_NoActionBar]
 * and the app's sage-green/white surfaces so text is always readable.
 */
@Composable
fun FrontendTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AppLightColorScheme,
        typography = Typography,
        content = content
    )
}
