package ro.mbyte.sofalog.ui.common

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The fill of every card: the web's --surface, the same grey the Stats cards, the list cards and
 * the detail tiles wear. Material's own default is the lightest step of the surface ladder, which
 * on the app's dark page reads as a raised slab. A disabled card keeps the fill; its caller dims it.
 */
@Composable
fun surfaceCardColors(): CardColors {
    val fill = MaterialTheme.colorScheme.surfaceContainer
    return CardDefaults.cardColors(containerColor = fill, disabledContainerColor = fill)
}

/** Material's `Card` in the app's card colour. Use this, never a bare `Card`. */
@Composable
fun SurfaceCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier, colors = surfaceCardColors(), content = content)
}
