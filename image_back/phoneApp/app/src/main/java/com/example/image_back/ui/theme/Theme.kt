package com.example.image_back.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class BackupStatusColors(
    val green: Color,
    val blue: Color,
    val neutral: Color,
)

val LocalBackupStatusColors = staticCompositionLocalOf {
    BackupStatusColors(StatusGreenLight, StatusBlueLight, StatusNeutralLight)
}

val LocalIsDarkTheme = staticCompositionLocalOf { false }

private val LightScheme = lightColorScheme(
    primary = BrandTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E8E9),
    onPrimaryContainer = BrandTealDark,
    secondary = Clay,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3D9C8),
    onSecondaryContainer = Color(0xFF3D2113),
    tertiary = Color(0xFF5C6575),
    onTertiary = Color.White,
    background = Paper,
    onBackground = Ink,
    surface = WarmSurface,
    onSurface = Ink,
    surfaceVariant = WarmSurfaceVariant,
    onSurfaceVariant = InkMuted,
    outline = OutlineWarm,
    outlineVariant = SoftDivider,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    surfaceContainerLowest = Color(0xFFFFFDF8),
    surfaceContainerLow = Color(0xFFFCF8F0),
    surfaceContainer = Color(0xFFF5F0E6),
    surfaceContainerHigh = Color(0xFFEEE8DD),
    surfaceContainerHighest = Color(0xFFE7E1D5),
)

private val DarkScheme = darkColorScheme(
    primary = BrandMint,
    onPrimary = BrandMintDark,
    primaryContainer = Color(0xFF114C54),
    onPrimaryContainer = Color(0xFFB5E9EB),
    secondary = ClayLight,
    onSecondary = Color(0xFF4A2819),
    secondaryContainer = Color(0xFF653D2A),
    onSecondaryContainer = Color(0xFFFFD9C5),
    tertiary = Color(0xFFB9C5D8),
    onTertiary = Color(0xFF25313F),
    background = Night,
    onBackground = Mist,
    surface = NightSurface,
    onSurface = Mist,
    surfaceVariant = NightVariant,
    onSurfaceVariant = MistMuted,
    outline = OutlineNight,
    outlineVariant = Color(0xFF3A4A4E),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainerLowest = Color(0xFF0C1315),
    surfaceContainerLow = Color(0xFF141F21),
    surfaceContainer = Color(0xFF192629),
    surfaceContainerHigh = Color(0xFF243236),
    surfaceContainerHighest = Color(0xFF2D3C40),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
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
