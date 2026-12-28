package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Duration
import kotlin.math.abs

/*
 * The first link's upload (SPEC D-040): the phone's library goes to the server's backup importer
 * (`POST /video/sync/backup`) as the app's own backup document, the job is polled
 * (`GET /video/sync/backup`), and only a report with nothing to send again settles the link's
 * first pull. These are the pure rules of that: reading the server's job, the clock gate, which
 * queued commands the file covers, and the state kept while the upload is unsettled.
 */

/** A file entry stamped further ahead of the server's clock than this is skipped (`future_timestamp`). */
val UPLOAD_CLOCK_TOLERANCE: Duration = Duration.ofMinutes(10)

/**
 * The skips that mean "the server never got this title — send again", never "it is gone": the
 * pull that follows drops everything the snapshot does not name, so with any of these the app
 * uploads again later instead of pulling.
 */
val UPLOAD_RESEND_REASONS: Set<String> = setOf(
    SKIP_MOVIE_UNAVAILABLE,
    SKIP_SHOW_UNAVAILABLE,
    SKIP_PROVIDER_UNAVAILABLE,
    SKIP_NOT_LISTED_YET,
)

/** The job's kind on the backup route; a route only ever answers its own. */
const val BACKUP_JOB_KIND = "sofalog_backup"

/**
 * The clocks disagree too much to upload: an entry the phone stamped would be ahead of the
 * server's clock and skipped, and the file winning per title, read as absent. Whichever side is
 * wrong, the app says so and does not start. [skew] is phone minus server (positive: the phone is
 * ahead); null — no server time to compare with — does not block.
 */
fun uploadClockBlocks(skew: Duration?): Boolean = skew != null && abs(skew.seconds) > UPLOAD_CLOCK_TOLERANCE.seconds

fun clockSkewMessage(skew: Duration): String {
    val minutes = abs(skew.toMinutes())
    val amount = if (minutes == 1L) "1 minute" else "$minutes minutes"
    return if (skew.isNegative) "This phone's clock is $amount behind the server's." else "This phone's clock is $amount ahead of the server's."
}

/** The titles a backup document names: the ones the server's import replaces with the file's state. */
fun SofalogBackup.syncTitles(): Set<SyncTitle> =
    movies.mapNotNull { m -> m.tmdbId?.let { SyncTitle(show = false, tmdbId = it) } }.toSet() +
        shows.mapNotNull { s -> s.tmdbId?.let { SyncTitle(show = true, tmdbId = it) } }

/**
 * What a backup document covers (D-048 added the lists): the titles it names, and its custom
 * lists — the import creates or overwrites each by id, and leaves one the file does not name alone.
 */
fun SofalogBackup.syncCovers(): Set<SyncHold> =
    syncTitles() + lists.orEmpty().mapNotNull { l -> l.id?.let(::SyncList) }

/**
 * The queued commands the file makes redundant: every command on a title the file names. The
 * import makes such a title the file's, which already carries the command's effect; applied after
 * the import — the server answers every command `import_running` until it ends — a `watch` would
 * insert a second row, since a dated watch always inserts. A command on a title the file does not
 * name (a movie whose every watch was removed, say) is not covered: the import leaves that title
 * alone, so only the command can carry the change.
 *
 * A custom-list command (D-048) is judged by its title when it has one — `listAdd`, `listRemove`:
 * the file states that title's places — and by its list otherwise: a create, an update or a
 * reorder of a list the file names is in the file, while the deletion of a list is never covered,
 * since the file cannot name what is gone.
 */
fun coveredCommands(covers: Set<SyncHold>, queue: List<QueuedCommand>): List<Long> =
    queue.filter { c -> if (c.title != NO_TITLE) c.title in covers else c.listId?.let { SyncList(it) in covers } == true }.map { it.seq }

/**
 * The queue the push may send while [pending] is unsettled. Until the server takes the file, every
 * command on a title a covered command is on waits — the covered ones and those queued after the
 * file was built alike: if the file never arrived the covered ones go after all, and a later
 * command sent first would apply out of order (a watch delete before its watch, which then stays).
 * Taken, the covered ones are gone and the rest go after the import. Nothing is held once accepted.
 */
fun sendableDuringUpload(pending: PendingUpload?, queue: List<QueuedCommand>): List<QueuedCommand> {
    if (pending == null || pending.accepted || pending.covered.isEmpty()) return queue
    val covered = pending.covered.toSet()
    // A title, or a custom list: a later command on either waits with the covered one.
    val held = queue.filter { it.seq in covered }.flatMap { it.holds }.toSet()
    return queue.filter { c -> c.seq !in covered && c.holds.none { it in held } }
}

/**
 * The upload while it is unsettled, kept in the `server_upload` settings row. Until the server
 * answers the POST, [accepted] is false and [covered] names the queued commands the file carries,
 * which the push holds back: deleted once the server takes the file, sendable again if it did not.
 * [priorJob] is the `started_at` of the newest backup job the server reported before the POST
 * (null: none), so a job seen afterwards with another start is this upload's — the two clocks are
 * never compared.
 */
@Serializable
data class PendingUpload(
    val priorJob: String? = null,
    val covered: List<Long> = emptyList(),
    val accepted: Boolean = false,
)

fun encodePendingUpload(p: PendingUpload): String = serverJson.encodeToString(PendingUpload.serializer(), p)

/** Null for a row this build cannot read: the upload is then treated as never sent. */
fun decodePendingUpload(value: String?): PendingUpload? =
    value?.let { runCatching { serverJson.decodeFromString(PendingUpload.serializer(), it) }.getOrNull() }

/** Whether [job] — the backup route's current job, null on a 404 — is the one [pending] started. */
fun uploadReachedServer(pending: PendingUpload, job: RestoreJob?): Boolean =
    pending.accepted || (job != null && job.startedAt != pending.priorJob)

/** What a finished upload means for the link's first pull. */
enum class UploadVerdict {
    /** Still running: poll again. */
    RUNNING,

    /** Done, and every title the phone named reached the server (or is gone from TMDB for good): pull. */
    SETTLED,

    /** Done or failed with something the server never received: send again, do not pull. */
    SEND_AGAIN,
}

fun uploadVerdict(job: RestoreJob): UploadVerdict = when {
    job.state == RESTORE_RUNNING -> UploadVerdict.RUNNING
    job.state != RESTORE_DONE -> UploadVerdict.SEND_AGAIN
    uploadNeedsResend(job.report) -> UploadVerdict.SEND_AGAIN
    else -> UploadVerdict.SETTLED
}

/**
 * Whether the report holds a skip the server would take on a second send. The counts by reason
 * cover every skip; the listed entries (at most 200) are the fallback for a report without them.
 */
fun uploadNeedsResend(report: RestoreReport): Boolean =
    UPLOAD_RESEND_REASONS.any { (report.skippedByReason[it] ?: 0) > 0 } ||
        report.skipped.any { it.reason in UPLOAD_RESEND_REASONS }

/** How many entries a report skipped for a reason a second send could cure. */
fun uploadResendCount(report: RestoreReport): Int {
    val counted = UPLOAD_RESEND_REASONS.sumOf { report.skippedByReason[it] ?: 0 }
    return if (counted > 0) counted else report.skipped.count { it.reason in UPLOAD_RESEND_REASONS }
}

// ------------------------------------------------------------------ the server's job

@Serializable
private data class WireJob(
    val kind: String,
    val state: String,
    @SerialName("started_at") val startedAt: String,
    @SerialName("finished_at") val finishedAt: String? = null,
    val progress: WireProgress,
    val report: WireReport,
    val error: WireError? = null,
)

@Serializable
private data class WireProgress(
    @SerialName("groups_total") val groupsTotal: Int,
    @SerialName("groups_done") val groupsDone: Int,
    val current: WireCurrent? = null,
)

@Serializable
private data class WireCurrent(val type: String, @SerialName("tmdb_id") val tmdbId: Long, val title: String? = null)

@Serializable
private data class WireReport(
    @SerialName("movies_total") val moviesTotal: Int = 0,
    @SerialName("shows_total") val showsTotal: Int = 0,
    @SerialName("movies_materialised") val moviesMaterialised: Int = 0,
    @SerialName("shows_materialised") val showsMaterialised: Int = 0,
    @SerialName("history_inserted") val historyInserted: Int = 0,
    @SerialName("history_replaced") val historyReplaced: Int = 0,
    @SerialName("ratings_upserted") val ratingsUpserted: Int = 0,
    @SerialName("watchlist_inserted") val watchlistInserted: Int = 0,
    @SerialName("favorites_inserted") val favoritesInserted: Int = 0,
    @SerialName("copies_inserted") val copiesInserted: Int = 0,
    @SerialName("lists_upserted") val listsUpserted: Int = 0,
    @SerialName("list_items_inserted") val listItemsInserted: Int = 0,
    @SerialName("shows_dropped") val showsDropped: Int = 0,
    @SerialName("skipped_total") val skippedTotal: Int = 0,
    @SerialName("skipped_by_reason") val skippedByReason: Map<String, Int> = emptyMap(),
    val skipped: List<WireSkip> = emptyList(),
)

@Serializable
private data class WireSkip(
    val kind: String,
    val type: String? = null,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("show_tmdb_id") val showTmdbId: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val reason: String,
    val title: String? = null,
    val hint: String? = null,
    @SerialName("tmdb_last_episode") val tmdbLastEpisode: Int? = null,
)

@Serializable
private data class WireError(val code: String, val message: String)

/**
 * Reads a server import route's `RestoreJob` into the device's own job, so the report renders with
 * the on-device restore's labels. Throws on a body that is not a job of [kind] — the backup route's
 * `sofalog_backup` unless told otherwise; the Ticket Box route answers `ticket_box`.
 */
fun parseServerRestoreJob(body: String, kind: String = BACKUP_JOB_KIND): RestoreJob {
    val w = serverJson.decodeFromString(WireJob.serializer(), body)
    require(w.kind == kind) { "not a $kind job" }
    val r = w.report
    return RestoreJob(
        state = w.state,
        startedAt = w.startedAt,
        finishedAt = w.finishedAt,
        progress = RestoreProgress(
            groupsTotal = w.progress.groupsTotal,
            groupsDone = w.progress.groupsDone,
            current = w.progress.current?.let { RestoreCurrent(it.type, it.tmdbId, it.title) },
        ),
        report = RestoreReport(
            moviesTotal = r.moviesTotal,
            showsTotal = r.showsTotal,
            moviesMaterialised = r.moviesMaterialised,
            showsMaterialised = r.showsMaterialised,
            historyInserted = r.historyInserted,
            historyReplaced = r.historyReplaced,
            ratingsUpserted = r.ratingsUpserted,
            watchlistInserted = r.watchlistInserted,
            favoritesInserted = r.favoritesInserted,
            copiesInserted = r.copiesInserted,
            listsUpserted = r.listsUpserted,
            listItemsInserted = r.listItemsInserted,
            showsDropped = r.showsDropped,
            skippedTotal = r.skippedTotal,
            skipped = r.skipped.map { RestoreSkip(it.kind, it.type, it.tmdbId, it.showTmdbId, it.season, it.episode, it.reason, it.title, it.hint, it.tmdbLastEpisode) },
            skippedByReason = r.skippedByReason,
        ),
        error = w.error?.let {
            when (it.code) {
                "cancelled" -> RESTORE_CANCELLED_MESSAGE
                "internal" -> RESTORE_INTERNAL_MESSAGE
                else -> it.message
            }
        },
    )
}
