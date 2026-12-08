package io.github.roboflare.roboparty.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RoboPurple = Color(0xFF7C3AED)
val FlareOrange = Color(0xFFFF7A1A)

private val ColorScheme = darkColorScheme(
    primary = RoboPurple,
    secondary = FlareOrange,
    tertiary = FlareOrange,
    background = Color(0xFF12101A),
    surface = Color(0xFF1C1828),
    error = Color(0xFFFF5A5A),
)

@Composable
fun RoboPartyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ColorScheme,
        content = content,
    )
}
