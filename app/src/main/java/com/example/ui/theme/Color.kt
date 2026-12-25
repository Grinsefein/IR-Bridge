package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Hardware-Dark Palette (Braun / Teenage Engineering / Flipper Zero inspiriert)
val IrOrange = Color(0xFFFF5A1F)
val IrOrangeSoft = Color(0xFFFF8254)
val IrOrangeContainer = Color(0xFF3A1C12)
val IrOnOrangeContainer = Color(0xFFFFD8C9)

val SignalTeal = Color(0xFF00D1B2)
val SignalTealContainer = Color(0xFF0B2F2B)
val SignalTealOnContainer = Color(0xFF9DF6E7)

val SignalAmber = Color(0xFFFFB020)
val SignalAmberContainer = Color(0xFF33260C)

val SignalBlue = Color(0xFF3B82F6)
val SignalGreen = Color(0xFF22C55E)
val SignalRed = Color(0xFFEF4444)
val SignalViolet = Color(0xFFA855F7)

val DarkBg = Color(0xFF0E1114)
val DarkSurface = Color(0xFF151A20)
val DarkSurfaceVariant = Color(0xFF1E252E)
val DarkOutline = Color(0xFF2A3340)
val DarkOutlineVariant = Color(0xFF212934)
val DarkOnSurface = Color(0xFFF1F5F9)
val DarkOnSurfaceVariant = Color(0xFF94A3B8)

val LightBg = Color(0xFFF4F6F8)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFE9EEF3)
val LightOutline = Color(0xFFCBD5E1)
val LightOutlineVariant = Color(0xFFE2E8F0)
val LightOnSurface = Color(0xFF0F172A)
val LightOnSurfaceVariant = Color(0xFF475569)

fun accentColorForTag(tag: String, fallback: Color): Color = when (tag.lowercase()) {
    "blue" -> SignalBlue
    "green" -> SignalGreen
    "red" -> SignalRed
    "amber" -> SignalAmber
    "teal" -> SignalTeal
    "violet" -> SignalViolet
    "orange" -> IrOrange
    else -> fallback
}
