package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pull's pure rules: reading the answer, folding queued commands, matching, and the writer's groups. */
class SnapshotTest {
    private var next = 0
    private val commands = SyncCommands { "c${next++}" }
    private val movie = SyncTarget.Movie(603)
    private fun episode(season: Int, number: Int, id: Long? = null) = SyncTarget.Episode(1399, season, number, id)

    @Test
    fun `the answer is read with the fields a newer server adds ignored`() {
        val s = parseSyncSnapshot(
            """{"revision":"abc","movies":[{"tmdbId":603,"title":"The Matrix","watches":["2024-01-02T20:00:00Z"]}],"shows":[],"later":1}""",
        )
        assertEquals("abc", s.revision)
        assertEquals(listOf("2024-01-02T20:00:00Z"), s.movies.single().watches)
        assertTrue(s.shows.isEmpty())
    }

    @Test
    fun `movie commands fold in order, as the server would apply them`() {
        val base = BackupMovie(tmdbId = 603, watches = listOf("2024-01-02T20:00:00Z"), watchlistAt = "2023-01-01T00:00:00Z")
        val folded = foldMovie(
            603, base,
            listOf(
                commands.watch(movie, "2025-01-01T10:00:00Z"),
                // The same moment, spelled differently: still the watch it names.
                commands.watchDelete(movie, "2024-01-02T20:00:00.000Z"),
                commands.rate(movie, 7, "2025-01-01T10:00:00Z"),
                commands.rate(movie, 9, "2025-01-02T10:00:00Z"),
                // Already listed: the add keeps the existing date.
                commands.watchlist(movie, true, "2025-01-03T00:00:00Z"),
                commands.favorite(movie, true, "2025-01-03T00:00:00Z"),
                commands.copy(movie, "dvd", true, "2025-01-03T00:00:00Z"),
                commands.copy(movie, "dvd", true, "2025-01-04T00:00:00Z"),
                commands.copy(movie, "bluray", true, "2025-01-04T00:00:00Z"),
                commands.copy(movie, "bluray", false, "2025-01-05T00:00:00Z"),
                // Another title's command and a type this build does not know change nothing.
                commands.watch(SyncTarget.Movie(1), "2025-01-01T10:00:00Z"),
                SyncCommand("x", "teleport", "movie", 603, at = "2025-01-01T00:00:00Z"),
            ),
        )
        assertEquals(listOf("2025-01-01T10:00:00Z"), folded.watches)
        assertEquals(BackupRating(9, "2025-01-02T10:00:00Z"), folded.rating)
        assertEquals("2023-01-01T00:00:00Z", folded.watchlistAt)
        assertEquals("2025-01-03T00:00:00Z", folded.favoriteAt)
        assertEquals(listOf(BackupCopy("dvd", "2025-01-03T00:00:00Z")), folded.copies)
    }

    @Test
    fun `a title the snapshot does not name starts empty`() {
        val folded = foldMovie(42, null, listOf(commands.unrate(SyncTarget.Movie(42))))
        assertTrue(sameMovieState(null, folded))
    }

    @Test
    fun `episode commands find the episode by its TMDB id first, then by position`() {
        val base = BackupShow(
            tmdbId = 1399,
            episodes = listOf(BackupEpisode(63056, 1, 1, listOf("2020-01-01T00:00:00Z"), BackupRating(8, "2020-01-01T00:00:00Z"))),
        )
        val folded = foldShow(
            1399, base,
            listOf(
                // Renumbered on the phone's side: the id still names the server's episode.
                commands.watch(episode(1, 2, 63056), "2021-01-01T00:00:00Z"),
                commands.watch(episode(1, 3), "2021-02-01T00:00:00Z"),
                commands.rate(episode(1, 3), 6, "2021-02-01T00:00:00Z"),
                commands.unrate(episode(1, 3)),
                commands.watchDelete(episode(1, 3), "2021-02-01T00:00:00Z"),
            ),
        )
        assertEquals(
            listOf(BackupEpisode(63056, 1, 1, listOf("2020-01-01T00:00:00Z", "2021-01-01T00:00:00Z"), BackupRating(8, "2020-01-01T00:00:00Z"))),
            folded.episodes,
        )
    }

    @Test
    fun `show-level commands fold the drop, the lists and the season copies`() {
        val folded = foldShow(
            1399, BackupShow(tmdbId = 1399, droppedAt = "2020-01-01T00:00:00Z"),
            listOf(
                commands.drop(1399, true, "2021-01-01T00:00:00Z"),
                commands.rate(SyncTarget.Show(1399), 8, "2021-01-01T00:00:00Z"),
                commands.watchlist(SyncTarget.Show(1399), true, "2021-01-01T00:00:00Z"),
                commands.copy(SyncTarget.Season(1399, 2), "uhd", true, "2021-01-01T00:00:00Z"),
                commands.copy(SyncTarget.Season(1399, 3), "uhd", true, "2021-01-01T00:00:00Z"),
                commands.copy(SyncTarget.Season(1399, 3), "uhd", false, "2021-01-01T00:00:00Z"),
            ),
        )
        assertEquals("2020-01-01T00:00:00Z", folded.droppedAt)
        assertEquals(BackupRating(8, "2021-01-01T00:00:00Z"), folded.rating)
        assertEquals("2021-01-01T00:00:00Z", folded.watchlistAt)
        assertEquals(listOf(BackupSeasonCopy(2, "uhd", "2021-01-01T00:00:00Z")), folded.seasonCopies)
        assertNull(foldShow(1399, folded, listOf(commands.drop(1399, false, "2021-01-02T00:00:00Z"))).droppedAt)
    }

    @Test
    fun `a match ignores the display title, order, spelling and an episode's own id`() {
        val held = BackupShow(
            tmdbId = 1399, title = "Old title",
            episodes = listOf(
                BackupEpisode(null, 1, 2, listOf("2021-01-01T00:00:00Z")),
                BackupEpisode(null, 1, 1, listOf("2020-01-02T00:00:00Z", "2020-01-01T00:00:00Z")),
            ),
            seasonCopies = listOf(BackupSeasonCopy(2, "dvd", "2020-01-01T00:00:00Z"), BackupSeasonCopy(1, "dvd", "2020-01-01T00:00:00Z")),
        )
        val server = BackupShow(
            tmdbId = 1399, title = "Game of Thrones",
            episodes = listOf(
                BackupEpisode(63056, 1, 1, listOf("2020-01-01T00:00:00.000Z", "2020-01-02T00:00:00Z")),
                BackupEpisode(63057, 1, 2, listOf("2021-01-01T02:00:00+02:00")),
            ),
            seasonCopies = listOf(BackupSeasonCopy(1, "dvd", "2020-01-01T00:00:00Z"), BackupSeasonCopy(2, "dvd", "2020-01-01T00:00:00Z")),
        )
        assertTrue(sameShowState(held, server))
        assertFalse(sameShowState(held, server.copy(rating = BackupRating(8, "2020-01-01T00:00:00Z"))))
        assertFalse(sameShowState(held, server.copy(episodes = server.episodes.take(1))))
        // A rewatch at the same instant is a second row, not the same one.
        assertFalse(sameMovieState(BackupMovie(tmdbId = 1, watches = listOf("2020-01-01T00:00:00Z")), BackupMovie(tmdbId = 1, watches = listOf("2020-01-01T00:00:00Z", "2020-01-01T00:00:00Z"))))
        assertTrue(sameMovieState(null, BackupMovie(tmdbId = 1, title = "Nothing held")))
    }

    @Test
    fun `the writer's group takes an instant ahead of this phone's clock and skips what it cannot place`() {
        val (group, skips) = snapshotMovieGroup(
            BackupMovie(
                tmdbId = 603, title = "The Matrix",
                watches = listOf("2999-01-01T00:00:00Z", "yesterday"),
                rating = BackupRating(11, "2020-01-01T00:00:00Z"),
                copies = listOf(BackupCopy("dvd", "2020-01-01T00:00:00.5Z"), BackupCopy("laserdisc", "2020-01-01T00:00:00Z")),
            ),
            setOf("dvd"),
        )
        assertTrue(group.exact)
        assertEquals(listOf("2999-01-01T00:00:00Z"), group.watches)
        assertNull(group.rating)
        assertEquals(listOf(PlannedCopy("dvd", "2020-01-01T00:00:00Z")), group.copies)
        assertEquals(listOf(SKIP_INVALID_TIMESTAMP, SKIP_RATING_OUT_OF_RANGE, SKIP_UNKNOWN_COPY_KIND), skips.map { it.reason })
    }

    @Test
    fun `a show's group keeps every episode entry and the drop, exact`() {
        val (group, skips) = snapshotShowGroup(
            BackupShow(
                tmdbId = 1399, droppedAt = "2021-01-01T00:00:00Z",
                episodes = listOf(
                    BackupEpisode(63056, 1, 1, listOf("2020-01-01T00:00:00Z"), BackupRating(8, "2020-01-01T00:00:00Z")),
                    BackupEpisode(null, null, 2, listOf("2020-01-01T00:00:00Z")),
                ),
                seasonCopies = listOf(BackupSeasonCopy(1, "dvd", "2020-01-01T00:00:00Z")),
            ),
            setOf("dvd"),
        )
        assertTrue(group.exact)
        assertEquals(listOf(PlannedEpisodeWatch(1, 1, 63056, "2020-01-01T00:00:00Z")), group.watches)
        assertEquals(8, group.episodeRatings.single().rating.value)
        assertEquals("2021-01-01T00:00:00Z", group.droppedAt)
        assertEquals(listOf(PlannedSeasonCopy(1, "dvd", "2020-01-01T00:00:00Z")), group.seasonCopies)
        assertEquals(listOf(SKIP_MISSING_POSITION), skips.map { it.reason })
    }
}
