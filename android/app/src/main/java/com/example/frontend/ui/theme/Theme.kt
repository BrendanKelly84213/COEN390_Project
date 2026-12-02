package com.example.frontend.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

object ThemePreferenceStore {
    private const val PREFS_NAME = "monitor_theme_prefs"
    private const val KEY_THEME_MODE = "theme_mode"

    var themeMode by mutableStateOf(ThemeMode.SYSTEM)
        private set

    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        themeMode = ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.SYSTEM
    }

    fun update(context: Context, mode: ThemeMode) {
        themeMode = mode
        loaded = true
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
    }
}

@Immutable
data class AppExtraColors(
    val isDark: Boolean,
    val brandBar: Color,
    val brandBarIndicator: Color,
    val actionButton: Color,
    val dashboardBackground: Color,
    val terrariumCardBackground: Color,
    val selectedCardBackground: Color,
    val disabledSurface: Color,
    val disabledContent: Color,
    val statusOnBg: Color,
    val statusOnText: Color,
    val statusOffBg: Color,
    val statusOffText: Color,
    val warningContainer: Color,
    val warningTitle: Color,
    val warningBody: Color,
)

private val LightExtraColors = AppExtraColors(
    isDark = false,
    brandBar = ForestGreen,
    brandBarIndicator = Color(0xFF477653),
    actionButton = ForestGreen,
    dashboardBackground = lightGreen,
    terrariumCardBackground = sageGreen,
    selectedCardBackground = Color(0xFFE7F0E8),
    disabledSurface = Color(0xFFD1D1D1),
    disabledContent = Color(0xFF757575),
    statusOnBg = Color(0xFFE6F4EA),
    statusOnText = Color(0xFF1E7E34),
    statusOffBg = Color(0xFFECEFF1),
    statusOffText = Color(0xFF546E7A),
    warningContainer = Color(0xFFFFF8E1),
    warningTitle = Color(0xFF7A5600),
    warningBody = Color(0xFF5D4600),
)

private val DarkExtraColors = AppExtraColors(
    isDark = true,
    brandBar = Color(0xFF1A3321),
    brandBarIndicator = Color(0xFF2D5237),
    actionButton = Color(0xFF2E6B3E),
    dashboardBackground = Color(0xFF0E1410),
    terrariumCardBackground = Color(0xFF1B261E),
    selectedCardBackground = Color(0xFF233A29),
    disabledSurface = Color(0xFF2A312C),
    disabledContent = Color(0xFF818D84),
    statusOnBg = Color(0xFF1C3D24),
    statusOnText = Color(0xFF81C784),
    statusOffBg = Color(0xFF263035),
    statusOffText = Color(0xFFA7BBC4),
    warningContainer = Color(0xFF3A2E14),
    warningTitle = Color(0xFFFFD57A),
    warningBody = Color(0xFFEED39A),
)

val LocalAppColors = staticCompositionLocalOf { LightExtraColors }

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

private val AppDarkColorScheme = darkColorScheme(
    primary = DarkSagePrimary,
    onPrimary = Color(0xFF0D2612),
    primaryContainer = Color(0xFF1E3A25),
    onPrimaryContainer = Color(0xFFD6F0D9),
    secondary = DarkSageSecondary,
    onSecondary = Color(0xFF122918),
    secondaryContainer = Color(0xFF243A2A),
    onSecondaryContainer = Color(0xFFD5E9D9),
    tertiary = Color(0xFF86C5B0),
    onTertiary = Color(0xFF0E2820),
    background = DarkBackground,
    onBackground = DarkInkLight,
    surface = DarkSurface,
    onSurface = DarkInkLight,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkMutedInk,
    surfaceContainerLowest = Color(0xFF121814),
    surfaceContainerLow = Color(0xFF18201B),
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = Color(0xFF253129),
    surfaceContainerHighest = Color(0xFF2D3A31),
    outline = Color(0xFF7C8C80),
    outlineVariant = Color(0xFF344238),
    error = Color(0xFFF28B82),
    onError = Color(0xFF4A1210),
)

@Composable
fun isAppInDarkTheme(mode: ThemeMode = ThemePreferenceStore.themeMode): Boolean {
    return when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}

@Composable
fun FrontendTheme(
    darkTheme: Boolean = isAppInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) AppDarkColorScheme else AppLightColorScheme
    val extraColors = if (darkTheme) DarkExtraColors else LightExtraColors

    CompositionLocalProvider(LocalAppColors provides extraColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}
