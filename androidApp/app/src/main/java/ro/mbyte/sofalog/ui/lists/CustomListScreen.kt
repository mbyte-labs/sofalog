package ro.mbyte.sofalog.ui.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ro.mbyte.sofalog.data.MediaKind
import ro.mbyte.sofalog.data.VideoRepository
import ro.mbyte.sofalog.domain.CustomList
import ro.mbyte.sofalog.domain.LIST_ORDER_ADDED
import ro.mbyte.sofalog.domain.LIST_ORDER_CUSTOM
import ro.mbyte.sofalog.domain.ListEntry
import ro.mbyte.sofalog.domain.ListItemKind
import ro.mbyte.sofalog.domain.SyncTitle
import ro.mbyte.sofalog.domain.listOrderLabel
import ro.mbyte.sofalog.domain.orderCustomList
import ro.mbyte.sofalog.ui.common.CenteredLoading
import ro.mbyte.sofalog.ui.common.CenteredMessage
import ro.mbyte.sofalog.ui.common.ConfirmDialog
import ro.mbyte.sofalog.ui.common.Poster
import ro.mbyte.sofalog.ui.common.PosterShape
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.formatWatchDay
import ro.mbyte.sofalog.ui.common.repository
import ro.mbyte.sofalog.ui.common.userMessage
import ro.mbyte.sofalog.ui.details.parts.DetailIcons

/** Where a custom list's page stands. */
sealed interface CustomListState {
    data object Loading : CustomListState

    /** The list was deleted — here, or by the server's snapshot while the page was open. */
    data object Gone : CustomListState

    /** [items] are in the list's own stored order. */
    data class Shown(val list: CustomList, val items: List<ListEntry>) : CustomListState
}

class CustomListViewModel(private val repo: VideoRepository, private val uid: String) : ViewModel() {
    /** Live: a title added or removed anywhere, a rating that moves it, an edit or a pull re-emits. */
    val state: StateFlow<CustomListState> = repo.observeCustomList(uid).map { page ->
        if (page == null) CustomListState.Gone else CustomListState.Shown(page.list, orderCustomList(page.entries, page.list.orderBy, page.list.descending))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CustomListState.Loading)

    val message = MutableStateFlow<String?>(null)

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch { attempt { block() }.onFailure { e -> message.value = e.userMessage() } }
    }

    fun save(draft: CustomListDraft) = write { repo.updateCustomList(uid, draft.name, draft.description, draft.orderBy, draft.order) }

    /**
     * Deletes the list and only then calls [onDone] — the page leaves after the write, never beside
     * it: leaving clears this ViewModel, and a delete still waiting for the database would be
     * cancelled with it.
     */
    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            attempt { repo.deleteCustomList(uid) }.onSuccess { onDone() }.onFailure { e -> message.value = e.userMessage() }
        }
    }

    fun remove(entry: ListEntry) = write {
        repo.setOnCustomList(uid, if (entry.kind == ListItemKind.MOVIE) MediaKind.MOVIE else MediaKind.SHOW, entry.tmdbId, false)
    }

    /**
     * Moves the item at [index] of the shown order one place up or down and stores the whole new
     * order. Positions count upwards, so a list shown descending is sent the other way round.
     */
    fun move(index: Int, up: Boolean) {
        val shown = state.value as? CustomListState.Shown ?: return
        val other = if (up) index - 1 else index + 1
        if (index !in shown.items.indices || other !in shown.items.indices) return
        val next = shown.items.toMutableList().also { it[index] = shown.items[other]; it[other] = shown.items[index] }
        val ascending = if (shown.list.descending) next.reversed() else next
        write { repo.reorderCustomList(uid, ascending.map { SyncTitle(show = it.kind == ListItemKind.SHOW, tmdbId = it.tmdbId) }) }
    }
}

/**
 * One custom list's page (D-048): the built-in lists' grid of the same cards, under the list's
 * description and the order it is stored with. The menu edits the list, deletes it, and opens the
 * item editor — a plain column where a title is taken off the list and, when the order is
 * "custom", moved up or down.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomListScreen(
    uid: String,
    onMenu: () -> Unit,
    onOpenMovie: (tmdbId: Long) -> Unit,
    onOpenShow: (tmdbId: Long) -> Unit,
    onSearch: () -> Unit,
    onGone: () -> Unit,
) {
    val repo = repository()
    val vm: CustomListViewModel = viewModel(key = "custom-list:$uid", factory = viewModelFactory { initializer { CustomListViewModel(repo, uid) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    val shown = state as? CustomListState.Shown

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            vm.message.value = null
            snackbar.showSnackbar(it)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(shown?.list?.name ?: "List", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onMenu) { Icon(DetailIcons.Menu, "Menu") } },
                actions = {
                    if (shown != null && arranging) {
                        TextButton(onClick = { arranging = false }) { Text("Done") }
                    } else if (shown != null) {
                        IconButton(onClick = { menuOpen = true }) { Icon(DetailIcons.More, "List actions") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Edit list") }, onClick = { menuOpen = false; editing = true })
                            if (shown.items.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(if (shown.list.orderBy == LIST_ORDER_CUSTOM) "Reorder or remove titles" else "Remove titles") },
                                    onClick = { menuOpen = false; arranging = true },
                                )
                            }
                            DropdownMenuItem(text = { Text("Delete list") }, onClick = { menuOpen = false; deleting = true })
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                CustomListState.Loading -> CenteredLoading()
                CustomListState.Gone -> CenteredMessage("This list no longer exists.") {
                    TextButton(onClick = onGone) { Text("Back to Lists") }
                }
                is CustomListState.Shown -> when {
                    arranging && current.items.isNotEmpty() -> ArrangeItems(current, vm::move, vm::remove)
                    else -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        item(key = "about", span = { GridItemSpan(maxLineSpan) }) { ListHeader(current.list) }
                        if (current.items.isEmpty()) {
                            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "Nothing on this list yet. Add a movie or a show from its page.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = onSearch) { Text("Search") }
                                }
                            }
                        }
                        // Keyed by the pair: movie 5 and show 5 both exist.
                        items(current.items, key = { "${it.kind}:${it.localId}" }) { entry ->
                            ListCard(
                                entry,
                                subLine = if (current.list.orderBy == LIST_ORDER_ADDED) "Added ${formatWatchDay(entry.addedAt)}" else entry.date?.take(4),
                                onClick = { if (entry.kind == ListItemKind.MOVIE) onOpenMovie(entry.tmdbId) else onOpenShow(entry.tmdbId) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (editing && shown != null) {
        CustomListEditor(
            editing = shown.list,
            onSave = { draft ->
                editing = false
                vm.save(draft)
            },
            onDismiss = { editing = false },
        )
    }
    if (deleting && shown != null) {
        ConfirmDialog(
            title = "Delete this list?",
            text = "\"${shown.list.name}\" is deleted for good. The movies and shows on it stay in your library.",
            confirm = "Delete",
            onConfirm = {
                deleting = false
                vm.delete(onGone)
            },
            onDismiss = { deleting = false },
        )
    }
}

/** What the list is, above its titles: the description, when it has one, and the order it is sorted by. */
@Composable
private fun ListHeader(list: CustomList) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (list.description.isNotEmpty()) Text(list.description, style = MaterialTheme.typography.bodyMedium)
        Text(
            listOrderLabel(list.orderBy, list.order),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The item editor: the list's titles in its order, each with a remove button and — in a custom order — move up and down. */
@Composable
private fun ArrangeItems(shown: CustomListState.Shown, onMove: (index: Int, up: Boolean) -> Unit, onRemove: (ListEntry) -> Unit) {
    val custom = shown.list.orderBy == LIST_ORDER_CUSTOM
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        item(key = "about") {
            Text(
                if (custom) "Move a title up or down to arrange the list, or take it off." else "${listOrderLabel(shown.list.orderBy, shown.list.order)}. Titles can be reordered once the list's order is \"Custom\".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        itemsIndexed(shown.items, key = { _, it -> "${it.kind}:${it.localId}" }) { index, entry ->
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(40.dp).clip(PosterShape)) { Poster(entry.posterPath, entry.title, Modifier.fillMaxWidth()) }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(if (entry.kind == ListItemKind.MOVIE) "Movie" else "Show", entry.date?.take(4)).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (custom) {
                    IconButton(onClick = { onMove(index, true) }, enabled = index > 0) { Icon(DetailIcons.ArrowUp, "Move ${entry.title} up") }
                    IconButton(onClick = { onMove(index, false) }, enabled = index < shown.items.lastIndex) {
                        Icon(DetailIcons.ArrowDown, "Move ${entry.title} down")
                    }
                }
                IconButton(onClick = { onRemove(entry) }) { Icon(DetailIcons.Close, "Remove ${entry.title} from the list") }
            }
            HorizontalDivider()
        }
    }
}
