package ro.mbyte.sofalog.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/*
 * The corner scale. Every rounded corner in the app is one of these five, so Material's own
 * components (menus, chips, cards, dialogs, sheets) round the way the app's posters and cards do.
 * The web's radii (frontend/src/app.css --radius-*) are the same family, a step tighter because a
 * pointer needs less of a corner than a thumb.
 */

/** Badges, poster tabs, small thumbnails; Material's menus, snackbars and text fields. */
val CornerBadge = 6.dp

/** Posters and tiles; Material's chips. */
val CornerPoster = 8.dp

/** Cards. */
val CornerCard = 12.dp

/** The larger panels (a Stats card); Material's floating buttons. */
val CornerPanel = 16.dp

/** Dialogs and bottom sheets. */
val CornerDialog = 20.dp

/**
 * The scale as Material's five slots. Composables read it as `MaterialTheme.shapes`; a top-level
 * `val` cannot, and names this directly. A shape with only some corners rounded is built from the
 * `Corner*` sizes above.
 */
val SofalogShapes = Shapes(
    extraSmall = RoundedCornerShape(CornerBadge),
    small = RoundedCornerShape(CornerPoster),
    medium = RoundedCornerShape(CornerCard),
    large = RoundedCornerShape(CornerPanel),
    extraLarge = RoundedCornerShape(CornerDialog),
)
