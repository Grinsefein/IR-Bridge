package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = IrOrange,
    onPrimary = Color(0xFF0E1114),
    primaryContainer = IrOrangeContainer,
    onPrimaryContainer = IrOnOrangeContainer,
    secondary = SignalTeal,
    onSecondary = Color(0xFF06201C),
    secondaryContainer = SignalTealContainer,
    onSecondaryContainer = SignalTealOnContainer,
    tertiary = SignalAmber,
    onTertiary = Color(0xFF201600),
    tertiaryContainer = SignalAmberContainer,
    onTertiaryContainer = Color(0xFFFFE5B0),
    background = DarkBg,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = SignalRed,
    onError = Color.White,
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFFD9440D),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE6DC),
    onPrimaryContainer = Color(0xFF4A1500),
    secondary = Color(0xFF007D6B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCBF7EE),
    onSecondaryContainer = Color(0xFF003830),
    tertiary = Color(0xFFAD6E00),
    onTertiary = Color.White,
    background = LightBg,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = Color(0xFFC81E1E),
    onError = Color.White,
)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun IrBridgeTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
