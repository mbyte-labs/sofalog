package ro.mbyte.sofalog.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.mbyte.sofalog.R
import ro.mbyte.sofalog.data.RestoreSource
import ro.mbyte.sofalog.data.RestoreState
import ro.mbyte.sofalog.data.server.ServerRestoreStatus
import ro.mbyte.sofalog.data.server.ServerSyncStatus
import ro.mbyte.sofalog.data.tmdbaccount.TmdbLinkStatus
import ro.mbyte.sofalog.domain.ImportToTmdb
import ro.mbyte.sofalog.domain.RESTORE_DONE
import ro.mbyte.sofalog.domain.RESTORE_RUNNING
import ro.mbyte.sofalog.domain.RestoreJob
import ro.mbyte.sofalog.domain.RestoreSkip
import ro.mbyte.sofalog.domain.ServerRestoreKind
import ro.mbyte.sofalog.domain.SKIP_MOVIE_NOT_FOUND
import ro.mbyte.sofalog.domain.SKIP_SHOW_NOT_FOUND
import ro.mbyte.sofalog.domain.restorePercent
import ro.mbyte.sofalog.domain.restoreProgressLine
import ro.mbyte.sofalog.domain.skipKindLabel
import ro.mbyte.sofalog.domain.skipReasonExplanation
import ro.mbyte.sofalog.domain.skipReasonLabel
import ro.mbyte.sofalog.domain.skipTarget
import ro.mbyte.sofalog.ui.common.ActionCard
import ro.mbyte.sofalog.ui.common.AppLogo
import ro.mbyte.sofalog.ui.common.ConfirmDialog
import ro.mbyte.sofalog.ui.common.GitHubMark
import ro.mbyte.sofalog.ui.common.SurfaceCard
import ro.mbyte.sofalog.ui.common.formatInstant
import ro.mbyte.sofalog.ui.common.restoreRepository
import ro.mbyte.sofalog.ui.common.serverLink
import ro.mbyte.sofalog.ui.common.serverSync
import ro.mbyte.sofalog.ui.common.tmdbAccount
import ro.mbyte.sofalog.ui.details.DetailScaffold
import ro.mbyte.sofalog.ui.details.parts.DetailIcons

private const val TICKET_BOX_URL = "https://github.com/mbyte-labs/ticket-box"
private const val TRAKT_DATA_URL = "https://trakt.tv/settings/data"

/** Providers often mislabel a .json file, so the picker is not narrowed to one type. */
private val JSON_FILE_TYPES = arrayOf("application/json", "text/plain", "application/octet-stream")

/** A zip goes by several names too. */
private val ZIP_FILE_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/x-zip", "application/octet-stream")

/**
 * Backup & Restore: which backup to restore from, and the way to create one. The app's own backup
 * file (D-040) is what makes a phone that holds the only copy of a library safe to lose.
 */
@Composable
fun RestoreScreen(onMenu: () -> Unit, onTicketBox: () -> Unit, onSofalog: () -> Unit, onTrakt: () -> Unit, onBackup: () -> Unit) {
    val linked = serverLink().status.collectAsStateWithLifecycle().value.linked
    SettingsPage("Backup & Restore", onMenu) {
        SettingsSectionTitle("Create backup")
        SettingsNote(
            if (linked) {
                "Your sofalog server keeps your library. A backup file is a copy of what this phone holds."
            } else {
                "This device holds the only copy of your library. A backup file is how you keep another."
            },
        )
        ActionCard(
            DetailIcons.Box,
            "Create a backup",
            "Save everything you logged to a file on this device, or send it to another app or device.",
            onBackup,
        )

        SettingsSectionTitle("Restore backup")
        SettingsNote(
            "Bring your watch history, ratings, watchlist and favorites back from a file. Pick the app the " +
                "backup came from.",
        )
        // Each card wears its source app's own logo, bare, in the space the usual icon disc takes.
        ActionCard(
            "Sofalog restore",
            "A backup created by this app: watch history, ratings, watchlist, favorites, dropped shows and your copies.",
            onSofalog,
        ) {
            SofalogMark()
        }
        ActionCard(
            "Ticket Box restore",
            "A backup exported from the Ticket Box app: watch history, ratings, watchlist and favorites.",
            onTicketBox,
        ) {
            Mark(R.drawable.ticket_box, 46.dp)
        }
        // Trakt's own mark here, where the web chooser shows a plain archive glyph.
        ActionCard(
            "Trakt restore",
            "The zip file Trakt's own data export gives you: watch history, ratings, watchlist, favorites and " +
                "hidden shows. Shows the steps, then asks how to restore.",
            onTrakt,
        ) {
            Mark(R.drawable.trakt_logo, 36.dp)
        }
    }
}

/**
 * Another app's logo in its own colours, standing bare in the space ActionCard's icon disc takes,
 * so the cards' text still lines up. The size is per mark, and may be more than that space: each
 * drawable carries a different amount of empty room around its shape.
 */
@Composable
private fun Mark(@DrawableRes mark: Int, markSize: Dp, size: Dp = 40.dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Image(painterResource(mark), contentDescription = null, modifier = Modifier.requiredSize(markSize))
    }
}

/** The app's own logo in the same space, its tile the size of Trakt's so the two read as a pair. */
@Composable
private fun SofalogMark(size: Dp = 40.dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        AppLogo(size = size * 0.9f, corner = size * 0.22f)
    }
}

/**
 * Restoring a Ticket Box export (D-023): pick the file, see what it holds, confirm, watch it run,
 * read the report. The job belongs to the app, not to this page — leaving and coming back finds
 * it still running, or its report.
 */
@Composable
fun TicketBoxRestoreScreen(
    onMenu: () -> Unit,
    onAbout: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
) {
    val uri = LocalUriHandler.current
    RestoreFlow(
        source = RestoreSource.TICKET_BOX,
        title = "Restore a Ticket Box backup",
        chooseLabel = "Choose a Ticket Box export…",
        confirmText = { onServer, _ ->
            if (onServer) "Replace matching history on your server with this file?" else "Replace matching history with this file?"
        },
        onMenu = onMenu,
        onOpenMovie = onOpenMovie,
        onOpenShow = onOpenShow,
        onOpenSeason = onOpenSeason,
        intro = { onServer ->
            listOf(
                { TicketBoxStory() },
                {
                    ActionCard(
                        "Ticket Box on GitHub",
                        "The source code of the app this backup comes from.",
                        onClick = { uri.openUri(TICKET_BOX_URL) },
                    ) { GitHubMark() }
                },
                { ImportedCard() },
                { TmdbCard(onAbout, onServer) },
            )
        },
    )
}

/**
 * Restoring the app's own backup file (D-040). The file states each title's whole state, so a
 * title in it is replaced and every other title on the device is left alone.
 */
@Composable
fun SofalogRestoreScreen(
    onMenu: () -> Unit,
    onAbout: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
) {
    RestoreFlow(
        source = RestoreSource.SOFALOG,
        title = "Restore a sofalog backup",
        chooseLabel = "Choose a sofalog backup…",
        confirmText = { onServer, _ ->
            "Every movie and show in this file is replaced with the file's state. Everything else on " +
                (if (onServer) "your server stays." else "this device stays.")
        },
        onMenu = onMenu,
        onOpenMovie = onOpenMovie,
        onOpenShow = onOpenShow,
        onOpenSeason = onOpenSeason,
        intro = { onServer -> listOf({ BackupImportedCard(onServer) }, { TmdbCard(onAbout, onServer) }) },
    )
}

/**
 * Restoring a Trakt account from the zip its own export gives (D-045). The page states the steps
 * before anything is picked, and asks the one question the other two restores do not: whether only
 * the titles Trakt has are made to match it, or the whole library is replaced by the export.
 */
@Composable
fun TraktRestoreScreen(
    onMenu: () -> Unit,
    onAbout: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
) {
    val uri = LocalUriHandler.current
    RestoreFlow(
        source = RestoreSource.TRAKT,
        title = "Restore a Trakt account",
        chooseLabel = "Choose your Trakt export…",
        confirmText = { onServer, overwrite ->
            val where = if (onServer) "on your server" else "on this device"
            if (overwrite) {
                "Your whole library $where is deleted and rebuilt from this export. Anything Trakt does not " +
                    "have is gone. This cannot be undone."
            } else {
                "Every movie and show in this export is made to match Trakt. Everything else $where stays as it is."
            }
        },
        onMenu = onMenu,
        onOpenMovie = onOpenMovie,
        onOpenShow = onOpenShow,
        onOpenSeason = onOpenSeason,
        fileTypes = ZIP_FILE_TYPES,
        goLabel = "Restore",
        modes = true,
        intro = { onServer ->
            listOf(
                { TraktStory() },
                { TraktStepsCard(onServer) { uri.openUri(TRAKT_DATA_URL) } },
                { TraktImportedCard() },
                { TmdbCard(onAbout, onServer, noun = "export") },
            )
        },
    )
}

/**
 * The page every restore shares: pick the file, see what it holds, confirm, watch it run, read the
 * report. [intro] is what the page says before a job starts: one full-width grid item per entry,
 * a list rather than a grid scope so the file card's index below them is known.
 *
 * Linked to a server (D-040) the file is restored there, not here — the next snapshot would undo a
 * local restore: the picked bytes go to the server's importer, the page follows that job, and the
 * phone takes the result with the pull that follows it. [intro] and [confirmText] are told which.
 *
 * [modes] is the Trakt restore's question (D-045): a picked file is followed by the choice between
 * making its titles match and replacing the whole library, and [confirmText] is told the answer.
 */
@Composable
private fun RestoreFlow(
    source: RestoreSource,
    title: String,
    chooseLabel: String,
    confirmText: (onServer: Boolean, overwrite: Boolean) -> String,
    onMenu: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
    fileTypes: Array<String> = JSON_FILE_TYPES,
    goLabel: String = "Import",
    modes: Boolean = false,
    intro: (onServer: Boolean) -> List<@Composable () -> Unit>,
) {
    val restore = restoreRepository()
    val sync = serverSync()
    val link by serverLink().status.collectAsStateWithLifecycle()
    val syncStatus by sync.status.collectAsStateWithLifecycle(ServerSyncStatus())
    val onServerJob by sync.serverRestore.collectAsStateWithLifecycle()
    val onServer = link.linked
    val intro = intro(onServer)
    // A file picked on the other restore page is not this page's to import.
    LaunchedEffect(source) { restore.enter(source) }
    val state by restore.state.collectAsStateWithLifecycle()
    val tmdb by tmdbAccount().status.collectAsStateWithLifecycle(TmdbLinkStatus())
    var confirmImport by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    // The Trakt restore's answer. It goes back to the safe one whenever the page has no file.
    var replaceAll by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { restore.pick(it, source) } }
    val choose = { picker.launch(fileTypes) }
    // An export that names no title has nothing to replace a library with: that would only delete.
    val canReplace = (state as? RestoreState.Ready)?.let { it.movies + it.shows > 0 } ?: false
    val overwrite = modes && replaceAll && canReplace
    val running = (state as? RestoreState.Active)?.job?.state == RESTORE_RUNNING

    // The import pauses if the device sleeps, so the screen stays on while it runs.
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    // What a step adds is not where the page is looking: a picked file's card lands under the intro
    // (the first item after it), and a started import replaces the page from the top. Keyed on the
    // phase alone, so a progress update or the finished report never moves the page.
    val grid = rememberLazyGridState()
    val phase = when {
        onServer && onServerJob.active -> 2
        state is RestoreState.Active -> 2
        state is RestoreState.Ready -> 1
        else -> 0
    }
    LaunchedEffect(phase) {
        if (phase == 0) replaceAll = false
        when (phase) {
            // Linked, the "runs on your server" card sits above the intro.
            1 -> grid.animateScrollToItem(intro.size + if (onServer) 1 else 0)
            2 -> grid.scrollToItem(0)
        }
    }

    DetailScaffold(title, onMenu, null, {}) { modifier ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(340.dp),
            state = grid,
            modifier = modifier,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val s = state
            when {
                // A restore on the server is shown on both pages, as a job on the phone is: there is one at a time.
                onServer && onServerJob.active ->
                    serverJob(onServerJob, sync::dismissServerRestore, onOpenMovie, onOpenShow, onOpenSeason)
                s is RestoreState.Active ->
                    job(
                        s.job,
                        drops = s.source != RestoreSource.TICKET_BOX,
                        copies = s.source == RestoreSource.SOFALOG,
                        onStop = { confirmStop = true },
                        onAnother = restore::discard,
                        onOpenMovie = onOpenMovie,
                        onOpenShow = onOpenShow,
                        onOpenSeason = onOpenSeason,
                    )
                else -> {
                    if (onServer) wide { OnServerCard(syncStatus.awaitingFirstPull) }
                    intro.forEach { wide(it) }
                    when (s) {
                        is RestoreState.Ready -> {
                            wide {
                                SurfaceCard(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Fact("File", s.fileName)
                                        if (s.source == RestoreSource.TRAKT) {
                                            // The export has no date of its own; whose it is, and how many titles.
                                            Fact("Trakt account", s.account ?: "unknown")
                                            Fact("Movies", s.movies.toString())
                                            Fact("Shows", s.shows.toString())
                                        } else {
                                            Fact("Exported", s.exportedAt?.let(::formatInstant) ?: "unknown")
                                        }
                                        Fact("Watches", s.watches.toString())
                                        Fact("Ratings", s.ratings.toString())
                                        Fact("Watchlist", s.watchlist.toString())
                                        Fact("Favorites", s.favorites.toString())
                                        if (s.source != RestoreSource.TICKET_BOX) Fact("Dropped shows", s.dropped.toString())
                                        if (s.source == RestoreSource.SOFALOG) Fact("Copies", s.copies.toString())
                                        if (s.skipped > 0) {
                                            SettingsNote(
                                                "${s.skipped} ${if (s.skipped == 1) "entry" else "entries"} in this export cannot be " +
                                                    "imported. The report after the restore lists each one and why.",
                                                Modifier.padding(top = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (modes) {
                                wide { RestoreModeCard(overwrite, canReplace, onServer) { replaceAll = it } }
                            }
                            wide {
                                Button(onClick = { confirmImport = true }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(goLabel) }
                            }
                            wide {
                                OutlinedButton(
                                    onClick = {
                                        restore.discard()
                                        choose()
                                    },
                                    modifier = Modifier.fillMaxWidth().height(56.dp),
                                ) { Text("Pick a different file") }
                            }
                        }
                        else -> {
                            val reading = s is RestoreState.Reading
                            wide {
                                Button(onClick = choose, enabled = !reading, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                                    if (reading) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                            Text("Reading the file…")
                                        }
                                    } else {
                                        Text(chooseLabel)
                                    }
                                }
                            }
                            (s as? RestoreState.Idle)?.notice?.takeIf { it.isNotEmpty() }?.let { notice ->
                                wide { Text(notice, color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmImport) {
        // Asked only of a working, set-up link, and only for the kinds this file holds. The
        // choice is the import's own: a "keep in sync" switch that is off does not hide a kind.
        // Never while linked to a server: the device's TMDB link is inert then (D-040).
        val ready = state as? RestoreState.Ready
        val linked = tmdb.account?.setupDone == true && !tmdb.broken && !tmdb.serverLinked
        val offerRatings = linked && (ready?.ratings ?: 0) > 0
        val offerWatchlist = linked && (ready?.watchlist ?: 0) > 0
        val offerFavorites = linked && (ready?.favorites ?: 0) > 0
        // Scoped to the open dialog, so every import is asked afresh and starts unticked.
        var sendRatings by remember { mutableStateOf(false) }
        var sendWatchlist by remember { mutableStateOf(false) }
        var sendFavorites by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmImport = false },
            title = {
                Text(
                    when {
                        overwrite -> "Replace your whole library?"
                        modes -> "Restore this export?"
                        else -> "Import this file?"
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(confirmText(onServer, overwrite))
                    if (offerRatings || offerWatchlist || offerFavorites) {
                        Column {
                            Text("Also send to my TMDB account", fontWeight = FontWeight.Medium)
                            if (offerRatings) SendToTmdbRow("Ratings", sendRatings) { sendRatings = it }
                            if (offerWatchlist) SendToTmdbRow("Watchlist", sendWatchlist) { sendWatchlist = it }
                            if (offerFavorites) SendToTmdbRow("Favorites", sendFavorites) { sendFavorites = it }
                            Text(
                                "Adds or updates only. Nothing is removed on TMDB.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmImport = false
                        if (onServer) {
                            // The bytes as picked, so the server's importer reads what this page previewed.
                            restore.handOver()?.let { (from, file) -> sync.restoreOnServer(from.serverKind(), file, overwrite) }
                            return@TextButton
                        }
                        restore.start(
                            ImportToTmdb(
                                ratings = offerRatings && sendRatings,
                                watchlist = offerWatchlist && sendWatchlist,
                                favorites = offerFavorites && sendFavorites,
                            ),
                            overwrite = overwrite,
                        )
                    },
                    colors = if (overwrite) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                ) {
                    Text(
                        when {
                            overwrite -> "Delete and restore"
                            modes -> "Yes, restore"
                            else -> "Yes, import"
                        },
                    )
                }
            },
            dismissButton = { TextButton(onClick = { confirmImport = false }) { Text("Cancel") } },
        )
    }
    if (confirmStop) {
        ConfirmDialog(
            title = "Stop the import?",
            text = "What was imported so far stays. Running the same file again later completes it.",
            confirm = "Stop import",
            onConfirm = {
                confirmStop = false
                restore.stop()
            },
            onDismiss = { confirmStop = false },
        )
    }
}

/** One kind of the import's "also send to TMDB" choice. */
@Composable
private fun SendToTmdbRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 12.dp))
    }
}

/** The Trakt restore's one question: two answers, the destructive one painted as such once picked. */
@Composable
private fun RestoreModeCard(overwrite: Boolean, canReplace: Boolean, onServer: Boolean, onChange: (Boolean) -> Unit) {
    val where = if (onServer) "on your server" else "on this device"
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 12.dp).selectableGroup()) {
            Text(
                "What should happen to the rest of your library?",
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            RestoreModeRow(
                selected = !overwrite,
                title = "Only what is in Trakt",
                text = "Every movie and show in the export is made to match Trakt: its watches, ratings, watchlist " +
                    "and favorite. Everything else $where stays exactly as it is.",
                onClick = { onChange(false) },
            )
            RestoreModeRow(
                selected = overwrite,
                title = "Replace my whole library",
                text = "Your library $where is deleted first — watch history, ratings, watchlist, favorites, dropped " +
                    "shows and copies — and then rebuilt from the export. Anything Trakt does not have is gone.",
                onClick = { onChange(true) },
                enabled = canReplace,
                danger = true,
            )
            if (!canReplace) {
                SettingsNote(
                    "This export names no movie or show sofalog can import, so there is nothing to replace your library with.",
                    Modifier.padding(horizontal = 16.dp),
                )
            } else if (overwrite) {
                Text(
                    "This cannot be undone. Create a backup first, under Backup & Restore, if you may want your library back.",
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun RestoreModeRow(
    selected: Boolean,
    title: String,
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val error = MaterialTheme.colorScheme.error
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = if (danger) RadioButtonDefaults.colors(selectedColor = error) else RadioButtonDefaults.colors(),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium, color = if (danger && selected) error else Color.Unspecified)
            SettingsNote(text)
        }
    }
}

/** Where a Trakt export comes from, and that the file is all sofalog reads. */
@Composable
private fun TraktStory() {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(R.drawable.trakt_logo, 50.dp, size = 56.dp)
                Icon(DetailIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                SofalogMark(56.dp)
            }
            Text("From Trakt to Sofalog", style = MaterialTheme.typography.titleMedium)
            Text(
                "Trakt lets you download everything it holds about your account as one zip file. sofalog " +
                    "reads that file and rebuilds your watch history, ratings, watchlist and favorites from " +
                    "it. sofalog never connects to Trakt and never asks for your Trakt password — the file " +
                    "is all it reads.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The whole process, stated before the file is picked: what to do on Trakt, then what happens here. */
@Composable
private fun TraktStepsCard(onServer: Boolean, onOpenTrakt: () -> Unit) {
    val steps = listOf(
        "Open your data page on Trakt" to "Sign in on trakt.tv and go to Settings → Data.",
        "Export your data" to "Ask Trakt for an export and wait until it is ready.",
        "Download the zip file" to "Save it on this phone and keep it as it is — do not unzip it.",
        "Choose the file below" to "sofalog shows what it found in it. Nothing changes yet.",
        "Pick how to restore" to
            "Only the movies and shows that are in Trakt, or replace your whole library with the export.",
        "Start the restore" to
            if (onServer) {
                "Your server fetches each movie and show from TMDB, so a large account takes several minutes. " +
                    "You can leave sofalog meanwhile."
            } else {
                "Each movie and show is fetched from TMDB, so a large account takes several minutes. Keep " +
                    "sofalog open until it finishes."
            },
        "Read the report" to "It counts what was added and lists everything that was skipped, with the reason.",
    )
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("How to restore your Trakt account", style = MaterialTheme.typography.titleSmall)
            steps.forEachIndexed { index, (title, text) ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, fontWeight = FontWeight.Medium)
                        SettingsNote(text)
                    }
                }
            }
            TextButton(onClick = onOpenTrakt, modifier = Modifier.padding(start = 24.dp)) { Text("Open trakt.tv/settings/data") }
        }
    }
}

/** What a Trakt export brings and what it cannot, stated before the file is picked. */
@Composable
private fun TraktImportedCard() {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What gets imported", style = MaterialTheme.typography.titleSmall)
            SettingsNote(
                "Your watch history with every rewatch and its date, your ratings of movies, shows and " +
                    "episodes, your watchlist and your favorites. A show you hid from your progress on Trakt " +
                    "becomes a dropped show here, if you had started it.",
            )
            Text("What stays behind", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleSmall)
            SettingsNote(
                "Season ratings, seasons and episodes on the watchlist, your personal lists, comments, notes, " +
                    "your collection and playback progress — sofalog has no place for them. Entries Trakt holds " +
                    "without a TMDB id cannot be matched and are listed in the report.",
            )
            SettingsNote("Your copies are not in the export: they are kept, unless you replace your whole library.")
        }
    }
}

/** Where the file comes from: the author's first app, and the one that took its place. */
@Composable
private fun TicketBoxStory() {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(R.drawable.ticket_box, 64.dp, size = 56.dp)
                Icon(DetailIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                SofalogMark(56.dp)
            }
            Text("From Ticket Box to Sofalog", style = MaterialTheme.typography.titleMedium)
            Text(
                "Ticket Box was where this started: the first app I built to keep track of what I watch. " +
                    "I have since moved on to Sofalog, and this is the app I work on now. If you used " +
                    "Ticket Box, you do not have to start over — export a backup there and bring your " +
                    "watch history, ratings, watchlist and favorites with you.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** What an import does to the library, stated before the file is picked. */
@Composable
private fun ImportedCard() {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What gets imported", style = MaterialTheme.typography.titleSmall)
            SettingsNote(
                "Watch history, ratings, watchlist and favorites from the file are imported into " +
                    "your library. For every movie or show that has watches in the file, your " +
                    "existing sofalog watches for it are replaced by the file's. Ratings, watchlist " +
                    "entries and favorites are added or updated. Nothing else is touched.",
            )
        }
    }
}

/** What restoring the app's own backup does to the library, stated before the file is picked. */
@Composable
private fun BackupImportedCard(onServer: Boolean) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What gets restored", style = MaterialTheme.typography.titleSmall)
            SettingsNote(
                "Watch history, ratings, watchlist, favorites, dropped shows and your copies. For every " +
                    "movie or show in the file, what ${if (onServer) "your server" else "this device"} holds for it is replaced by what the file " +
                    "says — including removing what the file does not have. Movies and shows that are not " +
                    "in the file are not touched, so restoring the same file twice changes nothing.",
            )
            SettingsNote("Your settings and your TMDB account link are not part of a backup.")
        }
    }
}

/**
 * What TMDB is asked for during a restore. It explains the use and shows the logo; the attribution
 * notice itself lives on About alone, which the button leads to.
 */
@Composable
private fun TmdbCard(onAbout: () -> Unit, onServer: Boolean, noun: String = "backup") {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // TMDB's official square logo, the form meant for small sizes: never tinted.
                Image(
                    painterResource(R.drawable.tmdb_logo_square),
                    contentDescription = "TMDB",
                    modifier = Modifier.padding(top = 2.dp).width(40.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Titles come from TMDB", style = MaterialTheme.typography.titleSmall)
                    SettingsNote(
                        if (onServer) {
                            "The $noun names movies and shows by their TMDB id and holds nothing else about " +
                                "them. For each one not yet in your library, your server asks The Movie " +
                                "Database for its details, and this phone fetches what it lacks when it " +
                                "takes the result — so a large file takes a while. Your watch history is " +
                                "never sent to TMDB."
                        } else {
                            "The $noun names movies and shows by their TMDB id and holds nothing else about " +
                                "them. For each one not yet in your library, this device asks The Movie " +
                                "Database for its details, seasons, episodes and artwork, and stores them " +
                                "here — so a large file takes a while. Your watch history is never sent to TMDB."
                        },
                    )
                }
            }
            TextButton(onClick = onAbout, modifier = Modifier.padding(start = 44.dp)) { Text("About TMDB and your data") }
        }
    }
}

/**
 * Linked, where the restore runs: on the server, the copy of record (D-040). Until the link's first
 * choice is made, nothing can be restored there yet.
 */
@Composable
private fun OnServerCard(awaitingFirstPull: Boolean) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Restored on your server", style = MaterialTheme.typography.titleSmall)
            SettingsNote(
                "This phone is linked to your sofalog server, which keeps your library. The file is sent " +
                    "there and restored by the server; this phone takes the result when it finishes. The " +
                    "server sends to the TMDB account linked there, as it does for every change.",
            )
            if (awaitingFirstPull) {
                Text(
                    "Choose first what happens to this phone's library, under Settings → Server.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** A restore sent to the server: being sent, running there, its report, or why it failed. */
private fun LazyGridScope.serverJob(
    status: ServerRestoreStatus,
    onDone: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
) {
    val job = status.job
    if (job != null) {
        job(
            job,
            drops = status.kind != ServerRestoreKind.TICKET_BOX,
            copies = status.kind == ServerRestoreKind.SOFALOG,
            onStop = null,
            onAnother = onDone,
            onOpenMovie = onOpenMovie,
            onOpenShow = onOpenShow,
            onOpenSeason = onOpenSeason,
            runningNote = "It runs on your server, so you can leave sofalog. This phone takes the result when you next open it.",
        )
        status.error?.let { error -> wide { Text(error, color = MaterialTheme.colorScheme.error) } }
        return
    }
    if (status.busy) {
        wide {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Sending the file to your server…", style = MaterialTheme.typography.titleMedium)
            }
        }
        return
    }
    wide {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Sent, the server may still be running it: only the answer is missing.
            val heading = if (status.sent) "Restore not finished" else "Restore not started"
            Text(heading, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
            status.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    wide { Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Back") } }
}

private fun RestoreSource.serverKind(): ServerRestoreKind = when (this) {
    RestoreSource.TICKET_BOX -> ServerRestoreKind.TICKET_BOX
    RestoreSource.SOFALOG -> ServerRestoreKind.SOFALOG
    RestoreSource.TRAKT -> ServerRestoreKind.TRAKT
}

private fun LazyGridScope.wide(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(2f))
    }
}

private fun LazyGridScope.job(
    job: RestoreJob,
    /** Whether the file can carry dropped shows, and owned copies: the report shows only what it can. */
    drops: Boolean,
    copies: Boolean,
    /** Null for a job on the server, which the app cannot stop. */
    onStop: (() -> Unit)?,
    onAnother: () -> Unit,
    onOpenMovie: (Long) -> Unit,
    onOpenShow: (Long) -> Unit,
    onOpenSeason: (Long, Int) -> Unit,
    runningNote: String = "Keep sofalog open until the import finishes.",
) {
    val running = job.state == RESTORE_RUNNING
    val r = job.report
    if (running) {
        wide {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(restoreProgressLine(job.progress), style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(
                    progress = { restorePercent(job.progress) / 100f },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                SettingsNote("${job.progress.groupsDone} of ${job.progress.groupsTotal} movies and shows · ${restorePercent(job.progress)}%")
                SettingsNote(runningNote)
            }
        }
    } else {
        wide {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (job.state == RESTORE_DONE) {
                    Text("Import finished", style = MaterialTheme.typography.titleLarge)
                } else {
                    Text("Import failed", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
                    job.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                job.finishedAt?.let { SettingsNote("Finished ${formatInstant(it)}") }
            }
        }
    }
    // A Ticket Box file carries neither; a Trakt export the drops and no copies.
    val own = listOfNotNull(
        ("Shows marked dropped" to r.showsDropped).takeIf { drops },
        ("Copies added" to r.copiesInserted).takeIf { copies },
        // Custom lists (D-048): only a backup carries them, and only one that has any says so.
        ("Custom lists restored" to r.listsUpserted).takeIf { r.listsUpserted > 0 },
        ("Titles put on custom lists" to r.listItemsInserted).takeIf { r.listItemsInserted > 0 },
    )
    val counters = listOf(
        "Watches added" to r.historyInserted,
        "Ratings set" to r.ratingsUpserted,
        "Watchlist entries added" to r.watchlistInserted,
        "Favorites added" to r.favoritesInserted,
    ) + own + listOf(
        "Movies added to the library (of ${r.moviesTotal} in the file)" to r.moviesMaterialised,
        "Shows added to the library (of ${r.showsTotal} in the file)" to r.showsMaterialised,
        "Existing watches replaced" to r.historyReplaced,
        "Skipped" to r.skippedTotal,
    )
    items(counters, key = { "counter:${it.first}" }) { (label, value) -> Counter(label, value, Modifier.fillMaxWidth()) }
    if (running) {
        if (onStop != null) {
            wide { OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Stop import") } }
        }
        return
    }
    wide { Text("Skipped", style = MaterialTheme.typography.titleMedium) }
    if (r.skippedTotal == 0) wide { SettingsNote("Nothing was skipped.") }
    items(r.skipped.size) { index ->
        SkipCard(r.skipped[index], onOpenMovie, onOpenShow, onOpenSeason)
    }
    if (r.skippedTotal > r.skipped.size) wide { SettingsNote("and ${r.skippedTotal - r.skipped.size} more") }
    wide { Button(onClick = onAnother, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Import another file") } }
}

/** One skipped entry. Tapping it opens the page of the movie, show or season it belongs to. */
@Composable
private fun SkipCard(skip: RestoreSkip, onOpenMovie: (Long) -> Unit, onOpenShow: (Long) -> Unit, onOpenSeason: (Long, Int) -> Unit) {
    val showId = skip.showTmdbId ?: skip.tmdbId.takeIf { skip.type == "show" }
    val open: (() -> Unit)? = when {
        skip.reason == SKIP_MOVIE_NOT_FOUND || skip.reason == SKIP_SHOW_NOT_FOUND -> null
        skip.type == "movie" -> skip.tmdbId?.let { { onOpenMovie(it) } }
        showId != null && skip.season != null -> ({ onOpenSeason(showId, skip.season) })
        showId != null -> ({ onOpenShow(showId) })
        else -> null
    }
    SurfaceCard(Modifier.fillMaxWidth().heightIn(min = 56.dp).then(if (open != null) Modifier.clickable(onClick = open) else Modifier)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(skipKindLabel(skip.kind), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(skipTarget(skip), style = MaterialTheme.typography.titleSmall)
            Text(skipReasonLabel(skip.reason), fontWeight = FontWeight.SemiBold)
            skipReasonExplanation(skip)?.let { SettingsNote(it) }
        }
    }
}
