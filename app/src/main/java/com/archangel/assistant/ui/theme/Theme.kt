package com.archangel.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The archangel palette: a night sky with gold light in it. Midnight blues for the
 * ground and surfaces, halo gold for anything the user should act on, ivory for text.
 *
 * One look, not a light/dark pair. The app is a single committed identity and is read
 * mostly in passing, often at night; a gold-on-midnight scheme reads well in both, and a
 * light variant would need its own gold that holds contrast on white, which this design
 * does not want.
 */
object Celestial {
    val Midnight = Color(0xFF0B1026)
    val Night = Color(0xFF141B38)
    val Dusk = Color(0xFF1E2750)
    val Gold = Color(0xFFE3C06A)
    val GoldDeep = Color(0xFF8A6E2A)
    val Sky = Color(0xFF9DB4E8)
    val Ivory = Color(0xFFF3EEDF)
    val Mist = Color(0xFFB4BBD3)
    val Ember = Color(0xFFF2898B)
}

private val CelestialColors = darkColorScheme(
    primary = Celestial.Gold,
    onPrimary = Color(0xFF1A1405),
    primaryContainer = Celestial.GoldDeep,
    onPrimaryContainer = Celestial.Ivory,
    secondary = Celestial.Sky,
    onSecondary = Celestial.Midnight,
    tertiary = Celestial.Sky,
    background = Celestial.Midnight,
    onBackground = Celestial.Ivory,
    surface = Celestial.Night,
    onSurface = Celestial.Ivory,
    surfaceVariant = Celestial.Dusk,
    onSurfaceVariant = Celestial.Mist,
    surfaceContainer = Celestial.Night,
    surfaceContainerHigh = Celestial.Dusk,
    outline = Color(0xFF3A4570),
    outlineVariant = Color(0xFF2A3360),
    error = Celestial.Ember,
)

@Composable
fun ArchangelTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CelestialColors, content = content)
}
