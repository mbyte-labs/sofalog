package ro.mbyte.sofalog.ui.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ro.mbyte.sofalog.domain.CustomList
import ro.mbyte.sofalog.domain.LIST_ASC
import ro.mbyte.sofalog.domain.LIST_DESC
import ro.mbyte.sofalog.domain.LIST_DESCRIPTION_MAX
import ro.mbyte.sofalog.domain.LIST_NAME_MAX
import ro.mbyte.sofalog.domain.LIST_ORDER_ADDED
import ro.mbyte.sofalog.domain.LIST_ORDER_CUSTOM
import ro.mbyte.sofalog.domain.LIST_ORDER_RATING
import ro.mbyte.sofalog.domain.LIST_ORDER_TITLE
import ro.mbyte.sofalog.domain.cleanListDescription
import ro.mbyte.sofalog.domain.cleanListName
import ro.mbyte.sofalog.ui.common.SegmentedChoice

/** What the editor hands back: a custom list's four stated fields (D-048), already trimmed. */
data class CustomListDraft(val name: String, val description: String, val orderBy: String, val order: String)

/**
 * Creating a custom list, or changing one ([editing]): its name, an optional description, and the
 * one order the list is stored with — by title, by the user's own rating, by date added or by
 * hand, ascending or descending. Save stays off until the name and the description are allowed.
 */
@Composable
fun CustomListEditor(editing: CustomList?, onSave: (CustomListDraft) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    var description by rememberSaveable { mutableStateOf(editing?.description.orEmpty()) }
    var orderBy by rememberSaveable { mutableStateOf(editing?.orderBy ?: LIST_ORDER_ADDED) }
    var order by rememberSaveable { mutableStateOf(editing?.order ?: LIST_DESC) }
    val cleanName = cleanListName(name)
    val cleanDescription = cleanListDescription(description)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "New list" else "Edit list") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    isError = name.isNotBlank() && cleanName == null,
                    supportingText = if (name.isNotBlank() && cleanName == null) {
                        { Text("At most $LIST_NAME_MAX characters") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    minLines = 2,
                    maxLines = 5,
                    isError = cleanDescription == null,
                    supportingText = if (cleanDescription == null) {
                        { Text("At most $LIST_DESCRIPTION_MAX characters") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Order", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(
                    listOf(LIST_ORDER_TITLE to "Title", LIST_ORDER_RATING to "Rating", LIST_ORDER_ADDED to "Added", LIST_ORDER_CUSTOM to "Custom"),
                    orderBy,
                ) { orderBy = it }
                SegmentedChoice(listOf(LIST_ASC to "Ascending", LIST_DESC to "Descending"), order) { order = it }
                Text(
                    when (orderBy) {
                        LIST_ORDER_RATING -> "By your own rating; titles you have not rated come last."
                        LIST_ORDER_CUSTOM -> "You arrange the titles yourself from the list's page; a new one goes last."
                        LIST_ORDER_TITLE -> "Alphabetical by title."
                        else -> "By the date each title was added to the list."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = cleanName != null && cleanDescription != null,
                onClick = { onSave(CustomListDraft(cleanName!!, cleanDescription!!, orderBy, order)) },
            ) { Text(if (editing == null) "Create" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
