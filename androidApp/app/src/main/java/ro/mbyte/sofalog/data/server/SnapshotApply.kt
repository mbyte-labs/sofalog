package ro.mbyte.sofalog.data.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import ro.mbyte.sofalog.data.CopyKind
import ro.mbyte.sofalog.data.RestoreResolved
import ro.mbyte.sofalog.data.RestoreWrites
import ro.mbyte.sofalog.data.tmdb.TmdbException
import ro.mbyte.sofalog.domain.BackupMembership
import ro.mbyte.sofalog.domain.BackupMovie
import ro.mbyte.sofalog.domain.BackupShow
import ro.mbyte.sofalog.domain.ImportToTmdb
import ro.mbyte.sofalog.domain.ProviderBreaker
import ro.mbyte.sofalog.domain.RESTORE_SKIP_CAP
import ro.mbyte.sofalog.domain.RESTORE_TITLE
import ro.mbyte.sofalog.domain.RestoreSkip
import ro.mbyte.sofalog.domain.SKIP_MISSING_TMDB_ID
import ro.mbyte.sofalog.domain.SKIP_MOVIE_NOT_FOUND
import ro.mbyte.sofalog.domain.SKIP_SHOW_NOT_FOUND
import ro.mbyte.sofalog.domain.ShowGroup
import ro.mbyte.sofalog.domain.SofalogBackup
import ro.mbyte.sofalog.domain.SyncCommand
import ro.mbyte.sofalog.domain.SyncSnapshot
import ro.mbyte.sofalog.domain.SyncTitle
import ro.mbyte.sofalog.domain.foldLists
import ro.mbyte.sofalog.domain.foldMovie
import ro.mbyte.sofalog.domain.sameLists
import ro.mbyte.sofalog.domain.snapshotLists
import ro.mbyte.sofalog.domain.foldShow
import ro.mbyte.sofalog.domain.sameMovieState
import ro.mbyte.sofalog.domain.sameShowState
import ro.mbyte.sofalog.domain.snapshotMovieGroup
import ro.mbyte.sofalog.domain.snapshotShowGroup
import kotlin.coroutines.coroutineContext

/** What applying a snapshot needs from the library, beyond the restore's own writes. */
interface SnapshotWrites : RestoreWrites {
    /** The device's user state, in the snapshot's shape, read in one transaction. */
    suspend fun localLibrary(): SofalogBackup

    /** The seasons [group] names an entry of that the device does not hold for the show [showId]. */
    suspend fun unresolvedSeasons(showId: Long, group: ShowGroup): Set<Int>

    /** Re-fetches a held show and the given seasons, closed or not. Throws [TmdbException]. */
    suspend fun refreshShowSeasons(tmdbId: Long, seasons: Set<Int>)

    /** Runs [block] in one database transaction; the restore writes inside it join it. */
    suspend fun <T> inTransaction(block: suspend () -> T): T
}

/** The commands the device still holds on top of a snapshot: those queued, and those the server acknowledged after the snapshot was fetched. */
interface PendingCommands {
    /** Every command, oldest first: what the comparison reads, and what the custom lists are folded from. */
    suspend fun all(): List<SyncCommand>

    /**
     * One title's commands, oldest first, with every custom-list command that names no title
     * among them in queue order (`SyncCommand.concerns`): a list's reorder or deletion reaches
     * each title on it. Called inside the title's transaction, so nothing slips between it and
     * the write.
     */
    suspend fun forTitle(title: SyncTitle): List<SyncCommand>

    /** The apply has written [title] (or found it already matching): a command acknowledged from now on needs nothing more. */
    fun written(title: SyncTitle)
}

/** Shown only while some title has to be fetched from TMDB — a title already on the device costs no call. */
data class SnapshotProgress(val toFetch: Int, val fetched: Int = 0, val current: String? = null)

data class SnapshotOutcome(
    /** Every title was applied or skipped for good, so the revision may be recorded. */
    val complete: Boolean,
    /** Titles whose user state was written; a title that already matched is not counted. */
    val written: Int,
    /** Entries skipped for good: TMDB no longer lists the title or episode, or the entry is unreadable. */
    val skipped: List<RestoreSkip>,
    /** Why the run stopped early; null when it reached its end. */
    val error: String? = null,
    /**
     * Every title now holds exactly its snapshot group: no pending command changed one. A command
     * folded on top may be one the server already holds (its answer was lost) — a watch would then
     * be counted twice — so an inexact apply must not record the revision: the next pull fetches
     * in full and rewrites the title from the server's truth.
     */
    val exact: Boolean = true,
)

/**
 * Applies one snapshot (SPEC D-040): the backup restore's run, with every group exact and one
 * difference — **a title the snapshot does not name loses its user state**, since the snapshot is
 * the whole truth. Each title's target is the snapshot's group with the device's pending commands
 * folded on top. A title that already matches opens no transaction and makes no call; one that
 * does not is materialised outside any transaction (one retry, the breaker) and written in one of
 * its own, inside which the commands are read again — so a write made meanwhile is never lost.
 *
 * The custom lists (D-048) come first: the device's become exactly the snapshot's top-level
 * `lists` with the queued list commands folded on top, in one transaction; each title's places on
 * them are then part of its group. A snapshot with no `lists` key is a server that predates them:
 * the device's lists and every title's places on them are left exactly as they are.
 *
 * Nothing here sends a command or mirrors to TMDB. The outcome is incomplete when an outage left
 * a title unwritten, and inexact when a pending command changed a title's target: either way the
 * caller does not record the revision, and the next pull converges.
 */
internal suspend fun applySnapshot(
    snapshot: SyncSnapshot,
    writes: SnapshotWrites,
    pending: PendingCommands,
    copyKinds: Set<String> = CopyKind.entries.map { it.value }.toSet(),
    progress: (SnapshotProgress?) -> Unit = {},
): SnapshotOutcome {
    val skipped = mutableListOf<RestoreSkip>()
    fun skip(more: List<RestoreSkip>) {
        if (skipped.size < RESTORE_SKIP_CAP) skipped += more.take(RESTORE_SKIP_CAP - skipped.size)
    }

    val snapMovies = sortedMapOf<Long, BackupMovie>()
    for (m in snapshot.movies) {
        val id = m.tmdbId
        if (id == null || id < 1) skip(listOf(RestoreSkip(RESTORE_TITLE, "movie", id, null, null, null, SKIP_MISSING_TMDB_ID, m.title))) else snapMovies[id] = m
    }
    val snapShows = sortedMapOf<Long, BackupShow>()
    for (s in snapshot.shows) {
        val id = s.tmdbId
        if (id == null || id < 1) skip(listOf(RestoreSkip(RESTORE_TITLE, "show", id, null, null, null, SKIP_MISSING_TMDB_ID, s.title))) else snapShows[id] = s
    }

    val local = writes.localLibrary()
    val heldMovies = local.movies.mapNotNull { m -> m.tmdbId?.let { it to m } }.toMap()
    val heldShows = local.shows.mapNotNull { s -> s.tmdbId?.let { it to s } }.toMap()
    val everyCommand = pending.all()
    val wide = everyCommand.any { it.listWide }
    val queued: Map<SyncTitle, List<SyncCommand>> = everyCommand.filter { !it.listWide }.groupBy { it.title }

    /** A title's commands for the comparison: its own, with the list-wide ones in queue order. */
    fun commandsFor(title: SyncTitle): List<SyncCommand> = if (wide) everyCommand.filter { it.concerns(title) } else queued[title].orEmpty()

    var exact = true

    // The custom lists (D-048). Null: the server does not know them, and nothing of them is touched.
    val listsKnown = snapshot.lists != null
    var listIds: Set<String> = emptySet()
    if (listsKnown) {
        val listTarget = foldLists(snapshot.lists, everyCommand).orEmpty()
        if (!sameLists(snapshot.lists, listTarget)) exact = false
        val (planned, listSkips) = snapshotLists(listTarget)
        skip(listSkips)
        listIds = planned.map { it.id }.toSet()
        if (!sameLists(local.lists, listTarget.filter { it.id in listIds })) {
            // The commands are read again inside the transaction, like a title's: a list made meanwhile is kept.
            listIds = writes.inTransaction {
                val (now, _) = snapshotLists(foldLists(snapshot.lists, pending.all()).orEmpty())
                writes.writeRestoreLists(now, exact = true)
                now.map { it.id }.toSet()
            }
        }
    }

    /** A title's places: the snapshot's, or — the server knowing no custom lists — the device's own, left as they are. */
    fun places(target: List<BackupMembership>, held: List<BackupMembership>?) = if (listsKnown) target else held.orEmpty()

    /**
     * For a comparison only: without the places on lists the device will not hold (one the
     * snapshot does not carry, or carries in a form this build cannot take), which the write
     * passes over — or such a title would be rewritten at every pull.
     */
    fun BackupMovie.held() = if (listsKnown) copy(lists = lists.filter { it.id in listIds }) else this

    fun BackupShow.held() = if (listsKnown) copy(lists = lists.filter { it.id in listIds }) else this

    /** The movie's target: its snapshot group with [commands] folded on top. A fold that changes it leaves the outcome inexact. */
    fun movieTarget(id: Long, commands: List<SyncCommand>): BackupMovie {
        val mine = heldMovies[id]?.lists
        val base = foldMovie(id, snapMovies[id], emptyList()).let { it.copy(lists = places(it.lists, mine)) }
        val target = foldMovie(id, snapMovies[id], commands).let { it.copy(lists = places(it.lists, mine)) }
        if (commands.isNotEmpty() && !sameMovieState(base, target)) exact = false
        return target
    }

    /** The show's target; see [movieTarget]. */
    fun showTarget(id: Long, commands: List<SyncCommand>): BackupShow {
        val mine = heldShows[id]?.lists
        val base = foldShow(id, snapShows[id], emptyList()).let { it.copy(lists = places(it.lists, mine)) }
        val target = foldShow(id, snapShows[id], commands).let { it.copy(lists = places(it.lists, mine)) }
        if (commands.isNotEmpty() && !sameShowState(base, target)) exact = false
        return target
    }

    // Pass one: what differs. A match is settled here, without a transaction or a call.
    val todo = mutableListOf<SyncTitle>()
    for (id in (snapMovies.keys + heldMovies.keys + queued.keys.filter { !it.show }.map { it.tmdbId }).toSortedSet()) {
        val title = SyncTitle(show = false, tmdbId = id)
        if (sameMovieState(heldMovies[id], movieTarget(id, commandsFor(title)).held())) pending.written(title) else todo += title
    }
    for (id in (snapShows.keys + heldShows.keys + queued.keys.filter { it.show }.map { it.tmdbId }).toSortedSet()) {
        val title = SyncTitle(show = true, tmdbId = id)
        if (sameShowState(heldShows[id], showTarget(id, commandsFor(title)).held())) pending.written(title) else todo += title
    }
    if (todo.isEmpty()) return SnapshotOutcome(complete = true, written = 0, skipped = skipped, exact = exact)

    // A title not in the catalog is fetched from TMDB: that, and only that, is worth a progress line.
    val absent = todo.filter { t -> writes.restoreTitle(!t.show, t.tmdbId) == null }.toSet()
    var fetched = 0
    if (absent.isNotEmpty()) progress(SnapshotProgress(absent.size))

    val breaker = ProviderBreaker()
    var complete = true
    var written = 0
    var error: String? = null

    /** The title in the catalog, materialised when it is not; null when it cannot be now (an outage) or ever (TMDB no longer lists it). */
    suspend fun resolve(title: SyncTitle, name: String?): RestoreResolved? {
        var retried = false
        while (true) {
            try {
                val target = if (title.show) writes.resolveRestoreShow(title.tmdbId, !breaker.open) else writes.resolveRestoreMovie(title.tmdbId, !breaker.open)
                if (target == null) complete = false else if (target.materialised) breaker.observe(false)
                return target
            } catch (e: TmdbException) {
                when (e.reason) {
                    TmdbException.Reason.NOT_FOUND -> {
                        // Gone from TMDB: reported, and it does not hold the revision back.
                        val reason = if (title.show) SKIP_SHOW_NOT_FOUND else SKIP_MOVIE_NOT_FOUND
                        skip(listOf(RestoreSkip(RESTORE_TITLE, if (title.show) "show" else "movie", title.tmdbId, null, null, null, reason, name)))
                        return null
                    }
                    TmdbException.Reason.NO_KEY, TmdbException.Reason.BAD_KEY -> throw e
                    else -> {
                        if (!retried) {
                            retried = true
                            continue
                        }
                        breaker.observe(true)
                        complete = false
                        return null
                    }
                }
            }
        }
    }

    try {
        for (title in todo) {
            coroutineContext.ensureActive()
            val id = title.tmdbId
            val name = if (title.show) snapShows[id]?.title else snapMovies[id]?.title
            val fetching = title in absent
            if (fetching) progress(SnapshotProgress(absent.size, fetched, name))
            // A title the catalog does not hold, whose target is empty, has nothing to write — and is not fetched for it.
            val emptyTarget = if (title.show) {
                sameShowState(null, showTarget(id, pending.forTitle(title)).held())
            } else {
                sameMovieState(null, movieTarget(id, pending.forTitle(title)).held())
            }
            if (fetching && emptyTarget) {
                pending.written(title)
                continue
            }
            val target = resolve(title, name) ?: continue
            if (title.show) {
                if (!target.materialised) {
                    // The device's catalog can be behind the server's: a season it lacks is fetched
                    // once. An outage leaves the show as it is, to be pulled again.
                    val (group, _) = snapshotShowGroup(showTarget(id, pending.forTitle(title)), copyKinds, listsKnown)
                    val missing = writes.unresolvedSeasons(target.localId, group)
                    if (missing.isNotEmpty()) {
                        try {
                            writes.refreshShowSeasons(id, missing)
                        } catch (e: TmdbException) {
                            when (e.reason) {
                                TmdbException.Reason.NO_KEY, TmdbException.Reason.BAD_KEY -> throw e
                                // A season TMDB does not list: its entries are reported by the write.
                                TmdbException.Reason.NOT_FOUND -> Unit
                                else -> {
                                    breaker.observe(true)
                                    complete = false
                                    continue
                                }
                            }
                        }
                    }
                }
                val more = writes.inTransaction {
                    val (group, conversion) = snapshotShowGroup(showTarget(id, pending.forTitle(title)), copyKinds, listsKnown)
                    conversion + writes.writeRestoreShow(target, group, ImportToTmdb.NONE).second
                }
                skip(more)
            } else {
                val more = writes.inTransaction {
                    val (group, conversion) = snapshotMovieGroup(movieTarget(id, pending.forTitle(title)), copyKinds, listsKnown)
                    writes.writeRestoreMovie(target, group, ImportToTmdb.NONE)
                    conversion
                }
                skip(more)
            }
            pending.written(title)
            written++
            if (fetching) {
                fetched++
                progress(SnapshotProgress(absent.size, fetched, null))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: TmdbException) {
        complete = false
        error = if (e.reason == TmdbException.Reason.NO_KEY) {
            "There is no TMDB key, so the server's titles cannot be fetched. " +
                "Save your own under Settings → External services → TMDB key."
        } else {
            "TMDB refused the key, so the server's titles cannot be fetched. " +
                "Check or save your own under Settings → External services → TMDB key."
        }
    } catch (e: Exception) {
        complete = false
        error = "Something went wrong while applying the server's library. It is tried again next time."
    } finally {
        progress(null)
    }
    return SnapshotOutcome(complete, written, skipped, error, exact)
}
