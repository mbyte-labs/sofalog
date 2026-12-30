package ro.mbyte.sofalog.donate

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ro.mbyte.sofalog.ui.common.SurfaceCard
import ro.mbyte.sofalog.ui.details.parts.DetailIcons
import kotlin.math.PI
import kotlin.math.sin

/*
 * What the "Buy me a coffee" page is made of in both builds (SPEC D-049), so the two look the
 * same: the cup, the reason, a section, a row and the footer. What each build puts in the rows —
 * Google Play's options, or links to Ko-fi and GitHub Sponsors — is in `src/play` and `src/foss`.
 * No Google class here.
 */

const val APP_NAME = "Sofalog"

internal const val DONATE_TITLE = "Buy me a coffee"

private const val WHY =
    "$APP_NAME is free, has no ads and does not sell your data — and it will stay that way. " +
        "There's nothing to unlock here: everyone gets exactly the same app, whether they chip in " +
        "or not. If you enjoy using it and feel like buying me a coffee, this is where you can. " +
        "Thank you either way."

/** A 24×24 glyph from one path, drawn black and tinted by the caller, like `DetailIcons`. */
internal fun donateGlyph(name: String, path: String): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd)
        .build()

/** Material's "open in new": the row leaves the app. */
internal val OpenExternalIcon: ImageVector by lazy {
    donateGlyph("OpenExternal", "M19,19H5V5h7V3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2v-7h-2v7zM14,3v2h3.59l-9.83,9.83 1.41,1.41L19,6.41V10h2V3h-7z")
}

/** The top of the page: the steaming cup over the title, then the card that says why. */
@Composable
internal fun DonateIntro() {
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SteamingCup()
        Text(
            DONATE_TITLE,
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
    }
    SurfaceCard(Modifier.fillMaxWidth()) {
        Text(WHY, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * A hot cup: the app's coffee glyph in the accent, under three strands of steam that sway and
 * drift up. The wave's phase runs one whole turn per loop, so the loop has no seam.
 */
@Composable
private fun SteamingCup() {
    val accent = MaterialTheme.colorScheme.primary
    val steam = MaterialTheme.colorScheme.onSurfaceVariant
    val transition = rememberInfiniteTransition(label = "steam")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(2800, easing = LinearEasing)), label = "phase")
    Box(Modifier.size(width = 120.dp, height = 136.dp), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.fillMaxSize()) {
            // The steam's column: from just above the cup's rim to the top of the box.
            val bottom = size.height * 0.40f
            val amplitude = 5.dp.toPx()
            val fade = Brush.verticalGradient(
                0f to Color.Transparent,
                0.55f to steam.copy(alpha = 0.55f),
                1f to steam.copy(alpha = 0.10f),
                startY = 0f,
                endY = bottom,
            )
            // The cup's bowl sits left of the glyph's centre, its handle on the right.
            listOf(0.35f, 0.47f, 0.59f).forEachIndexed { strand, x ->
                val path = Path()
                val steps = 28
                for (step in 0..steps) {
                    val rise = step / steps.toFloat()
                    val sway = sin((rise * 1.4f - phase + strand * 0.37f) * 2f * PI.toFloat()) * amplitude * (0.3f + rise)
                    val point = Offset(size.width * x + sway, bottom * (1f - rise))
                    if (step == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                }
                drawPath(path, fade, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        Icon(DetailIcons.Coffee, contentDescription = null, modifier = Modifier.size(88.dp), tint = accent)
    }
}

/** An uppercase label over a section's card, and the small caption under it. */
@Composable
internal fun DonateSection(title: String, caption: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title.uppercase(),
            Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        content()
        caption?.let {
            Text(
                it,
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One card holding a section's rows, a divider between each two. */
@Composable
internal fun <T> DonateRowsCard(items: List<T>, row: @Composable (T) -> Unit) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 72.dp))
            row(item)
        }
    }
}

/**
 * One row of the page: a glyph in a tinted disc, a title over a subtitle, and whatever the build
 * puts on the right. [faded] dims a row that cannot be tapped right now. With [disc] off the glyph
 * stands alone, larger, in the same space — for a service's own logo.
 */
@Composable
internal fun DonateRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary,
    clickable: Boolean = true,
    faded: Boolean = false,
    disc: Boolean = true,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = clickable, role = Role.Button, onClick = onClick)
            .alpha(if (faded) 0.5f else 1f)
            .heightIn(min = 68.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (disc) {
            Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = tint)
            }
        } else {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp), tint = tint)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

/** The small centred line that closes the page, and anything the build adds under it. */
@Composable
internal fun DonateFooter(text: String, below: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        below()
    }
}
