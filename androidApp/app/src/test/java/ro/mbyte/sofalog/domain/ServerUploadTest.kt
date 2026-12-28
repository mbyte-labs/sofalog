package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

class ServerUploadTest {
    /** A finished job as `GET /video/sync/backup` answers it — every required field of the OpenAPI `RestoreJob`. */
    private fun job(state: String = "done", byReason: String = "{}", skipped: String = "[]", error: String = "null") = """
        {
          "kind": "sofalog_backup",
          "state": "$state",
          "started_at": "2026-12-04T10:00:00Z",
          "finished_at": ${if (state == "running") "null" else "\"2026-12-04T10:02:00Z\""},
          "progress": {"groups_total": 3, "groups_done": 2, "current": {"type": "show", "tmdb_id": 1399, "title": "Game of Thrones"}},
          "report": {
            "movies_total": 1, "shows_total": 2, "movies_materialised": 0, "shows_materialised": 1,
            "history_inserted": 12, "history_replaced": 1, "ratings_upserted": 2, "watchlist_inserted": 1,
            "favorites_inserted": 0, "copies_inserted": 0, "shows_dropped": 0,
            "skipped_total": 1, "skipped_by_reason": $byReason,
            "skipped": $skipped
          },
          "error": $error,
          "future_field": true
        }
    """.trimIndent()

    private val skipJson = """
        [{"kind": "history", "type": "episode", "tmdb_id": 63056, "show_tmdb_id": 1399, "season": 1,
          "episode": 1, "reason": "not_listed_yet", "title": "Game of Thrones", "hint": null, "tmdb_last_episode": null}]
    """.trimIndent()

    @Test
    fun readsTheServersJob() {
        val j = parseServerRestoreJob(job(byReason = """{"not_listed_yet": 1}""", skipped = skipJson))
        assertEquals("done", j.state)
        assertEquals("2026-12-04T10:00:00Z", j.startedAt)
        assertEquals(RestoreProgress(3, 2, RestoreCurrent("show", 1399, "Game of Thrones")), j.progress)
        assertEquals(12, j.report.historyInserted)
        assertEquals(mapOf("not_listed_yet" to 1), j.report.skippedByReason)
        val skip = j.report.skipped.single()
        assertEquals(RestoreSkip("history", "episode", 63056, 1399, 1, 1, SKIP_NOT_LISTED_YET, "Game of Thrones"), skip)
        assertNull(j.error)
    }

    @Test
    fun aFailedJobCarriesTheDevicesSentence() {
        val j = parseServerRestoreJob(job(state = "failed", error = """{"code": "cancelled", "message": "x"}"""))
        assertEquals(RESTORE_CANCELLED_MESSAGE, j.error)
        assertEquals(UploadVerdict.SEND_AGAIN, uploadVerdict(j))
    }

    @Test(expected = IllegalArgumentException::class)
    fun aTicketBoxJobIsNotRead() {
        parseServerRestoreJob(job().replace("sofalog_backup", "ticket_box"))
    }

    @Test
    fun verdicts() {
        assertEquals(UploadVerdict.RUNNING, uploadVerdict(parseServerRestoreJob(job(state = "running"))))
        assertEquals(UploadVerdict.SETTLED, uploadVerdict(parseServerRestoreJob(job())))
        // A title TMDB does not list is gone for good: it does not hold the pull back.
        assertEquals(UploadVerdict.SETTLED, uploadVerdict(parseServerRestoreJob(job(byReason = """{"episode_not_found": 4}"""))))
        for (reason in UPLOAD_RESEND_REASONS) {
            val j = parseServerRestoreJob(job(byReason = """{"$reason": 2}"""))
            assertEquals(reason, UploadVerdict.SEND_AGAIN, uploadVerdict(j))
            assertEquals(2, uploadResendCount(j.report))
        }
        // Counts absent: the listed entries decide.
        val listed = parseServerRestoreJob(job(skipped = skipJson))
        assertEquals(UploadVerdict.SEND_AGAIN, uploadVerdict(listed))
        assertEquals(1, uploadResendCount(listed.report))
    }

    @Test
    fun theClockGate() {
        assertFalse(uploadClockBlocks(null))
        assertFalse(uploadClockBlocks(Duration.ofMinutes(10)))
        assertFalse(uploadClockBlocks(Duration.ofMinutes(-10)))
        assertTrue(uploadClockBlocks(Duration.ofMinutes(10).plusSeconds(1)))
        assertTrue(uploadClockBlocks(Duration.ofMinutes(-11)))
        assertEquals("This phone's clock is 12 minutes ahead of the server's.", clockSkewMessage(Duration.ofMinutes(12)))
        assertEquals("This phone's clock is 1 minute behind the server's.", clockSkewMessage(Duration.ofSeconds(-90)))
    }

    @Test
    fun coveredCommandsAreThoseOnTitlesTheFileNames() {
        val doc = SofalogBackup(
            format = BACKUP_FORMAT,
            schemaVersion = BACKUP_SCHEMA_VERSION,
            movies = listOf(BackupMovie(tmdbId = 603, watches = listOf("2026-12-01T20:00:00Z")), BackupMovie(tmdbId = null)),
            shows = listOf(BackupShow(tmdbId = 1399)),
        )
        val titles = doc.syncTitles()
        assertEquals(setOf(SyncTitle(false, 603), SyncTitle(true, 1399)), titles)
        val queue = listOf(
            QueuedCommand(1, "a", SyncTitle(false, 603), "{}"),
            // Movie 1399 is not show 1399: the pair is the title.
            QueuedCommand(2, "b", SyncTitle(false, 1399), "{}"),
            QueuedCommand(3, "c", SyncTitle(true, 1399), "{}"),
            // A title the file does not name — every watch removed: the command alone carries that.
            QueuedCommand(4, "d", SyncTitle(false, 550), "{}"),
        )
        assertEquals(listOf(1L, 3L), coveredCommands(titles, queue))
    }

    @Test
    fun aListCommandIsCoveredByItsTitleOrElseByItsList() {
        val doc = SofalogBackup(
            format = BACKUP_FORMAT,
            schemaVersion = BACKUP_SCHEMA_VERSION,
            lists = listOf(BackupList("L1", "Heists", null, "custom", "asc", "2026-01-01T00:00:00Z")),
            movies = listOf(BackupMovie(tmdbId = 603, lists = listOf(BackupMembership("L1", "2026-01-02T00:00:00Z", 1)))),
        )
        val covers = doc.syncCovers()
        assertEquals(setOf(SyncTitle(false, 603), SyncList("L1")), covers)
        val queue = listOf(
            // The list the file names: its create is in the file.
            QueuedCommand(1, "a", NO_TITLE, "{}", "L1"),
            // An add to it of the movie the file names: the file states the movie's places.
            QueuedCommand(2, "b", SyncTitle(false, 603), "{}", "L1"),
            // A removal from it of a title the file does not name: only the command carries it.
            QueuedCommand(3, "c", SyncTitle(false, 550), "{}", "L1"),
            // A list the file cannot name — it was deleted: never covered.
            QueuedCommand(4, "d", NO_TITLE, "{}", "L0"),
        )
        assertEquals(listOf(1L, 2L), coveredCommands(covers, queue))
        // Until the file is taken, everything on a covered title or list waits behind it.
        val pending = PendingUpload(covered = listOf(1L, 2L))
        assertEquals(listOf(4L), sendableDuringUpload(pending, queue).map { it.seq })
    }

    @Test
    fun anUnsettledUploadHoldsBackEveryCommandOnACoveredTitle() {
        val queue = listOf(
            QueuedCommand(1, "watch", SyncTitle(false, 603), "{}"),
            QueuedCommand(2, "other", SyncTitle(false, 550), "{}"),
            // Queued after the file was built, on a covered title: it must not overtake seq 1,
            // which goes after all should the file never have arrived.
            QueuedCommand(3, "watch-delete", SyncTitle(false, 603), "{}"),
            // Show 603 is not movie 603.
            QueuedCommand(4, "show", SyncTitle(true, 603), "{}"),
        )
        val pending = PendingUpload(covered = listOf(1))
        assertEquals(listOf(2L, 4L), sendableDuringUpload(pending, queue).map { it.seq })
        // Taken by the server: nothing is held (the covered ones were deleted with the acceptance).
        assertEquals(queue, sendableDuringUpload(pending.copy(accepted = true), queue))
        assertEquals(queue, sendableDuringUpload(null, queue))
        assertEquals(queue, sendableDuringUpload(PendingUpload(), queue))
    }

    @Test
    fun thePendingUploadRow() {
        val p = PendingUpload(priorJob = "2026-12-01T09:00:00Z", covered = listOf(4, 9))
        assertEquals(p, decodePendingUpload(encodePendingUpload(p)))
        assertNull(decodePendingUpload("not json"))
        assertNull(decodePendingUpload(null))

        val ours = parseServerRestoreJob(job(state = "running"))
        assertFalse(uploadReachedServer(p, null))
        assertTrue(uploadReachedServer(p, ours))
        assertFalse(uploadReachedServer(p.copy(priorJob = ours.startedAt), ours))
        assertTrue(uploadReachedServer(PendingUpload(priorJob = null), ours))
        assertTrue(uploadReachedServer(p.copy(accepted = true), null))
    }

    @Test
    fun theUploadBodyIsTheBackupDocument() {
        val doc = SofalogBackup(BACKUP_FORMAT, BACKUP_SCHEMA_VERSION, exportedAt = "2026-12-04T10:00:00Z", movies = listOf(BackupMovie(tmdbId = 603)))
        val body = encodeSofalogBackup(doc)
        assertEquals(
            """{"format":"sofalog-backup","schemaVersion":2,"exportedAt":"2026-12-04T10:00:00Z","movies":[{"tmdbId":603}]}""",
            body,
        )
    }
}
