package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRestoreTest {
    /** A job as `GET /video/restore/ticket-box` answers it — every required field of the OpenAPI `RestoreJob`. */
    private fun job(kind: String = "ticket_box", state: String = "done", startedAt: String = "2026-12-04T10:00:00Z") = """
        {
          "kind": "$kind",
          "state": "$state",
          "started_at": "$startedAt",
          "finished_at": ${if (state == "running") "null" else "\"2026-12-04T10:02:00Z\""},
          "progress": {"groups_total": 3, "groups_done": 3, "current": null},
          "report": {
            "movies_total": 1, "shows_total": 2, "movies_materialised": 1, "shows_materialised": 0,
            "history_inserted": 40, "history_replaced": 3, "ratings_upserted": 2, "watchlist_inserted": 1,
            "favorites_inserted": 0, "copies_inserted": 0, "shows_dropped": 0,
            "skipped_total": 0, "skipped_by_reason": {}, "skipped": []
          },
          "error": null
        }
    """.trimIndent()

    @Test
    fun eachKindReadsItsOwnRoutesJob() {
        val ticketBox = parseServerRestoreJob(job(), ServerRestoreKind.TICKET_BOX.wire)
        assertEquals(40, ticketBox.report.historyInserted)
        val backup = parseServerRestoreJob(job(kind = "sofalog_backup"), ServerRestoreKind.SOFALOG.wire)
        assertEquals("done", backup.state)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aBackupJobIsNotReadAsTicketBox() {
        parseServerRestoreJob(job(kind = "sofalog_backup"), ServerRestoreKind.TICKET_BOX.wire)
    }

    @Test
    fun kindsRoundTripThroughTheirWireName() {
        ServerRestoreKind.entries.forEach { assertEquals(it, ServerRestoreKind.fromWire(it.wire)) }
        assertEquals("ticket_box", ServerRestoreKind.TICKET_BOX.wire)
        assertEquals("sofalog_backup", ServerRestoreKind.SOFALOG.wire)
        assertEquals("trakt", ServerRestoreKind.TRAKT.wire)
        assertNull(ServerRestoreKind.fromWire("letterboxd"))
    }

    @Test
    fun thePendingRowRoundTrips() {
        val p = PendingServerRestore(kind = "ticket_box", priorJob = "2026-12-01T09:00:00Z", accepted = true)
        assertEquals(p, decodePendingServerRestore(encodePendingServerRestore(p)))
        assertNull(decodePendingServerRestore(null))
        assertNull(decodePendingServerRestore("not json"))
    }

    @Test
    fun aJobWithAnotherStartIsTheOneSent() {
        val pending = PendingServerRestore(kind = "ticket_box", priorJob = "2026-12-01T09:00:00Z")
        val older = parseServerRestoreJob(job(startedAt = "2026-12-01T09:00:00Z"), TICKET_BOX_JOB_KIND)
        val ours = parseServerRestoreJob(job(startedAt = "2026-12-04T10:00:00Z"), TICKET_BOX_JOB_KIND)
        assertTrue(serverRestoreReached(pending, ours))
        // The job seen before the POST, or none at all: the file did not arrive.
        assertFalse(serverRestoreReached(pending, older))
        assertFalse(serverRestoreReached(pending, null))
        // No job before the POST: any job afterwards is this one.
        assertTrue(serverRestoreReached(pending.copy(priorJob = null), older))
        // Taken, then the server restarted (a 404): it did arrive.
        assertTrue(serverRestoreReached(pending.copy(accepted = true), null))
    }

    @Test
    fun aRestoreStartsOnlyOnceTheLinkIsSettled() {
        fun block(
            linked: Boolean = true,
            settled: Boolean = true,
            upload: Boolean = false,
            restore: Boolean = false,
            local: Boolean = false,
        ) = serverRestoreBlock(linked, settled, upload, restore, local)

        assertNull(block())
        assertEquals(ServerRestoreBlock.NOT_LINKED, block(linked = false, settled = false))
        assertEquals(ServerRestoreBlock.FIRST_PULL_UNSETTLED, block(settled = false))
        // An upload in flight is named before the gate it holds shut.
        assertEquals(ServerRestoreBlock.UPLOAD_PENDING, block(settled = false, upload = true))
        assertEquals(ServerRestoreBlock.RESTORE_PENDING, block(restore = true))
        assertEquals(ServerRestoreBlock.LOCAL_RESTORE_RUNNING, block(local = true))
        ServerRestoreBlock.entries.forEach { assertTrue(serverRestoreBlockMessage(it).isNotBlank()) }
    }
}
