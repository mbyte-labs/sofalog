package ro.mbyte.sofalog.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80
)

/**
 * The app is dark-only: the system's light/dark setting is deliberately ignored. The dark variant of
 * the wallpaper's dynamic palette is used (every supported device, Android 12+, has one), unless
 * [dynamicColor] is off, which falls back to [DarkColorScheme].
 * The window theme (`Theme.Sofalog`) and the system-bar style in `MainActivity` are dark to match.
 */
@Composable
fun SofalogTheme(
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (dynamicColor) {
        dynamicDarkColorScheme(LocalContext.current)
    } else {
        DarkColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
