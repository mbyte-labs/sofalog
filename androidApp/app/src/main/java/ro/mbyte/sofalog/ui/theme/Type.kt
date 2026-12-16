package ro.mbyte.sofalog.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * Text is Material 3's own scale on the system font — the web uses the system font too
 * (frontend/src/app.css `font-family: system-ui`), so neither client bundles a typeface. What
 * Material's scale has no slot for is below: the big numerals and the placeholder initials. A
 * screen takes one of these instead of setting a font size of its own.
 */
val Typography = Typography()

/*
 * Figures: a score, a rating, a count shown large. Tabular, so a number that changes does not
 * shift what sits beside it on a phone whose system font has proportional digits.
 */
private const val Tabular = "tnum"

/** The figure a control is about: the rating being picked. */
val FigureLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 36.sp, fontFeatureSettings = Tabular)

/** A score in a row of scores, or a mean beside its icon. */
val Figure = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, fontFeatureSettings = Tabular)

/** A count inside a tile ("+12"). */
val FigureSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, fontFeatureSettings = Tabular)

/*
 * Initials: what stands in for artwork that is missing, drawn translucent over the tile's own
 * gradient. The caller sets the colour.
 */

/** On a hero or a wide poster. */
val InitialsLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 44.sp)

/** On a grid poster. */
val Initials = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 32.sp)

/** On an episode still, where the text is a code ("S01E02") and runs longer. */
val InitialsSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp)
