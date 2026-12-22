package com.example.image_back.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class BackupStatusColors(
    val green: Color,
    val blue: Color,
    val neutral: Color,
)

/** Non-semantic decoration colours that follow the light / blue-hour theme. */
@Immutable
data class QingyunColors(
    val skyTop: Color,
    val skyBottom: Color,
    val glow: Color,
    val accent: Color,
    val accentDeep: Color,
    val accentSoft: Color,
    val navSurface: Color,
    val stardust: Color,
)

private val LightQingyun = QingyunColors(
    skyTop = SkyTop,
    skyBottom = SkyBottom,
    glow = Color(0xCCFFFFFF),
    accent = MoonGold,
    accentDeep = MoonGoldDeep,
    accentSoft = MoonGoldSoft,
    navSurface = Color(0xF7FBFDFF),
    stardust = Color.White,
)

private val DarkQingyun = QingyunColors(
    skyTop = Color(0xFF0C1726),
    skyBottom = Color(0xFF172638),
    glow = Color(0x1FADD0F7),
    accent = MoonGlow,
    accentDeep = Color(0xFFF0CE91),
    accentSoft = NightGoldSoft,
    navSurface = Color(0xF716273A),
    stardust = Color(0x80DCEBFF),
)

val LocalBackupStatusColors = staticCompositionLocalOf {
    BackupStatusColors(StatusGreenLight, StatusBlueLight, StatusNeutralLight)
}

val LocalQingyunColors = staticCompositionLocalOf { LightQingyun }

val LocalIsDarkTheme = staticCompositionLocalOf { false }

private val LightScheme = lightColorScheme(
    primary = MoonGoldDeep,
    onPrimary = Color.White,
    primaryContainer = MoonGoldSoft,
    onPrimaryContainer = Color(0xFF4C3212),
    secondary = CloudBlue,
    onSecondary = Color.White,
    secondaryContainer = CloudBlueSoft,
    onSecondaryContainer = Color(0xFF203C59),
    tertiary = Color(0xFF6B708F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE8E7F8),
    onTertiaryContainer = Color(0xFF2B2E4B),
    background = SkyBottom,
    onBackground = Ink,
    surface = CloudSurface,
    onSurface = Ink,
    surfaceVariant = CloudSurfaceVariant,
    onSurfaceVariant = InkMuted,
    outline = MistBlue,
    outlineVariant = SoftOutline,
    error = Color(0xFFB34E42),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4DF),
    onErrorContainer = Color(0xFF5A1A13),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFCFF),
    surfaceContainer = Color(0xFFF1F6FC),
    surfaceContainerHigh = Color(0xFFEAF1FA),
    surfaceContainerHighest = Color(0xFFE4EDF7),
)

private val DarkScheme = darkColorScheme(
    primary = MoonGlow,
    onPrimary = MoonGlowDeep,
    primaryContainer = NightGoldSoft,
    onPrimaryContainer = Color(0xFFFFE2B0),
    secondary = Color(0xFFA9C7E8),
    onSecondary = Color(0xFF102E48),
    secondaryContainer = NightBlueSoft,
    onSecondaryContainer = Color(0xFFCDE4FF),
    tertiary = Color(0xFFC3BAE0),
    onTertiary = Color(0xFF2D2744),
    tertiaryContainer = Color(0xFF453E5A),
    onTertiaryContainer = Color(0xFFE9E1FF),
    background = Night,
    onBackground = Mist,
    surface = NightSurface,
    onSurface = Mist,
    surfaceVariant = NightVariant,
    onSurfaceVariant = MistMuted,
    outline = NightOutline,
    outlineVariant = NightDivider,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainerLowest = Color(0xFF0B1420),
    surfaceContainerLow = Color(0xFF111E2D),
    surfaceContainer = Color(0xFF152536),
    surfaceContainerHigh = Color(0xFF1C2D41),
    surfaceContainerHighest = Color(0xFF24384E),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp),
)

@Composable
fun ImageBackTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val status = if (darkTheme) {
        BackupStatusColors(StatusGreenDark, StatusBlueDark, StatusNeutralDark)
    } else {
        BackupStatusColors(StatusGreenLight, StatusBlueLight, StatusNeutralLight)
    }
    CompositionLocalProvider(
        LocalBackupStatusColors provides status,
        LocalQingyunColors provides if (darkTheme) DarkQingyun else LightQingyun,
        LocalIsDarkTheme provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Typography,
            shapes = AppShapes,
            content = content,
        )
    }
}
