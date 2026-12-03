package com.v2ray.ang.ui.mobile.compose

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.AppNotificationManager
import com.v2ray.ang.handler.MmkvManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// SaeidNG identity: deep-navy + falcon teal/cyan (from the app icon), replacing
// upstream's monochrome + orange scheme.
private val LightColor = lightColorScheme(
    primary = Color(0xFF0B7285), // Deep falcon teal
    onPrimary = Color(0xFFFFFFFF), // White
    primaryContainer = Color(0xFFD3F0EE), // Pale teal
    onPrimaryContainer = Color(0xFF04342E), // Dark teal
    secondary = Color(0xFF0277BD), // Sky cyan
    onSecondary = Color(0xFFFFFFFF), // White
    secondaryContainer = Color(0xFFD6EFFA), // Pale sky
    onSecondaryContainer = Color(0xFF06334A), // Dark sky
    tertiary = Color(0xFF009966), // Green
    onTertiary = Color(0xFFFFFFFF), // White
    tertiaryContainer = Color(0xFFA0F2D0), // Light Green
    onTertiaryContainer = Color(0xFF00201A), // Dark Teal
    error = Color(0xFFBA1A1A), // Red
    errorContainer = Color(0xFFFFDAD6), // Light Red
    onError = Color(0xFFFFFFFF), // White
    onErrorContainer = Color(0xFF410002), // Dark Red
    background = Color(0xFFFFFFFF), // White
    onBackground = Color(0xFF0E1B1E), // Near Black
    surface = Color(0xFFFFFFFF), // White
    onSurface = Color(0xFF0E1B1E), // Near Black
    surfaceVariant = Color(0xFFDCE9EA), // Pale aqua gray
    onSurfaceVariant = Color(0xFF3D4F54), // Dark aqua gray
    outline = Color(0xFF6E838A), // Medium aqua gray
    outlineVariant = Color(0xFFC2D2D6), // Light aqua gray
    inverseSurface = Color(0xFF0A1A26), // Icon navy
    inverseOnSurface = Color(0xFFEAF6F6), // Very light aqua
    inversePrimary = Color(0xFF5EEAD4), // Bright teal
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF0B7285), // Deep falcon teal
    surfaceContainerLowest = Color(0xFFFFFFFF), // White
    surfaceContainerLow = Color(0xFFF4F9F9), // Faint aqua
    surfaceContainer = Color(0xFFEDF4F4), // Faint aqua
    surfaceContainerHigh = Color(0xFFE4EDED), // Faint aqua
    surfaceContainerHighest = Color(0xFFD9E6E6), // Faint aqua
)

// SaeidNG dark identity: true AMOLED black with navy-tinted containers and the
// falcon's teal-to-cyan accents; made for an always-dark phone.
private val DarkColor = darkColorScheme(
    primary = Color(0xFF3AE2C6), // Falcon teal
    onPrimary = Color(0xFF00201A), // Near-black teal
    primaryContainer = Color(0xFF0B3B3A), // Deep teal
    onPrimaryContainer = Color(0xFFA7F3E7), // Pale teal
    secondary = Color(0xFF53C7F0), // Falcon sky cyan
    onSecondary = Color(0xFF062A3A), // Dark sky
    secondaryContainer = Color(0xFF0C3547), // Deep sky
    onSecondaryContainer = Color(0xFFC4E9FA), // Pale sky
    tertiary = Color(0xFF7FE0B2), // Mint
    onTertiary = Color(0xFF00382E), // Dark Teal
    tertiaryContainer = Color(0xFF005143), // Teal
    onTertiaryContainer = Color(0xFFA0F2D0), // Light Green
    error = Color(0xFFFFB4AB), // Light Red
    errorContainer = Color(0xFF93000A), // Dark Red
    onError = Color(0xFF690005), // Deep Red
    onErrorContainer = Color(0xFFFFDAD6), // Light Red
    background = Color(0xFF000000), // True black (AMOLED)
    onBackground = Color(0xFFE8F1F2), // Pale aqua white
    surface = Color(0xFF000000), // True black (AMOLED)
    onSurface = Color(0xFFE8F1F2), // Pale aqua white
    surfaceVariant = Color(0xFF1B2A33), // Navy gray
    onSurfaceVariant = Color(0xFFA9BCC2), // Muted aqua gray
    outline = Color(0xFF3D5561), // Aqua slate
    outlineVariant = Color(0xFF22333D), // Deep aqua slate
    inverseSurface = Color(0xFFE6F2F2), // Light aqua
    inverseOnSurface = Color(0xFF0A1216), // Near black
    inversePrimary = Color(0xFF00685A), // Deep teal
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF3AE2C6), // Falcon teal
    surfaceContainerLowest = Color(0xFF000000), // True black
    surfaceContainerLow = Color(0xFF050A0E), // Black navy
    surfaceContainer = Color(0xFF0A1219), // Black navy
    surfaceContainerHigh = Color(0xFF0E1A24), // Icon-navy tint
    surfaceContainerHighest = Color(0xFF14242F), // Icon-navy tint
)

// SaeidNG: the iOS theme style (ZedSecure-style), light variant. iOS system colours:
// grouped background #F2F2F7, system blue #007AFF, secondary #5856D6, green #34C759,
// separator #C7C7CC, secondary label #3C3C43. The grouped background, not white, is what
// makes a list of cards read as iOS.
private val IosLightColor = lightColorScheme(
    primary = Color(0xFF007AFF), // iOS system blue
    onPrimary = Color(0xFFFFFFFF), // White
    primaryContainer = Color(0xFFD6E8FF), // Pale iOS blue
    onPrimaryContainer = Color(0xFF001D35), // Dark blue
    secondary = Color(0xFF5856D6), // iOS system purple
    onSecondary = Color(0xFFFFFFFF), // White
    secondaryContainer = Color(0xFFE4E3F8), // Pale purple
    onSecondaryContainer = Color(0xFF1D1B4B), // Dark purple
    tertiary = Color(0xFF34C759), // iOS system green
    onTertiary = Color(0xFFFFFFFF), // White
    tertiaryContainer = Color(0xFFD1F2DC), // Light green
    onTertiaryContainer = Color(0xFF0A2E14), // Dark green
    error = Color(0xFFFF3B30), // iOS system red
    errorContainer = Color(0xFFFFDAD6), // Light red
    onError = Color(0xFFFFFFFF), // White
    onErrorContainer = Color(0xFF410002), // Dark red
    background = Color(0xFFF2F2F7), // iOS grouped background
    onBackground = Color(0xFF000000), // Black
    surface = Color(0xFFFFFFFF), // White
    onSurface = Color(0xFF000000), // Black
    surfaceVariant = Color(0xFFE5E5EA), // iOS separator grey
    onSurfaceVariant = Color(0xFF3C3C43), // iOS secondary label
    outline = Color(0xFFC7C7CC), // iOS separator
    outlineVariant = Color(0xFFE5E5EA), // Light separator
    inverseSurface = Color(0xFF1C1C1E), // iOS dark surface
    inverseOnSurface = Color(0xFFF2F2F7), // Grouped background
    inversePrimary = Color(0xFF0A84FF), // iOS dark-mode blue
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF007AFF), // iOS system blue
    surfaceContainerLowest = Color(0xFFFFFFFF), // White
    surfaceContainerLow = Color(0xFFF2F2F7), // Grouped background
    surfaceContainer = Color(0xFFEFEFF4), // Near grouped background
    surfaceContainerHigh = Color(0xFFE5E5EA), // Separator grey
    surfaceContainerHighest = Color(0xFFD1D1D6), // iOS grey
)

// SaeidNG: the iOS theme style, dark variant. iOS dark system colours: black background,
// #1C1C1E secondary system background, #2C2C2E tertiary, dark-mode blue #0A84FF,
// dark-mode purple #BF5AF2, dark-mode green #30D158, separator #38383A.
private val IosDarkColor = darkColorScheme(
    primary = Color(0xFF0A84FF), // iOS dark-mode blue
    onPrimary = Color(0xFFFFFFFF), // White
    primaryContainer = Color(0xFF003A6B), // Deep blue
    onPrimaryContainer = Color(0xFFD6E8FF), // Pale iOS blue
    secondary = Color(0xFFBF5AF2), // iOS dark-mode purple
    onSecondary = Color(0xFF2A0A3D), // Dark purple
    secondaryContainer = Color(0xFF3D2A4D), // Deep purple
    onSecondaryContainer = Color(0xFFE4E3F8), // Pale purple
    tertiary = Color(0xFF30D158), // iOS dark-mode green
    onTertiary = Color(0xFF003315), // Dark green
    tertiaryContainer = Color(0xFF0A4D22), // Deep green
    onTertiaryContainer = Color(0xFFD1F2DC), // Light green
    error = Color(0xFFFF453A), // iOS dark-mode red
    errorContainer = Color(0xFF93000A), // Dark red
    onError = Color(0xFF690005), // Deep red
    onErrorContainer = Color(0xFFFFDAD6), // Light red
    background = Color(0xFF000000), // Black
    onBackground = Color(0xFFFFFFFF), // White
    surface = Color(0xFF1C1C1E), // iOS secondary system background
    onSurface = Color(0xFFFFFFFF), // White
    surfaceVariant = Color(0xFF2C2C2E), // iOS tertiary system background
    onSurfaceVariant = Color(0xFFAEAEB2), // iOS secondary label, dark
    outline = Color(0xFF38383A), // iOS dark separator
    outlineVariant = Color(0xFF2C2C2E), // Tertiary background
    inverseSurface = Color(0xFFF2F2F7), // Grouped background
    inverseOnSurface = Color(0xFF1C1C1E), // Dark surface
    inversePrimary = Color(0xFF007AFF), // iOS system blue
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF0A84FF), // iOS dark-mode blue
    surfaceContainerLowest = Color(0xFF000000), // Black
    surfaceContainerLow = Color(0xFF1C1C1E), // Secondary system background
    surfaceContainer = Color(0xFF2C2C2E), // Tertiary system background
    surfaceContainerHigh = Color(0xFF3A3A3C), // iOS quaternary
    surfaceContainerHighest = Color(0xFF48484A), // iOS grey 2
)

// SaeidNG: the iOS theme style's shapes. iOS rounds its grouped cards and rows more
// generously than Material's defaults, so the style reads as iOS even where a screen
// keeps Material's layout.
private val IosShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

// Semantic Colors
val colorPing = Color(0xFF00C853) // Green
val colorPingRed = Color(0xFFFF5252) // Red
val colorConfigType = Color(0xFF38BDF8) // Falcon sky
val colorFabActive = Color(0xFF12C9A8) // Falcon teal
val colorFabInactiveLight = Color(0xFF9C9C9C) // Gray
val colorFabInactiveDark = Color(0xFF3A4A52) // Aqua slate
val dividerColorLight = Color(0xFFD9E6E6) // Pale aqua
val dividerColorDark = Color(0xFF22333D) // Deep aqua slate

object ThemeManager {
    private val _themeMode = MutableStateFlow(
        MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "2") ?: "2"
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    // SaeidNG: the theme style, orthogonal to the light/dark mode above: the style picks
    // the palette and shapes, the mode picks light or dark within it. The default stays
    // the SaeidNG teal identity; "iOS" is opt-in, see IosLightColor/IosDarkColor.
    private val _themeStyle = MutableStateFlow(
        ThemeStyle.fromString(MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_STYLE, ThemeStyle.SAEIDNG.value))
    )
    val themeStyle: StateFlow<ThemeStyle> = _themeStyle.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    )
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    fun setThemeMode(mode: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_UI_MODE_NIGHT, mode)
        _themeMode.value = mode
    }

    // SaeidNG: the theme style, see _themeStyle.
    fun setThemeStyle(style: ThemeStyle) {
        MmkvManager.encodeSettings(AppConfig.PREF_THEME_STYLE, style.value)
        _themeStyle.value = style
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_COLOR, enabled)
        _dynamicColorEnabled.value = enabled
    }

    fun refresh() {
        _themeMode.value =
            MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "2") ?: "2"
        _themeStyle.value =
            ThemeStyle.fromString(MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_STYLE, ThemeStyle.SAEIDNG.value))
        _dynamicColorEnabled.value =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    }
}

// SaeidNG: the theme style, see ThemeManager. An unknown stored value falls back to the
// SaeidNG identity, so a style added later cannot leave the app without a theme.
enum class ThemeStyle(val value: String) {
    SAEIDNG("saeidng"),
    IOS("ios");

    companion object {
        fun fromString(value: String?): ThemeStyle =
            entries.firstOrNull { it.value == value } ?: SAEIDNG
    }
}

@Composable
fun resolveDarkTheme(): Boolean {
    val mode by ThemeManager.themeMode.collectAsState()
    return when (mode) {
        "1" -> false
        "2" -> true
        else -> isSystemInDarkTheme()
    }
}

val LocalDarkTheme = compositionLocalOf { false }

@Composable
fun AppTheme(
    darkTheme: Boolean = resolveDarkTheme(),
    content: @Composable () -> Unit
) {
    val dynamicColor by ThemeManager.dynamicColorEnabled.collectAsState()
    val themeStyle by ThemeManager.themeStyle.collectAsState()
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        // SaeidNG: the theme style picks the palette; the light/dark mode picks within it.
        themeStyle == ThemeStyle.IOS -> if (darkTheme) IosDarkColor else IosLightColor
        darkTheme -> DarkColor
        else -> LightColor
    }
    // SaeidNG: the iOS style also rounds the shapes; the SaeidNG style keeps Material's defaults.
    val shapes = if (themeStyle == ThemeStyle.IOS) IosShapes else Shapes()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(
        LocalDarkTheme provides darkTheme,
        LocalAppNotification provides AppNotificationManager
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = shapes
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AppNotificationBridge()
                content()
            }
        }
    }
}
