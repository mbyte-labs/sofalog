package ro.mbyte.sofalog.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The rate sheet: one title, the 1–10 picker, then Save, Remove rating and Cancel. It is the only
 * way a page sets a rating — the picker answers a touch, so it never sits in a scrolling page —
 * and nothing is written until Save or Remove rating: closing the sheet any other way leaves the
 * rating as it was.
 *
 * It opens on [initial]. Save is offered once a value is chosen that differs from it; Remove
 * rating is there only when [initial] is set, and gives [onSave] null. The parent owns the
 * write: [busy] holds the sheet while it runs and [error] is its failure, shown in place. A
 * parent that writes optimistically leaves both alone and closes the sheet in [onSave].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RateSheet(
    subject: String,
    initial: Int?,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean = false,
    error: String? = null,
) {
    // 0 stands for "none": a saved Int? would need its own saver.
    var chosen by rememberSaveable(subject) { mutableStateOf(initial ?: 0) }
    val rating = chosen.takeIf { it > 0 }
    ModalBottomSheet(
        // A write in flight finishes first: the sheet closes on its result, not under it.
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Rate", style = MaterialTheme.typography.titleLarge)
            Text(subject, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // The bar only chooses here: unsetting is Remove rating's, below.
            RatingBar(
                rating,
                onChange = { if (!busy && it != null) chosen = it },
                modifier = Modifier.padding(top = 4.dp),
                clearable = false,
            )
            Text(
                when (rating) {
                    null -> "What did you think? Tap or slide to rate"
                    initial -> "Your rating: $rating/10"
                    else -> "Save to rate it $rating/10"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { onSave(rating) },
                    enabled = !busy && rating != null && rating != initial,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text(if (busy) "Saving…" else "Save") }
                if (initial != null) {
                    OutlinedButton(
                        onClick = { onSave(null) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remove rating") }
                }
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Cancel") }
            }
        }
    }
}
