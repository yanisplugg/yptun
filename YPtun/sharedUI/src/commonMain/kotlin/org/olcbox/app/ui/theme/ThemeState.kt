package org.olcbox.app.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * Global, user-customizable theme overrides. [AppTheme] reads these, so changing them
 * recomposes the whole UI. Values are loaded from prefs at startup and updated from settings.
 *
 * - [accent] = seed color; a full Material scheme is generated from it (null = default pink).
 * - [textColor] = override for primary text (onBackground/onSurface); null = scheme default.
 */
object ThemeState {
    /** Element/accent color (buttons, highlights). */
    var accent by mutableStateOf<Color?>(null)
    /** Primary text/font color. */
    var textColor by mutableStateOf<Color?>(null)
    /** Base theme background color. */
    var background by mutableStateOf<Color?>(null)

    /**
     * Whether the device (Material You) dynamic theme is on. Mirrors the persisted setting so
     * standalone activities (e.g. the QR scanner) render in the same theme as the main screen
     * instead of always defaulting to dynamic.
     */
    var dynamicEnabled by mutableStateOf(false)

    /**
     * White (light) theme. The app is dark by default and deliberately does NOT follow the system
     * light/dark setting, so this is an explicit user choice that wins everywhere: with a dark system
     * theme on, and with the dynamic (Material You) theme on, the UI still renders light.
     *
     * The background/text swatches below are all dark-canvas colors, so [AppTheme] ignores them while
     * this is on (the accent still applies) and the settings screen hides those two rows.
     */
    var lightMode by mutableStateOf(false)

    /**
     * Color-code ping latency: green (<150ms), yellow (<300ms), orange (>=300ms).
     * Off by default (uniform green).
     */
    var coloredPingByLatency by mutableStateOf(false)

    /**
     * Water/wave ripple animation on the connect button glow when active.
     * Off by default.
     */
    var animatedConnectGlow by mutableStateOf(false)

    /**
     * Seasonal New Year theme (auto-enabled 2026-12-26..2027-01-14 for American/European date
     * formats unless overridden in Appearance settings).
     */
    var newYearTheme by mutableStateOf(false)

    /** Theme (background) swatches; first = default (black). */
    val backgroundPresets: List<Color> = listOf(
        Color(0xFF000000), // black (default)
        Color(0xFF0B1020), // midnight blue
        Color(0xFF0E1410), // dark green
        Color(0xFF140E16), // dark purple
        Color(0xFF161214), // dark mauve
        Color(0xFF101214), // graphite
    )

    /** Curated accent swatches for the picker (ARGB). First = default (pink). */
    val accentPresets: List<Color> = listOf(
        Color(0xFF3B8EF7), // blue (default)
        Color(0xFF4DD0E1), // cyan
        Color(0xFF7CF2C0), // mint
        Color(0xFFB388FF), // lavender
        Color(0xFFF7AFCD), // pink
        Color(0xFFFF6FA5), // hot pink
        Color(0xFFFFD479), // amber
        Color(0xFFFF8A80), // coral
    )

    /** Curated text-color swatches. First = default (scheme onSurface). */
    val textPresets: List<Color?> = listOf(
        null,              // default
        Color(0xFFFFFFFF), // white
        Color(0xFFF3DEE6), // pink-white
        Color(0xFFFFD9E7), // light pink
        Color(0xFFB8C0CC), // muted
    )
}
