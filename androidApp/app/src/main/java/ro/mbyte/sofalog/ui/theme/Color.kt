package ro.mbyte.sofalog.ui.theme

import androidx.compose.ui.graphics.Color

/*
 * The palette, mirrored from the web app's design tokens in frontend/src/app.css (`:root`). The two
 * clients share one look, so a change to a token there changes the matching value here. Theme.kt
 * maps these onto Material 3's colour roles; the app never takes its colours from the wallpaper.
 */

/**
 * The page behind everything (also the window background in res/values/colors.xml). The one token
 * that is NOT the web's value: --bg is #1F1E1D, and the app goes darker in the same warm grey, to
 * sit where a native dark app's page does and to let the --surface cards stand off it on a phone.
 */
val Bg = Color(0xFF151413)

/** --surface: cards, sheets, the navigation bar. */
val SurfaceColor = Color(0xFF262624)

/** --border: dividers and quiet outlines. */
val Border = Color(0xFF3B3A37)

/** --text and --text-dim. */
val TextColor = Color(0xFFE8E6E3)
val TextDim = Color(0xFFA5A199)

/** --accent, its lightened text variant --accent-soft and its darker --accent-strong. */
val Accent = Color(0xFF0EA5E9)
val AccentSoft = Color(0xFF7DD0F5)
val AccentStrong = Color(0xFF0284C7)

/** --err. */
val Err = Color(0xFFE07A7A)

/** --cta and --cta-strong: the watchlist colour and the web's dialog/settings primary button. */
val Cta = Color(0xFF7C5CFF)
val CtaStrong = Color(0xFF6B4CE6)

/*
 * Up Next poster tabs. Every tab carries the same white text. The Airs amber is a shade deeper
 * than a pure yellow so the white stays legible on it; both finales share one red.
 */
val AirsBadge = Color(0xFFD9A21B)
val FinaleBadge = Color(0xFFC0413F)
val SeasonPremiereBadge = Color(0xFF3A9A5B)
val OnBadge = Color.White

/** The user's own rating on a history poster — the web card's pill colour. */
val UserRatingBadge = Color(0xFFE8435A)

/** The watched item colour — the web's --accent. Backs the top bar's white ✓ on a watched title. */
val WatchedItemColor = Accent

/**
 * A show started but not finished: its watched tab in yellow — the Airs amber, deep enough for the
 * white glyph.
 */
val StartedItemColor = AirsBadge

/** The top bar's watchlist mark — the web's --cta. */
val WatchlistItemColor = Cta

/**
 * The quiet badge background: a search poster's kind label, score and dropped tab, and the top
 * bar's dropped mark. Dropped is deliberately neutral — a state, not an alarm.
 */
val NeutralBadge = Color.Black.copy(alpha = 0.6f)

/** A Stats difference that went up, and one that went down — the web's --ok and --err. */
val StatUp = Color(0xFF6FD08C)
val StatDown = Color(0xFFE07A7A)
