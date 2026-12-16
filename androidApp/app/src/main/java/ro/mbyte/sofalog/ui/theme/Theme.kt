package ro.mbyte.sofalog.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/*
 * The container shades are the web's tint tokens (--accent-tint-strong, and the same 24 % rule for
 * --cta and --err) composited over --surface, because a Material role must be opaque. The surface
 * ladder climbs from the app's own darker page (Color.kt `Bg`) through --surface in the same warm
 * grey.
 */
private val AccentContainer = Color(0xFF204453)
private val CtaContainer = Color(0xFF3B3359)
private val CtaSoft = Color(0xFFBBABFF)
private val ErrContainer = Color(0xFF533A39)

private val SofalogColorScheme = darkColorScheme(
    primary = Accent,
    // Dark on the accent: white on #0EA5E9 is under 3:1, the page colour is over 6:1.
    onPrimary = Bg,
    primaryContainer = AccentContainer,
    onPrimaryContainer = AccentSoft,
    inversePrimary = AccentStrong,
    secondary = AccentSoft,
    onSecondary = Bg,
    secondaryContainer = AccentContainer,
    onSecondaryContainer = AccentSoft,
    tertiary = Cta,
    onTertiary = Color.White,
    tertiaryContainer = CtaContainer,
    onTertiaryContainer = CtaSoft,
    error = Err,
    onError = Bg,
    errorContainer = ErrContainer,
    onErrorContainer = TextColor,
    background = Bg,
    onBackground = TextColor,
    surface = Bg,
    onSurface = TextColor,
    surfaceVariant = Color(0xFF302F2D),
    onSurfaceVariant = TextDim,
    // Elevated surfaces keep the warm grey instead of being tinted with the accent.
    surfaceTint = Bg,
    inverseSurface = TextColor,
    inverseOnSurface = Bg,
    outline = Color(0xFF5F5C57),
    outlineVariant = Border,
    scrim = Color.Black,
    surfaceBright = Border,
    surfaceDim = Bg,
    surfaceContainerLowest = Color(0xFF100F0E),
    surfaceContainerLow = Color(0xFF1C1B1A),
    surfaceContainer = SurfaceColor,
    surfaceContainerHigh = Color(0xFF2E2D2B),
    surfaceContainerHighest = Color(0xFF353432),
)

/**
 * The app is dark-only, with one fixed palette that matches the web app (Color.kt mirrors
 * frontend/src/app.css): the system's light/dark setting and the wallpaper's dynamic colours are
 * deliberately ignored, so every phone, with or without Material You, looks the same.
 * The window theme (`Theme.Sofalog`) and the system-bar style in `MainActivity` are dark to match.
 */
@Composable
fun SofalogTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SofalogColorScheme,
        typography = Typography,
        shapes = SofalogShapes,
        content = content
    )
}
