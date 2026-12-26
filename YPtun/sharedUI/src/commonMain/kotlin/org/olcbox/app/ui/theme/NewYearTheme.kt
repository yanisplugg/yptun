package org.olcbox.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Seasonal New Year theme helper.
 *
 * Automatically activates from 2026-12-26 through 2027-01-14 (inclusive) ONLY for users whose
 * system locale uses an American (`M/d/y`) or European (`d/M/y`, `d.M.y`) Gregorian date format.
 * The user can always override it with the Appearance toggle.
 */
expect object NewYearTheme {
    fun shouldAutoEnable(): Boolean
}

/** Applies the festive New Year winter palette (pine midnight / frost / crimson / gold). */
fun ColorScheme.withNewYearPalette(lightMode: Boolean): ColorScheme = if (lightMode) {
    copy(
        primary = Color(0xFFC6283B),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFDADF),
        onPrimaryContainer = Color(0xFF40000D),
        secondary = Color(0xFF1B7A57),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFB7F1D6),
        onSecondaryContainer = Color(0xFF002114),
        tertiary = Color(0xFFB88300),
        onTertiary = Color(0xFFFFFFFF),
        background = Color(0xFFF4F8FC),
        onBackground = Color(0xFF10202C),
        surface = Color(0xFFF4F8FC),
        onSurface = Color(0xFF10202C),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFEEF4F9),
        surfaceContainer = Color(0xFFE6EEF5),
        surfaceContainerHigh = Color(0xFFDFE8F1),
        surfaceContainerHighest = Color(0xFFD6E2ED),
    )
} else {
    copy(
        primary = Color(0xFFFF5A66),
        onPrimary = Color(0xFF2B0007),
        primaryContainer = Color(0xFF6B1624),
        onPrimaryContainer = Color(0xFFFFD9DE),
        secondary = Color(0xFF6FE3B5),
        onSecondary = Color(0xFF003824),
        secondaryContainer = Color(0xFF0F4D37),
        onSecondaryContainer = Color(0xFFB6F7DA),
        tertiary = Color(0xFFFFD166),
        onTertiary = Color(0xFF3A2B00),
        background = Color(0xFF07131A),
        onBackground = Color(0xFFEAF4F8),
        surface = Color(0xFF07131A),
        onSurface = Color(0xFFEAF4F8),
        surfaceContainerLowest = Color(0xFF050E14),
        surfaceContainerLow = Color(0xFF0B1A23),
        surfaceContainer = Color(0xFF10222E),
        surfaceContainerHigh = Color(0xFF152B39),
        surfaceContainerHighest = Color(0xFF1B3646),
    )
}
