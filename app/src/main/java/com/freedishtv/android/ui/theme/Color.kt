package com.freedishtv.android.ui.theme

import androidx.compose.ui.graphics.Color

// Warm Obsidian Surfaces (matching DESIGN.md & tokens.css)
val BgCanvas = Color(0xFF0E0F11)
val BgSurface = Color(0xFF16171A)
val BgSurfaceElevated = Color(0xFF1D1F23)
val BgSurfaceHover = Color(0xFF24272C)
val BgSurfaceInset = Color(0xFF111215)
val BgOverlay = Color(0xDB0A0B0D) // rgba(10, 11, 13, 0.86)

// Quiet Hairlines & Controls
val BorderHairline = Color(0x14FFFFFF) // rgba(255, 255, 255, 0.08)
val BorderSubtle = Color(0x21FFFFFF)   // rgba(255, 255, 255, 0.13)
val BorderControl = Color(0x33FFFFFF)  // rgba(255, 255, 255, 0.20)
val BorderStrong = Color(0x57FFFFFF)   // rgba(255, 255, 255, 0.34)

// Warm Ivory & Stone Typography
val TextPrimary = Color(0xFFF2F0EB)
val TextSecondary = Color(0xFFA3A098)
val TextMuted = Color(0xFF7D7B74)

// Restrained Accents
val AccentPrimary = Color(0xFFF2F0EB)
val AccentPrimaryHover = Color(0xFFFFFFFF)
val AccentPrimaryInk = Color(0xFF111214)

val AccentLive = Color(0xFFE5484D)
val AccentLiveSoft = Color(0x29E5484D)   // rgba(229, 72, 77, 0.16)
val AccentLiveBorder = Color(0x66E5484D) // rgba(229, 72, 77, 0.40)

val AccentFreeDish = Color(0xFFD99B26)
val AccentFreeDishSoft = Color(0x24D99B26)

// Matte Logo Tile (for verified >= 16x16 logos)
val LogoMatteTile = Color(0xFFF4F3EF)

// Search match highlight wash
val SearchHighlightBg = Color(0x38D99B26)

// 6 Curated Monogram Tones (matching ChannelCard.tsx)
val MonogramTones = listOf(
    Color(0xFF2D3440),
    Color(0xFF352E2B),
    Color(0xFF273432),
    Color(0xFF332D3B),
    Color(0xFF2A3038),
    Color(0xFF383126),
)

fun monogramToneForId(id: String): Color {
    var sum = 0
    for (i in id.indices) {
        sum = (sum + id[i].code) % MonogramTones.size
    }
    return MonogramTones[sum]
}
