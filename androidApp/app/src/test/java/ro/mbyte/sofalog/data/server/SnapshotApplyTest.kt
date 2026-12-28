package ro.mbyte.sofalog.data.server

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.mbyte.sofalog.data.RestoreResolved
import ro.mbyte.sofalog.data.tmdb.TmdbException
import ro.mbyte.sofalog.domain.BACKUP_FORMAT
import ro.mbyte.sofalog.domain.BACKUP_SCHEMA_VERSION
import ro.mbyte.sofalog.domain.BackupEpisode
import ro.mbyte.sofalog.domain.BackupList
import ro.mbyte.sofalog.domain.BackupMembership
import ro.mbyte.sofalog.domain.CustomList
import ro.mbyte.sofalog.domain.PlannedList
import ro.mbyte.sofalog.domain.PlannedMembership
import ro.mbyte.sofalog.domain.BackupMovie
import ro.mbyte.sofalog.domain.BackupRating
import ro.mbyte.sofalog.domain.BackupShow
import ro.mbyte.sofalog.domain.ImportToTmdb
import ro.mbyte.sofalog.domain.MovieGroup
import ro.mbyte.sofalog.domain.RestoreCounts
import ro.mbyte.sofalog.domain.RestoreSkip
import ro.mbyte.sofalog.domain.SKIP_MOVIE_NOT_FOUND
import ro.mbyte.sofalog.domain.ShowGroup
import ro.mbyte.sofalog.domain.SofalogBackup
import ro.mbyte.sofalog.domain.SyncCommand
import ro.mbyte.sofalog.domain.SyncCommands
import ro.mbyte.sofalog.domain.SyncSnapshot
import ro.mbyte.sofalog.domain.SyncTarget
import ro.mbyte.sofalog.domain.SyncTitle

/** The pull's apply against a fake library: what is compared, fetched, written, skipped and left for next time. */
class SnapshotApplyTest {
    private val commands = SyncCommands(object : () -> String {
        var n = 0
        override fun invoke() = "c${n++}"
    })

    private class FakeLibrary(
        val local: SofalogBackup = backup(),
        /** In the catalog, by (movie, TMDB id): no fetch needed. */
        val catalog: Set<Pair<Boolean, Long>> = emptySet(),
        /** What resolving a title the catalog lacks does. */
        val fetch: (Boolean, Long) -> Unit = { _, _ -> },
        val missingSeasons: Set<Int> = emptySet(),
        val refresh: () -> Unit = {},
    ) : SnapshotWrites {
        val fetched = mutableListOf<Long>()
        val movies = mutableMapOf<Long, MovieGroup>()
        val shows = mutableMapOf<Long, ShowGroup>()
        val refreshed = mutableListOf<Pair<Long, Set<Int>>>()
        var transactions = 0
        var inTransaction = false

        /** The lists each write was handed; a snapshot's write is always exact. */
        val listWrites = mutableListOf<List<PlannedList>>()

        override suspend fun localLibrary() = local

        override suspend fun writeRestoreLists(lists: List<PlannedList>, exact: Boolean): Int {
            check(inTransaction) { "written outside its transaction" }
            check(exact) { "a snapshot states every list" }
            listWrites += lists
            return lists.size
        }

        override suspend fun resolveRestoreMovie(tmdbId: Long, mayFetch: Boolean) = resolve(true, tmdbId, mayFetch)

        override suspend fun resolveRestoreShow(tmdbId: Long, mayFetch: Boolean) = resolve(false, tmdbId, mayFetch)

        private fun resolve(movie: Boolean, tmdbId: Long, mayFetch: Boolean): RestoreResolved? {
            if ((movie to tmdbId) in catalog) return RestoreResolved(tmdbId, "Held $tmdbId", materialised = false)
            if (!mayFetch) return null
            fetch(movie, tmdbId)
            fetched += tmdbId
            return RestoreResolved(tmdbId, "Fetched $tmdbId", materialised = true)
        }

        override suspend fun writeRestoreMovie(target: RestoreResolved, group: MovieGroup, toTmdb: ImportToTmdb): RestoreCounts {
            check(inTransaction) { "written outside its transaction" }
            check(toTmdb == ImportToTmdb.NONE) { "a snapshot never mirrors to TMDB" }
            movies[group.tmdbId] = group
            return RestoreCounts()
        }

        override suspend fun writeRestoreShow(target: RestoreResolved, group: ShowGroup, toTmdb: ImportToTmdb): Pair<RestoreCounts, List<RestoreSkip>> {
            check(inTransaction) { "written outside its transaction" }
            check(toTmdb == ImportToTmdb.NONE) { "a snapshot never mirrors to TMDB" }
            shows[group.tmdbId] = group
            return RestoreCounts() to emptyList()
        }

        override suspend fun restoreTitle(movie: Boolean, tmdbId: Long): String? =
            if ((movie to tmdbId) in catalog) "Held $tmdbId" else null

        override suspend fun deleteLibraryForRestore() = Unit

        override suspend fun unresolvedSeasons(showId: Long, group: ShowGroup) = missingSeasons

        override suspend fun refreshShowSeasons(tmdbId: Long, seasons: Set<Int>) {
            refresh()
            refreshed += tmdbId to seasons
        }

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            transactions++
            inTransaction = true
            try {
                return block()
            } finally {
                inTransaction = false
            }
        }
    }

    /** A queue that can change between the comparison and the title's transaction, as a user's write would. */
    private class FakePending(var queue: List<SyncCommand> = emptyList()) : PendingCommands {
        val written = mutableListOf<SyncTitle>()

        override suspend fun all() = queue

        override suspend fun forTitle(title: SyncTitle) = queue.filter { it.concerns(title) }

        override fun written(title: SyncTitle) {
            written += title
        }
    }

    private fun run(snapshot: SyncSnapshot, library: FakeLibrary, pending: FakePending = FakePending(), progress: MutableList<SnapshotProgress?> = mutableListOf()) =
        runBlocking { applySnapshot(snapshot, library, pending, setOf("dvd")) { progress += it } }

    private val matrix = BackupMovie(tmdbId = 603, title = "The Matrix", watches = listOf("2024-01-02T20:00:00Z"))

    // ------------------------------------------------------------------ custom lists (D-048)

    private val heists = BackupList("L1", "Heists", null, "custom", "asc", "2026-01-01T10:00:00Z")
    private val onHeists = BackupMembership("L1", "2026-01-03T10:00:00Z", 1)

    @Test
    fun `the device's custom lists become exactly the snapshot's`() {
        val old = BackupList("L0", "Old", null, "title", "asc", "2025-01-01T10:00:00Z")
        val library = FakeLibrary(local = backup(lists = listOf(old)))
        val outcome = run(SyncSnapshot("r1", lists = listOf(heists)), library)
        assertTrue(outcome.complete)
        assertTrue(outcome.exact)
        // One exact write: the snapshot's list, and so the removal of the one it does not name.
        assertEquals(listOf(listOf("L1")), library.listWrites.map { w -> w.map { it.id } })
    }

    @Test
    fun `lists and places that already match cost no transaction`() {
        val listed = matrix.copy(lists = listOf(onHeists))
        val library = FakeLibrary(
            // The same instant spelled differently, and an empty description: still the same list.
            local = backup(movies = listOf(listed), lists = listOf(heists.copy(createdAt = "2026-01-01T10:00:00.000Z", description = ""))),
            catalog = setOf(true to 603L),
        )
        val outcome = run(SyncSnapshot("r1", lists = listOf(heists), movies = listOf(listed)), library)
        assertTrue(outcome.complete && outcome.exact)
        assertEquals(0, library.transactions)
        assertTrue(library.listWrites.isEmpty())
    }

    @Test
    fun `a title's places are part of what must match, position and date included`() {
        val library = FakeLibrary(local = backup(movies = listOf(matrix.copy(lists = listOf(onHeists))), lists = listOf(heists)), catalog = setOf(true to 603L))
        val moved = matrix.copy(lists = listOf(onHeists.copy(position = 2)))
        val outcome = run(SyncSnapshot("r1", lists = listOf(heists), movies = listOf(moved)), library)
        assertEquals(1, outcome.written)
        assertEquals(listOf(PlannedMembership("L1", "2026-01-03T10:00:00Z", 2)), library.movies.getValue(603).lists)
    }

    @Test
    fun `a server that predates custom lists leaves the device's lists and places alone`() {
        val listed = matrix.copy(lists = listOf(onHeists))
        val library = FakeLibrary(local = backup(movies = listOf(listed), lists = listOf(heists)), catalog = setOf(true to 603L))
        // No `lists` key at all, and the title names no place: nothing of the lists is touched.
        val same = run(SyncSnapshot("r1", movies = listOf(matrix)), library)
        assertTrue(same.complete && same.exact)
        assertEquals(0, library.transactions)
        // A title that does differ is written with its places left as they are.
        val rated = matrix.copy(rating = BackupRating(8, "2024-01-03T00:00:00Z"))
        run(SyncSnapshot("r2", movies = listOf(rated)), library)
        assertTrue(library.listWrites.isEmpty())
        assertNull(library.movies.getValue(603).lists)
    }

    @Test
    fun `queued list commands are folded onto the lists and onto each title`() {
        val list = CustomList("L2", "New", "", "added", "desc", "2026-02-01T10:00:00Z")
        val queue = listOf(
            commands.listCreate(list),
            commands.listAdd("L2", SyncTarget.Movie(603), "2026-02-01T10:01:00Z", 1),
            // A list-wide command: it names no title, and still reaches the movie on the list.
            commands.listDelete("L1"),
        )
        val library = FakeLibrary(local = backup(movies = listOf(matrix.copy(lists = listOf(onHeists))), lists = listOf(heists)), catalog = setOf(true to 603L))
        val pending = FakePending(queue)
        val outcome = run(SyncSnapshot("r1", lists = listOf(heists), movies = listOf(matrix.copy(lists = listOf(onHeists)))), library, pending)
        assertTrue(outcome.complete)
        // The server may not hold these yet: the revision is not recorded.
        assertFalse(outcome.exact)
        assertEquals(listOf(listOf("L2")), library.listWrites.map { w -> w.map { it.id } })
        assertEquals(listOf(PlannedMembership("L2", "2026-02-01T10:01:00Z", 1)), library.movies.getValue(603).lists)
        // A list-wide command is no title: nothing is fetched or written for it.
        assertEquals(listOf(SyncTitle(false, 603)), pending.written)
    }

    @Test
    fun `a place on a list the snapshot does not carry is passed over, not rewritten at every pull`() {
        val stray = matrix.copy(lists = listOf(BackupMembership("gone", "2026-01-03T10:00:00Z", 1)))
        val library = FakeLibrary(local = backup(movies = listOf(matrix)), catalog = setOf(true to 603L))
        val outcome = run(SyncSnapshot("r1", lists = emptyList(), movies = listOf(stray)), library)
        assertTrue(outcome.complete && outcome.exact)
        assertEquals(0, library.transactions)
    }

    @Test
    fun `a title that already matches opens no transaction and makes no call`() {
        val library = FakeLibrary(local = backup(movies = listOf(matrix.copy(title = "Matrix"))), catalog = setOf(true to 603L))
        val pending = FakePending()
        val outcome = run(SyncSnapshot("r1", movies = listOf(matrix)), library, pending)
        assertTrue(outcome.complete)
        assertTrue(outcome.exact)
        assertEquals(0, outcome.written)
        assertEquals(0, library.transactions)
        assertEquals(listOf(SyncTitle(false, 603)), pending.written)
    }

    @Test
    fun `a pending command that changes a title leaves the apply inexact, so no revision is recorded`() {
        // The server may already hold this watch (its answer was lost): folded on top it counts twice.
        val watch = commands.watch(SyncTarget.Movie(603), "2024-01-02T20:00:00Z")
        val library = FakeLibrary(local = backup(movies = listOf(matrix)), catalog = setOf(true to 603L))
        val outcome = run(SyncSnapshot("r1", movies = listOf(matrix)), library, FakePending(listOf(watch)))
        assertTrue(outcome.complete)
        assertFalse(outcome.exact)
    }

    @Test
    fun `a pending command the snapshot already reflects keeps the apply exact`() {
        val listed = matrix.copy(watchlistAt = "2024-01-01T00:00:00Z")
        val add = commands.watchlist(SyncTarget.Movie(603), true, "2025-01-01T00:00:00Z")
        val library = FakeLibrary(local = backup(movies = listOf(listed)), catalog = setOf(true to 603L))
        val outcome = run(SyncSnapshot("r1", movies = listOf(listed)), library, FakePending(listOf(add)))
        assertTrue(outcome.complete)
        assertTrue(outcome.exact)
        assertEquals(0, library.transactions)
    }

    @Test
    fun `a title the snapshot does not name loses its user state`() {
        val library = FakeLibrary(local = backup(movies = listOf(matrix)), catalog = setOf(true to 603L))
        val outcome = run(SyncSnapshot("r1"), library)
        assertTrue(outcome.complete)
        val cleared = library.movies.getValue(603)
        assertTrue(cleared.exact)
        assertTrue(cleared.watches.isEmpty())
        assertNull(cleared.rating)
        assertTrue(library.fetched.isEmpty())
    }

    @Test
    fun `a title the device lacks is fetched, with progress shown`() {
        val library = FakeLibrary()
        val progress = mutableListOf<SnapshotProgress?>()
        val outcome = run(SyncSnapshot("r1", movies = listOf(matrix)), library, progress = progress)
        assertTrue(outcome.complete)
        assertEquals(listOf(603L), library.fetched)
        assertEquals(listOf("2024-01-02T20:00:00Z"), library.movies.getValue(603).watches)
        assertEquals(SnapshotProgress(1), progress.first())
        assertTrue(SnapshotProgress(1, 1) in progress)
        assertNull(progress.last())
    }

    @Test
    fun `no progress is shown when every title is already in the catalog`() {
        val library = FakeLibrary(catalog = setOf(true to 603L))
        val progress = mutableListOf<SnapshotProgress?>()
        run(SyncSnapshot("r1", movies = listOf(matrix)), library, progress = progress)
        assertTrue(progress.filterNotNull().isEmpty())
    }

    @Test
    fun `queued commands are re-applied on top, read again inside the title's transaction`() {
        val library = FakeLibrary(catalog = setOf(true to 603L))
        val first = commands.rate(SyncTarget.Movie(603), 8, "2025-01-01T00:00:00Z")
        val pending = object : PendingCommands {
            var queue = listOf(first)
            override suspend fun all() = queue
            override suspend fun forTitle(title: SyncTitle): List<SyncCommand> {
                // A write made between the comparison and the write lands in the queue meanwhile.
                if (library.inTransaction) queue = queue + commands.watch(SyncTarget.Movie(603), "2025-01-02T00:00:00Z")
                return queue.filter { it.title == title }
            }
            override fun written(title: SyncTitle) = Unit
        }
        val outcome = runBlocking { applySnapshot(SyncSnapshot("r1", movies = listOf(matrix)), library, pending, setOf("dvd")) }
        assertFalse(outcome.exact)
        val group = library.movies.getValue(603)
        assertEquals(8, group.rating?.value)
        assertEquals(listOf("2024-01-02T20:00:00Z", "2025-01-02T00:00:00Z"), group.watches)
    }

    @Test
    fun `a title TMDB no longer lists is reported and does not hold the revision back`() {
        val library = FakeLibrary(fetch = { _, _ -> throw TmdbException(TmdbException.Reason.NOT_FOUND) })
        val outcome = run(SyncSnapshot("r1", movies = listOf(matrix)), library)
        assertTrue(outcome.complete)
        assertEquals(listOf(SKIP_MOVIE_NOT_FOUND), outcome.skipped.map { it.reason })
        assertEquals("The Matrix", outcome.skipped.single().title)
    }

    @Test
    fun `an outage leaves the title for the next pull and the rest is still applied`() {
        val library = FakeLibrary(
            catalog = setOf(true to 1L),
            fetch = { _, id -> if (id == 603L) throw TmdbException(TmdbException.Reason.UNAVAILABLE) },
        )
        val outcome = run(SyncSnapshot("r1", movies = listOf(BackupMovie(tmdbId = 1, watches = listOf("2020-01-01T00:00:00Z")), matrix)), library)
        assertFalse(outcome.complete)
        assertEquals(setOf(1L), library.movies.keys)
        assertTrue(outcome.skipped.isEmpty())
    }

    @Test
    fun `a title the device lacks whose target is empty is not fetched`() {
        val library = FakeLibrary()
        val pending = FakePending(listOf(commands.unrate(SyncTarget.Movie(42))))
        val outcome = run(SyncSnapshot("r1"), library, pending)
        assertTrue(outcome.complete)
        assertTrue(library.fetched.isEmpty())
        assertEquals(0, library.transactions)
    }

    private val got = BackupShow(
        tmdbId = 1399, title = "Game of Thrones",
        episodes = listOf(BackupEpisode(63056, 8, 1, listOf("2020-01-01T00:00:00Z"), BackupRating(7, "2020-01-01T00:00:00Z"))),
    )

    @Test
    fun `a season the device lacks is fetched once before the show is written`() {
        val library = FakeLibrary(catalog = setOf(false to 1399L), missingSeasons = setOf(8))
        val outcome = run(SyncSnapshot("r1", shows = listOf(got)), library)
        assertTrue(outcome.complete)
        assertEquals(listOf(1399L to setOf(8)), library.refreshed)
        assertEquals(1, library.shows.getValue(1399).watches.size)
    }

    @Test
    fun `an outage on that season leaves the show as it is`() {
        val library = FakeLibrary(
            catalog = setOf(false to 1399L), missingSeasons = setOf(8),
            refresh = { throw TmdbException(TmdbException.Reason.UNAVAILABLE) },
        )
        val outcome = run(SyncSnapshot("r1", shows = listOf(got)), library)
        assertFalse(outcome.complete)
        assertTrue(library.shows.isEmpty())
    }

    @Test
    fun `a show materialised by the apply is not refreshed again`() {
        val library = FakeLibrary(missingSeasons = setOf(8))
        run(SyncSnapshot("r1", shows = listOf(got)), library)
        assertTrue(library.refreshed.isEmpty())
        assertEquals(listOf(1399L), library.fetched)
    }

    @Test
    fun `without a working TMDB key the apply stops and says so`() {
        val library = FakeLibrary(fetch = { _, _ -> throw TmdbException(TmdbException.Reason.NO_KEY) })
        val outcome = run(SyncSnapshot("r1", movies = listOf(matrix)), library)
        assertFalse(outcome.complete)
        assertTrue(outcome.error!!.contains("no TMDB key"))
    }

    private companion object {
        fun backup(movies: List<BackupMovie> = emptyList(), shows: List<BackupShow> = emptyList(), lists: List<BackupList> = emptyList()) =
            SofalogBackup(BACKUP_FORMAT, BACKUP_SCHEMA_VERSION, lists = lists, movies = movies, shows = shows)
    }
}
