package ro.mbyte.sofalog.domain

import kotlinx.serialization.Serializable

/*
 * A restore while linked (SPEC D-040): the server is the copy of record, so a file picked on the
 * phone is not restored on it — a local restore would be undone by the next snapshot. The file
 * goes, byte for byte as picked, to the server's own importer: a Ticket Box export to
 * `POST /video/restore/ticket-box` (the web's route), the app's backup file to
 * `POST /video/sync/backup`, a Trakt export archive to `POST /video/restore/trakt` with the mode
 * the user picked (D-045). The job is polled while the app is on screen, and its end is
 * followed by a pull, whatever its report says: the phone already holds only the server's state
 * and the commands it pushed, so a skipped entry costs it nothing. These are the pure rules.
 */

/** The job's kind on the Ticket Box route; a route only ever answers its own. */
const val TICKET_BOX_JOB_KIND = "ticket_box"

/** The job's kind on the Trakt route. */
const val TRAKT_JOB_KIND = "trakt"

/** Which of the server's three importers a file goes to. [wire] is the job's `kind`. */
enum class ServerRestoreKind(val wire: String) {
    TICKET_BOX(TICKET_BOX_JOB_KIND),
    SOFALOG(BACKUP_JOB_KIND),
    TRAKT(TRAKT_JOB_KIND),
    ;

    companion object {
        fun fromWire(value: String): ServerRestoreKind? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * A restore sent to the server and not yet followed to its end, kept in the `server_restore`
 * settings row so the poll resumes after the process dies. [priorJob] is the `started_at` of the
 * newest job of that kind the server reported before the POST (null: none), so a job seen
 * afterwards with another start is this one's — the two clocks are never compared. [accepted]:
 * the server answered the POST, or a poll has since seen the job.
 */
@Serializable
data class PendingServerRestore(
    val kind: String,
    val priorJob: String? = null,
    val accepted: Boolean = false,
)

fun encodePendingServerRestore(p: PendingServerRestore): String = serverJson.encodeToString(PendingServerRestore.serializer(), p)

/** Null for a row this build cannot read: the restore is then treated as never sent. */
fun decodePendingServerRestore(value: String?): PendingServerRestore? =
    value?.let { runCatching { serverJson.decodeFromString(PendingServerRestore.serializer(), it) }.getOrNull() }

/** Whether [job] — the route's current job, null on a 404 — is the one [pending] started. */
fun serverRestoreReached(pending: PendingServerRestore, job: RestoreJob?): Boolean =
    pending.accepted || (job != null && job.startedAt != pending.priorJob)

/** Why a restore on the server cannot start now. */
enum class ServerRestoreBlock {
    /** The phone is not linked: the file is restored on the phone instead. */
    NOT_LINKED,

    /** The link's first choice — send this phone's library, or take the server's — is not made yet. */
    FIRST_PULL_UNSETTLED,

    /** The first link's upload is still running on the server. */
    UPLOAD_PENDING,

    /** A restore sent earlier has not been followed to its end. */
    RESTORE_PENDING,

    /** A restore started before linking is still running on the phone. */
    LOCAL_RESTORE_RUNNING,
}

/** The first reason a restore on the server cannot start, or null when it can. */
fun serverRestoreBlock(
    linked: Boolean,
    firstPullSettled: Boolean,
    uploadPending: Boolean,
    restorePending: Boolean,
    localRestoreRunning: Boolean,
): ServerRestoreBlock? = when {
    !linked -> ServerRestoreBlock.NOT_LINKED
    uploadPending -> ServerRestoreBlock.UPLOAD_PENDING
    !firstPullSettled -> ServerRestoreBlock.FIRST_PULL_UNSETTLED
    restorePending -> ServerRestoreBlock.RESTORE_PENDING
    localRestoreRunning -> ServerRestoreBlock.LOCAL_RESTORE_RUNNING
    else -> null
}

fun serverRestoreBlockMessage(block: ServerRestoreBlock): String = when (block) {
    ServerRestoreBlock.NOT_LINKED -> "This phone is not linked to a server."
    ServerRestoreBlock.FIRST_PULL_UNSETTLED ->
        "Choose first what happens to this phone's library, under Settings → Server."
    ServerRestoreBlock.UPLOAD_PENDING ->
        "This phone's library is still being sent to the server. Restore once that has finished."
    ServerRestoreBlock.RESTORE_PENDING -> "A restore is already running on your server."
    ServerRestoreBlock.LOCAL_RESTORE_RUNNING -> "A restore is still running on this phone. Wait for it to finish."
}
