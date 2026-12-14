package com.nascomic.app

import androidx.compose.ui.graphics.Color
import kotlin.math.abs

val DarkBg = Color(0xFF0B0B0F)
val CardBg = Color(0xFF151621)
val ElevatedBg = Color(0xFF1E2030)
val BiliPink = Color(0xFFFB7299)
val FavGold = Color(0xFFFFB020)
val DangerRed = Color(0xFFFF4D5A)
val TagCyan = Color(0xFF38BDF8)
val SuccessGreen = Color(0xFF34D399)
val TextPrimary = Color(0xFFF3F4F6)
val TextSecondary = Color(0xFF9CA3AF)
val TextMuted = Color(0xFF6B7280)
val DividerColor = Color(0xFF262838)

val LibraryBadgePalette = listOf(
    Color(0xFF8B5CF6),
    Color(0xFF0EA5E9),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF6366F1)
)

fun libraryBadgeColor(libraryId: String): Color {
    if (libraryId.isBlank()) return TextMuted
    val idx = abs(libraryId.lowercase().hashCode()) % LibraryBadgePalette.size
    return LibraryBadgePalette[idx]
}
