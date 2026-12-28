package ro.mbyte.sofalog.ui.lists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ro.mbyte.sofalog.data.CustomListCard
import ro.mbyte.sofalog.data.MediaKind
import ro.mbyte.sofalog.data.VideoRepository
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.repository
import ro.mbyte.sofalog.ui.common.userMessage

/** What the sheet shows beyond the two live reads: the lists being written, and the last failure. */
data class AddToListExtras(val busy: Set<String> = emptySet(), val creating: Boolean = false, val error: String? = null)

/**
 * A title's places on the custom lists (D-048). The writes run in this model's scope, not the
 * sheet's: putting an untracked show on a list downloads the whole show first, and closing the
 * sheet must not cut that short.
 */
class AddToListViewModel(private val repo: VideoRepository, private val kind: MediaKind, private val tmdbId: Long) : ViewModel() {
    /** null while the first read is in flight. */
    val lists: StateFlow<List<CustomListCard>?> =
        repo.observeCustomLists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The wire ids of the lists the title is on. */
    val member: StateFlow<Set<String>> =
        repo.observeTitleLists(kind, tmdbId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val extras = MutableStateFlow(AddToListExtras())

    fun set(uid: String, on: Boolean) {
        if (uid in extras.value.busy) return
        extras.update { it.copy(busy = it.busy + uid, error = null) }
        viewModelScope.launch {
            val failure = attempt { repo.setOnCustomList(uid, kind, tmdbId, on) }.exceptionOrNull()
            extras.update { it.copy(busy = it.busy - uid, error = failure?.userMessage()) }
        }
    }

    /** Makes the list and puts the title on it: the "New list" entry is asked for from a title's page. */
    fun createAndAdd(draft: CustomListDraft) {
        if (extras.value.creating) return
        extras.update { it.copy(creating = true, error = null) }
        viewModelScope.launch {
            val failure = attempt {
                val uid = repo.createCustomList(draft.name, draft.description, draft.orderBy, draft.order)
                repo.setOnCustomList(uid, kind, tmdbId, true)
            }.exceptionOrNull()
            extras.update { it.copy(creating = false, error = failure?.userMessage()) }
        }
    }
}

/** How many lists the sheet shows before a search. */
private const val SHOWN_LISTS = 5

/**
 * The rows of the sheet, out of [lists] as the repository gives them (oldest first): the
 * [SHOWN_LISTS] newest, or — once [query] is not blank — every list whose name contains it.
 */
internal fun shownLists(lists: List<CustomListCard>, query: String): List<CustomListCard> {
    val newestFirst = lists.asReversed()
    val needle = query.trim()
    return if (needle.isEmpty()) newestFirst.take(SHOWN_LISTS) else newestFirst.filter { it.list.name.contains(needle, ignoreCase = true) }
}

/**
 * The "Add to list" sheet of a movie's or a show's page: the five newest custom lists, newest
 * first, with a check where the title is on one — a tap adds or removes — a search over all of
 * them by name, and a way to make a new one. [note] is what a first action on an untracked title
 * sets off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToListSheet(kind: MediaKind, tmdbId: Long, title: String, note: String?, onDismiss: () -> Unit) {
    val repo = repository()
    val vm: AddToListViewModel = viewModel(
        key = "lists:$kind:$tmdbId",
        factory = viewModelFactory { initializer { AddToListViewModel(repo, kind, tmdbId) } },
    )
    val lists by vm.lists.collectAsStateWithLifecycle()
    val member by vm.member.collectAsStateWithLifecycle()
    val extras by vm.extras.collectAsStateWithLifecycle()
    var creating by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    // Opened to its full height, with the two buttons outside the scrolling part: a half-open
    // sheet, or one long column, leaves them below the screen's edge.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Add to list", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                val current = lists
                when {
                    current == null -> Unit
                    current.isEmpty() -> Text(
                        "You have no lists of your own yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    else -> Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        val shown = shownLists(current, query)
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search your lists") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        )
                        if (shown.isEmpty()) {
                            Text(
                                "No list matches “${query.trim()}”.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                        shown.forEach { card ->
                            val uid = card.list.uid
                            val on = uid in member
                            val enabled = uid !in extras.busy
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = enabled, role = Role.Checkbox) { vm.set(uid, !on) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = on, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(end = 16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(card.list.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        breakdown(card.summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        if (query.isBlank() && current.size > SHOWN_LISTS) {
                            Text(
                                "Showing your $SHOWN_LISTS newest lists of ${current.size}. Search to find the others.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                note?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                extras.error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
            OutlinedButton(
                onClick = { creating = true },
                enabled = !extras.creating,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).height(52.dp),
            ) { Text("New list") }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Done") }
        }
    }

    if (creating) {
        CustomListEditor(
            editing = null,
            onSave = { draft ->
                creating = false
                vm.createAndAdd(draft)
            },
            onDismiss = { creating = false },
        )
    }
}
