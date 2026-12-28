package ro.mbyte.sofalog.data.server

import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ro.mbyte.sofalog.data.db.AppDatabase
import ro.mbyte.sofalog.data.db.ServerOutboxEntity
import ro.mbyte.sofalog.domain.Clock
import ro.mbyte.sofalog.domain.PushResult
import ro.mbyte.sofalog.domain.PendingUpload
import ro.mbyte.sofalog.domain.PendingServerRestore
import ro.mbyte.sofalog.domain.QueuedCommand
import ro.mbyte.sofalog.domain.RESTORE_RUNNING
import ro.mbyte.sofalog.domain.RestoreJob
import ro.mbyte.sofalog.domain.RestoreProgress
import ro.mbyte.sofalog.domain.RestoreReport
import ro.mbyte.sofalog.domain.RestoreSkip
import ro.mbyte.sofalog.domain.ServerConfig
import ro.mbyte.sofalog.domain.ServerRestoreKind
import ro.mbyte.sofalog.domain.ServerSyncKinds
import ro.mbyte.sofalog.domain.ServerTmdbLink
import ro.mbyte.sofalog.domain.SyncCommand
import ro.mbyte.sofalog.domain.SyncSnapshot
import ro.mbyte.sofalog.domain.NO_TITLE
import ro.mbyte.sofalog.domain.SyncHold
import ro.mbyte.sofalog.domain.SyncTitle
import ro.mbyte.sofalog.domain.syncCovers
import ro.mbyte.sofalog.domain.UploadVerdict
import ro.mbyte.sofalog.domain.clockSkew
import ro.mbyte.sofalog.domain.clockSkewMessage
import ro.mbyte.sofalog.domain.coveredCommands
import ro.mbyte.sofalog.domain.decodePendingServerRestore
import ro.mbyte.sofalog.domain.decodePendingUpload
import ro.mbyte.sofalog.domain.decodeServerConfig
import ro.mbyte.sofalog.domain.decodeSyncCommand
import ro.mbyte.sofalog.domain.encodePendingServerRestore
import ro.mbyte.sofalog.domain.encodePendingUpload
import ro.mbyte.sofalog.domain.encodeServerConfig
import ro.mbyte.sofalog.domain.encodeSofalogBackup
import ro.mbyte.sofalog.domain.isEmptyLibrary
import ro.mbyte.sofalog.domain.nextPushChunk
import ro.mbyte.sofalog.domain.pushBody
import ro.mbyte.sofalog.domain.sendableDuringUpload
import ro.mbyte.sofalog.domain.serverRestoreBlock
import ro.mbyte.sofalog.domain.serverRestoreBlockMessage
import ro.mbyte.sofalog.domain.serverRestoreReached
import ro.mbyte.sofalog.domain.settlePush
import ro.mbyte.sofalog.domain.syncTitles
import ro.mbyte.sofalog.domain.uploadClockBlocks
import ro.mbyte.sofalog.domain.uploadReachedServer
import ro.mbyte.sofalog.domain.uploadVerdict
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The last configuration read (`GET /video/sync/config`), while linked: the answer, why the
 * latest read failed (the previous answer is kept), and the phone's clock minus the server's at
 * the last good read — positive when the phone is ahead.
 */
data class ConfigRead(
    val config: ServerConfig? = null,
    val error: ServerException.Reason? = null,
    val clockSkew: Duration? = null,
)

/** What the Server screen shows about the push and the pull. */
data class ServerSyncStatus(
    /** Commands waiting to be sent, or sent and answered retry. */
    val pending: Int = 0,
    /** Of those, the ones the server does not know: it needs updating. */
    val unsupported: Int = 0,
    val pushing: Boolean = false,
    /** When a push last reached the server and was answered. */
    val lastPushAt: String? = null,
    /** Why the last push did not reach the server; null once one has. */
    val lastError: ServerException.Reason? = null,
    /** Commands the server refused since the app started, newest last — each one a write lost there. */
    val refused: List<PushResult> = emptyList(),
    /**
     * The phone holds a library of its own and the link's first pull has not been settled: no
     * snapshot is applied until the user chooses, since a pull replaces the phone's user state.
     */
    val awaitingFirstPull: Boolean = false,
    /** A snapshot is being fetched or applied. */
    val pulling: Boolean = false,
    /** Titles being fetched from TMDB while a snapshot is applied; null when none has to be. */
    val applying: SnapshotProgress? = null,
    /** When the server's state was last read in full, or found unchanged. */
    val lastPullAt: String? = null,
    /** The last apply left titles unwritten (TMDB was down, or the app left the screen): the next pull finishes it. */
    val pullIncomplete: Boolean = false,
    /** What the last apply skipped for good: titles or episodes TMDB no longer lists. */
    val pullSkipped: List<RestoreSkip> = emptyList(),
    /** Why the last apply stopped early, when it was not the server's fault. */
    val pullError: String? = null,
    /** The first link's upload is being sent, or the server's import of it is running. */
    val uploading: Boolean = false,
    /** How far the server's import has come, while it runs. */
    val uploadProgress: RestoreProgress? = null,
    /** The last finished upload's report. */
    val uploadReport: RestoreReport? = null,
    /** The last upload left something the server never received: send again before the first pull. */
    val uploadSendAgain: Boolean = false,
    /** Why the upload did not start, or did not finish, as a sentence. */
    val uploadError: String? = null,
)

/**
 * A file restored while linked, as the Backup & Restore pages show it: which importer it went to,
 * whether it is being sent or followed, the server's job (running, or its last report), and why it
 * did not start or could not be followed, as a sentence. Held in memory: after the process dies the
 * poll resumes from the `server_restore` row and fills it again.
 */
data class ServerRestoreStatus(
    val kind: ServerRestoreKind? = null,
    /** The push before it, the POST, or the poll is running. */
    val busy: Boolean = false,
    val job: RestoreJob? = null,
    val error: String? = null,
    /** The file was posted, or may have been: the server may be running it even when [job] is not known yet. */
    val sent: Boolean = false,
) {
    /** Something to show in place of the file picker: a restore under way, its report, or why it failed. */
    val active: Boolean get() = busy || job != null || error != null
}

/**
 * The linked app's push and pull (SPEC D-040). The push: every write made while linked is in the outbox
 * (`user_server_outbox`, filled by `VideoRepository` inside each write's transaction), and this
 * sends it, oldest first, to `POST /video/sync/commands` — when the app comes on screen and a few
 * seconds after each write while it is there. Nothing runs once the app leaves the screen.
 *
 * Unreachable is normal: a push that gets no answer is silent and nothing is retried until the
 * next write or the next return to the foreground. Applied, already applied and refused commands
 * leave the outbox; a retry or an unknown type stays, and holds its title's later commands back
 * for the rest of the push so they never run ahead of it.
 *
 * The pull runs after the push each time the app comes on screen: `GET /video/sync/snapshot`
 * with the revision last applied, and — unless the server answers that nothing changed — the
 * snapshot applied title by title ([applySnapshot]), the commands still held re-applied on top.
 * The revision is recorded only once the whole snapshot is applied exactly — no pending command
 * changed a title, and the server refused nothing meanwhile — and forgotten otherwise, and
 * whenever a push settles a refusal: a refused write changes nothing on the server, so only a full
 * snapshot corrects the phone. A pull starts only while the app is on screen. A push is never sent while a
 * snapshot is being fetched; the apply is long, and a write made meanwhile is pushed as usual —
 * which is why a command acknowledged during an apply is kept, in memory, until the apply has
 * written its title. Until the link's first pull is settled (the phone's library was empty, or
 * the user chose to take the server's) no snapshot is applied at all.
 *
 * The first link's other half is the upload ([uploadLibrary]): the phone's library goes to the
 * server's backup importer as the app's backup document, the job is polled while the app is on
 * screen, and only a report with nothing to send again settles the first pull. The queued commands
 * on titles the file names are held back until the server takes the file, then dropped: the file
 * already carries them, and a watch applied after the import would be a second row.
 *
 * A file restored while linked goes to the server too ([restoreOnServer]): the push is sent first,
 * so every write made before the restore reaches the server before it, then the file is posted as
 * picked to that kind's importer and the job polled while on screen; its end is followed by a pull.
 *
 * It also keeps the database's shadow of the link (`settings.server_linked`) in step with the
 * link itself, which lives outside the database: linking marks it and empties the device's TMDB
 * outbox (the server mirrors in that mode); unlinking clears it with the queue.
 */
class ServerSyncService(
    private val db: AppDatabase,
    private val store: ServerLinkStore,
    private val client: ServerClient,
    private val writes: SnapshotWrites,
    private val clock: Clock,
    private val scope: CoroutineScope,
    /** An on-device restore is running: the library is half one thing and half another, so none is uploaded. */
    private val restoreRunning: () -> Boolean = { false },
    /**
     * The settings rows the link owns changed — its configuration, the zone answer — so the zone
     * and the country the app runs on are read again.
     */
    private val settingsChanged: suspend () -> Unit = {},
) {
    private val outbox = db.serverOutboxDao()
    private val tmdbSync = db.tmdbSyncDao()

    /** One request at a time: a push, or the fetch of a snapshot. The apply runs outside it. */
    private val lock = Mutex()
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null

    /** The last pull's job; kept once cancelled, so the next pull waits for it to end. */
    private var puller: Job? = null

    /** Between [start] and [stop]: a pull is started only then (SPEC D-040 — no background work). */
    private var onScreen = false

    /** One pull at a time, from its fetch to the end of its apply. */
    private val pullBusy = AtomicBoolean(false)

    /** One upload at a time, from the clock check to the server's answer. */
    private val uploadBusy = AtomicBoolean(false)

    /** The poll of the server's import; runs only while on screen. */
    private var poller: Job? = null

    /** One restore at a time, from the push before it to the server's answer. */
    private val restoreBusy = AtomicBoolean(false)

    /** The poll of a restore running on the server; runs only while on screen. */
    private var restorePoller: Job? = null

    private val _restore = MutableStateFlow(ServerRestoreStatus())

    /** A file restored while linked: what the Backup & Restore pages show in place of the picker. */
    val serverRestore: StateFlow<ServerRestoreStatus> = _restore.asStateFlow()

    /** The apply in progress, if any: what the push tells it about the commands it settles. */
    @Volatile
    private var applying: ApplyWindow? = null

    private val state = MutableStateFlow(ServerSyncStatus())

    private val _config = MutableStateFlow(ConfigRead())

    /**
     * Orders the two writers of the stored configuration: a read storing its answer, and
     * [setTmdbSync] storing the switches' answer and counting it in [tmdbLinkSets].
     */
    private val configLock = Mutex()

    /** How many switch answers [setTmdbSync] has stored: a read that began before the last one keeps its link. */
    private val tmdbLinkSets = AtomicLong(0)

    /** The configuration read's outcome, for the Server screen. */
    val config: StateFlow<ConfigRead> = _config.asStateFlow()

    val status: Flow<ServerSyncStatus> =
        combine(state, outbox.observeCount(), outbox.observeUnsupported(), outbox.observeFirstPullSettled()) { s, pending, unsupported, settled ->
            s.copy(pending = pending, unsupported = unsupported, awaitingFirstPull = s.awaitingFirstPull && !settled)
        }

    // ------------------------------------------------------------------ the link's shadow

    /**
     * The link was made: the shadow row goes in, and in the same transaction the device's TMDB
     * outbox is emptied — from now on the server mirrors, and what was queued here would be sent
     * twice. The device's TMDB link and its switches stay, unseen, for when the app is unlinked.
     * The pull state starts over (a new link may be to another server), and the first pull is
     * started at once: a phone with nothing of its own takes the server's library now, and one
     * with a library is asked what to do with it.
     */
    suspend fun linked(since: String) {
        // A pull of the previous link still running would write that server's library here.
        cancelPull()
        cancelPoll()
        _restore.value = ServerRestoreStatus()
        db.withTransaction {
            outbox.markLinked(since)
            outbox.deleteAll()
            outbox.clearPullState()
            // A new link may be to another server, or another account: its answers are asked again.
            outbox.clearLinkSettings()
            tmdbSync.deleteAllSync()
        }
        _config.value = ConfigRead()
        settingsChanged()
        startPull()
    }

    /**
     * The link is gone: the shadow row goes, and the commands still queued for that server with
     * it. Returns how many were dropped — writes the server never received. The device's TMDB
     * link resumes sending from here on, with no backfill of what happened meanwhile. A pull in
     * progress is stopped first: it would otherwise go on writing the server's groups into a phone
     * that is now standalone, over the writes the message says stay on it.
     */
    suspend fun unlinked(): Int = lock.withLock {
        cancelPull()
        cancelPoll()
        db.withTransaction {
            val dropped = outbox.queue().size
            outbox.clearLinked()
            outbox.deleteAll()
            outbox.clearPullState()
            // The zone and the country go back to the phone's own settings.
            outbox.clearLinkSettings()
            dropped
        }.also {
            state.value = ServerSyncStatus()
            _restore.value = ServerRestoreStatus()
            _config.value = ConfigRead()
            settingsChanged()
        }
    }

    // ------------------------------------------------------------------ the configuration read

    /**
     * Reads the server's configuration and keeps it: on every return to the foreground, since all
     * of it can change on the server after pairing. A good answer is stored, so the zone and the
     * country it decides hold away from the server too; a failed read keeps the last good one.
     * Quiet: the Server screen shows the outcome. Returns the answer, or null.
     */
    suspend fun readConfig(): ServerConfig? {
        val link = store.read()
        val address = link.address ?: return null
        val token = link.token ?: return null
        val seen = tmdbLinkSets.get()
        val config = try {
            client.config(address, token)
        } catch (e: ServerException) {
            if (store.read().token == token) _config.update { it.copy(error = e.reason) }
            return null
        }
        // Unlinked, or linked again, while the read was out: the answer is another link's.
        if (store.read().token != token) return null
        return acceptConfig(config, seen)
    }

    /**
     * Keeps a configuration just read: published with the clocks' difference, and stored — only
     * while linked, checked in the write's own transaction. [seen] is [tmdbLinkSets] when the read
     * was sent: a switch answer stored since is newer than the read's TMDB link, which then gives
     * way to the stored one (the server may have answered the read before it applied the switch).
     * Returns the configuration as kept.
     */
    suspend fun acceptConfig(config: ServerConfig, seen: Long? = null): ServerConfig {
        val (kept, stored) = configLock.withLock {
            db.withTransaction {
                if (!outbox.linked()) return@withTransaction config to false
                val kept = if (seen != null && seen != tmdbLinkSets.get()) {
                    decodeServerConfig(outbox.config())?.let { config.copy(tmdbLink = it.tmdbLink) } ?: config
                } else {
                    config
                }
                outbox.setConfig(encodeServerConfig(kept))
                kept to true
            }.also { (published, _) ->
                // The device's own clock, not the app's [clock]: the difference is the point.
                _config.value = ConfigRead(published, null, clockSkew(config.serverTime, Instant.now()))
            }
        }
        if (stored) settingsChanged()
        return kept
    }

    /**
     * Sets the server's TMDB "keep in sync" switches from the phone (D-040): a direct request to
     * the web's own route, never a queued command — a switch flipped offline and applied days
     * later would start or stop a mirror the user had stopped thinking about. The server's rules
     * apply (one turned on backfills nothing, one turned off drops that kind's pending rows). The
     * answer is kept in the stored configuration, so the screen shows the server's state and not
     * the tap. Returns the server's link, or null when it holds none any more — the configuration
     * is read again then, so the screen says so. Throws [ServerException] when the server does not
     * answer or refuses; nothing is kept then.
     */
    suspend fun setTmdbSync(kinds: ServerSyncKinds): ServerTmdbLink? {
        val link = store.read()
        val address = link.address ?: throw ServerException(ServerException.Reason.REFUSED)
        val token = link.token ?: throw ServerException(ServerException.Reason.REFUSED)
        val answer = client.setTmdbSync(address, token, kinds)
        // Unlinked, or linked again, while the request was out: the answer is another link's.
        if (store.read().token != token) return answer
        if (answer == null) {
            readConfig()
            return null
        }
        // Under the readers' lock, and counted: a read sent before this answer was stored must
        // not put its older switches back over it.
        val stored = configLock.withLock {
            _config.update { read -> read.config?.let { read.copy(config = it.copy(tmdbLink = answer)) } ?: read }
            db.withTransaction {
                if (!outbox.linked()) return@withTransaction false
                val current = decodeServerConfig(outbox.config()) ?: return@withTransaction false
                outbox.setConfig(encodeServerConfig(current.copy(tmdbLink = answer)))
                true
            }.also { tmdbLinkSets.incrementAndGet() }
        }
        if (stored) settingsChanged()
        return answer
    }

    /**
     * Puts the shadow back in step with the stored link — at launch, and after "Delete
     * everything" has emptied every table. A link paired by a build that had no shadow is marked
     * here, the first time this build starts.
     */
    suspend fun reconcile() {
        val link = store.read()
        val linkedHere = link.address != null && link.token != null
        if (linkedHere == outbox.linked()) return
        if (linkedHere) linked(link.linkedAt ?: clock.read().now) else unlinked()
    }

    // ------------------------------------------------------------------ the push

    /** After a write that may have queued a command: pushes a few seconds later, while on screen. */
    fun kick() {
        kicks.trySend(Unit)
    }

    /** Coming on screen: pushes now, then pulls, then pushes after each kick until [stop]. */
    @Synchronized
    fun start() {
        onScreen = true
        if (worker?.isActive == true) return
        worker = scope.launch {
            readConfig()
            push()
            // An upload left unsettled when the app last left the screen is followed up first.
            if (outbox.upload() != null) startPolling()
            // So is a restore still running on the server: its end is followed by a pull.
            if (outbox.restore() != null) startRestorePolling()
            startPull()
            while (true) {
                kicks.receive()
                // A burst of writes — marking a few episodes in a row — goes as one request.
                delay(DEBOUNCE_MS)
                kicks.tryReceive()
                push()
            }
        }
    }

    /** Leaving the screen. A request in flight still settles; an apply stops between two titles and is pulled again next time. */
    @Synchronized
    fun stop() {
        onScreen = false
        worker?.cancel()
        worker = null
        puller?.cancel()
        poller?.cancel()
        restorePoller?.cancel()
    }

    /** The Server screen's "Sync now": coming on screen's steps — the configuration read, a push, then a pull. */
    fun syncNow() {
        scope.launch {
            // Coming on screen's order: the read is what clears a "couldn't reach" it left, which
            // a push and a pull that got through would otherwise leave standing.
            readConfig()
            push()
            startPull()
        }
    }

    /**
     * The link's first choice, its "discard" half: the phone's library gives way to the server's.
     * Titles only the phone holds lose their user state at this pull; writes made since linking
     * are still queued, and are re-applied on top.
     */
    fun takeServerLibrary() {
        scope.launch {
            // Not while an upload is unsettled: the commands it covers are held back on its account.
            if (outbox.upload() != null) return@launch
            outbox.settleFirstPull(clock.read().now)
            state.update { it.copy(awaitingFirstPull = false) }
            startPull()
        }
    }

    /**
     * Starts a pull while on screen; off screen (a "Sync now" whose push outlived [stop]) it does
     * nothing, and the next [start] pulls. A cancelled pull may still be ending — blocked in a TMDB
     * call that does not heed cancellation — so the new one waits for it rather than finding
     * [pullBusy] taken and giving up.
     */
    @Synchronized
    private fun startPull() {
        if (!onScreen) return
        val previous = puller
        if (previous?.isActive == true) return
        puller = scope.launch {
            previous?.join()
            pull()
        }
    }

    /**
     * A restore just ended on the server: a pull still running fetched its snapshot before the
     * restore (a fetch finds nothing while one runs), so it gives way to one that fetches now —
     * [startPull] alone would see it active and do nothing, leaving the restore unpulled. The
     * cancelled apply stops between two titles, as on [stop], and the new pull waits for it.
     */
    @Synchronized
    private fun restartPull() {
        if (!onScreen) return
        puller?.cancel()
        startPull()
    }

    /** Stops the pull in progress, if any, and waits for it to end. */
    private suspend fun cancelPull() {
        val job = synchronized(this) { puller }
        job?.cancelAndJoin()
    }

    /**
     * Sends the outbox in requests of at most a hundred, oldest first, until it is empty or holds
     * only commands on titles held back. Stops at the first request that gets no answer. Returns
     * whether every request it made was answered (false too when not linked).
     */
    suspend fun push(): Boolean = lock.withLock { pushLocked() }

    /** [push]'s body, for a caller already holding the lock. */
    private suspend fun pushLocked(): Boolean {
        val link = store.read()
        val address = link.address ?: return false
        val token = link.token ?: return false
        if (!outbox.linked()) return false
        // Titles and custom lists (D-048): a retry on either keeps its later commands in order.
        val held = mutableSetOf<SyncHold>()
        var reached = true
        state.update { it.copy(pushing = true) }
        try {
            while (true) {
                val chunk = nextPushChunk(sendable(), held)
                if (chunk.isEmpty()) break
                // A request and its settling are one step: leaving the screen must not split them.
                // Split anyway (the process dies), the commands are sent again and the server
                // answers each settled id from its record.
                val settlement = withContext(NonCancellable) {
                    val answer = try {
                        client.pushCommands(address, token, pushBody(chunk))
                    } catch (e: ServerException) {
                        state.update { it.copy(lastError = e.reason) }
                        reached = false
                        return@withContext null
                    }
                    settlePush(chunk, answer).also { settled ->
                        // An apply in progress keeps what the server just acknowledged until it has
                        // written that title — told BEFORE the rows leave the outbox, so the apply
                        // never reads a title with the command in neither place.
                        applying?.acknowledged(chunk, settled.settled.toSet() - settled.refused.map { it.id }.toSet())
                        // A refused write changed nothing on the server, so its revision did not move
                        // either: only a full snapshot takes the write back off the phone.
                        if (settled.refused.isNotEmpty()) applying?.refused()
                        db.withTransaction {
                            if (settled.settled.isNotEmpty()) outbox.settle(settled.settled)
                            settled.reasons.forEach { (id, reason) -> outbox.note(id, reason) }
                            if (settled.refused.isNotEmpty()) outbox.clearRevision()
                        }
                    }
                } ?: break
                held += settlement.kept.flatMap { it.holds }
                state.update {
                    it.copy(
                        lastPushAt = clock.read().now,
                        lastError = null,
                        refused = (it.refused + settlement.refused).takeLast(MAX_REFUSALS_SHOWN),
                    )
                }
            }
        } finally {
            state.update { it.copy(pushing = false) }
        }
        return reached
    }

    /**
     * The queue less what an upload not yet taken by the server holds back: the commands it covers
     * travel in the file, and pushed as well they would apply after the import — a watch twice; and
     * later commands on those titles wait with them, so they never overtake a covered one that has
     * to go after all ([sendableDuringUpload]).
     */
    private suspend fun sendable(): List<QueuedCommand> =
        sendableDuringUpload(decodePendingUpload(outbox.upload()), outbox.queue().map { it.queued() })

    private fun ServerOutboxEntity.queued() = QueuedCommand(seq, commandId, SyncTitle(titleShow, tmdbId), body, listId)

    // ------------------------------------------------------------------ the first link's upload

    /**
     * The link's first choice, its "upload" half: the phone's library is sent to the server's
     * backup importer, which makes every title the file names the file's and leaves the others
     * alone. The first pull waits for the job's report.
     */
    fun uploadLibrary() {
        scope.launch {
            if (!uploadBusy.compareAndSet(false, true)) return@launch
            try {
                if (lock.withLock { sendLibrary() }) startPolling()
            } finally {
                uploadBusy.set(false)
            }
        }
    }

    /**
     * Builds the backup document and posts it, under the push's lock so no push runs between the
     * two: the queued commands the file covers are recorded in the same transaction as the read,
     * held back from the push until the server answers, and dropped once it has taken the file.
     * Returns whether there is a job to poll.
     */
    private suspend fun sendLibrary(): Boolean {
        val link = store.read()
        val address = link.address ?: return false
        val token = link.token ?: return false
        if (!outbox.linked() || outbox.firstPullSettled()) return false
        // One already sent whose fate is unknown (no answer last time): ask about it, never send twice.
        if (outbox.upload() != null) return true
        if (restoreRunning()) {
            uploadFailed("A restore is running on this phone. Send the library once it has finished.")
            return false
        }
        state.update { it.copy(uploading = true, uploadProgress = null, uploadReport = null, uploadSendAgain = false, uploadError = null) }
        // The clocks first: an entry stamped ahead of the server's clock is skipped, and a file
        // that wins per title then removes it from the server — and, at the pull, from the phone.
        val prior = try {
            val seen = tmdbLinkSets.get()
            val config = client.config(address, token)
            acceptConfig(config, seen)
            val skew = clockSkew(config.serverTime, Instant.now())
            if (uploadClockBlocks(skew)) {
                uploadFailed("${clockSkewMessage(skew!!)} Set the clock right before sending, or the newest entries would be left out.")
                return false
            }
            client.backupImport(address, token)?.startedAt
        } catch (e: ServerException) {
            uploadFailed(uploadErrorMessage(e.reason))
            return false
        }
        val (document, pending) = writes.inTransaction {
            val document = writes.localLibrary()
            val covered = coveredCommands(document.syncCovers(), outbox.queue().map { it.queued() })
            val pending = PendingUpload(priorJob = prior, covered = covered)
            outbox.setUpload(encodePendingUpload(pending))
            document to pending
        }
        val job = try {
            withContext(NonCancellable) { client.startBackupImport(address, token, encodeSofalogBackup(document)) }
        } catch (e: ServerException) {
            if (e.reason == ServerException.Reason.UNREACHABLE) {
                // No answer: the file may have arrived all the same. The poll asks the server.
                return true
            }
            // The server answered, and did not take the file: the commands it covered may go after all.
            outbox.clearUpload()
            uploadFailed(uploadErrorMessage(e.reason))
            kick()
            return false
        }
        db.withTransaction {
            outbox.deleteSeqs(pending.covered)
            outbox.setUpload(encodePendingUpload(pending.copy(covered = emptyList(), accepted = true)))
        }
        state.update { it.copy(uploadProgress = job.progress) }
        return true
    }

    /** Follows the server's import while on screen. */
    @Synchronized
    private fun startPolling() {
        if (!onScreen) return
        val previous = poller
        if (previous?.isActive == true) return
        poller = scope.launch {
            previous?.join()
            pollUpload()
        }
    }

    /** Stops both polls — the first link's upload and a restore's — and waits for them to end. */
    private suspend fun cancelPoll() {
        val jobs = synchronized(this) { listOfNotNull(poller, restorePoller) }
        jobs.forEach { it.cancelAndJoin() }
    }

    /**
     * Reads the job until it ends, then settles the upload: with nothing to send again the first
     * pull is settled and started; otherwise the gate stays shut and the card offers to send again.
     * An unanswered read stops quietly — the next return to the screen asks again.
     */
    private suspend fun pollUpload() {
        state.update { it.copy(uploading = true) }
        try {
            while (true) {
                val raw = outbox.upload() ?: return
                val pending = decodePendingUpload(raw) ?: run {
                    outbox.clearUpload()
                    return
                }
                val link = store.read()
                val address = link.address ?: return
                val token = link.token ?: return
                val job = try {
                    client.backupImport(address, token)
                } catch (e: ServerException) {
                    state.update {
                        it.copy(uploadError = "Couldn't reach the server to see how the upload went. It is checked again when you come back, or when you tap Send.")
                    }
                    return
                }
                if (!uploadReachedServer(pending, job)) {
                    outbox.clearUpload()
                    uploadFailed("The library did not reach the server. Send it again.")
                    kick()
                    return
                }
                if (!pending.accepted) {
                    db.withTransaction {
                        outbox.deleteSeqs(pending.covered)
                        outbox.setUpload(encodePendingUpload(pending.copy(covered = emptyList(), accepted = true)))
                    }
                }
                if (job == null) {
                    // Taken, then lost: the server restarted mid-import. What it wrote stays, and a
                    // second send replaces rather than duplicates.
                    outbox.clearUpload()
                    uploadFailed("The server restarted before the upload finished. Send it again — that is safe.")
                    return
                }
                when (uploadVerdict(job)) {
                    UploadVerdict.RUNNING -> {
                        state.update { it.copy(uploadProgress = job.progress, uploadError = null) }
                        delay(POLL_MS)
                    }
                    UploadVerdict.SEND_AGAIN -> {
                        outbox.clearUpload()
                        state.update {
                            it.copy(uploadReport = job.report, uploadSendAgain = true, uploadError = job.error, uploadProgress = null)
                        }
                        return
                    }
                    UploadVerdict.SETTLED -> {
                        db.withTransaction {
                            outbox.clearUpload()
                            outbox.settleFirstPull(clock.read().now)
                        }
                        state.update {
                            it.copy(uploadReport = job.report, uploadSendAgain = false, uploadError = null, uploadProgress = null, awaitingFirstPull = false)
                        }
                        startPull()
                        return
                    }
                }
            }
        } finally {
            state.update { it.copy(uploading = false) }
        }
    }

    private fun uploadFailed(message: String) {
        state.update { it.copy(uploading = false, uploadProgress = null, uploadSendAgain = true, uploadError = message) }
    }

    private fun uploadErrorMessage(reason: ServerException.Reason): String = when (reason) {
        ServerException.Reason.UNREACHABLE -> "Couldn't reach the server. Try again when it is reachable."
        ServerException.Reason.CONFLICT ->
            "The server is already importing a file for your account. Wait for it to finish, then send again."
        ServerException.Reason.UNAUTHORIZED -> "The server no longer accepts this phone. Unlink and pair again."
        else -> "The server did not take the library. Is it up to date?"
    }

    // ------------------------------------------------------------------ a restore while linked

    /**
     * Restores a file on the server while linked (D-040): the server is the copy of record, and a
     * restore on the phone would be undone by the next snapshot. [file] is the picked file's bytes,
     * posted unchanged to [kind]'s importer, so the server's checks read exactly what the phone
     * previewed. The outcome is published on [serverRestore]. [overwrite] is a Trakt export's
     * "replace my whole library" (D-045): the server deletes its library before it imports.
     */
    fun restoreOnServer(kind: ServerRestoreKind, file: ByteArray, overwrite: Boolean = false) {
        scope.launch {
            if (!restoreBusy.compareAndSet(false, true)) return@launch
            try {
                if (lock.withLock { sendRestore(kind, file, overwrite) }) startRestorePolling()
            } finally {
                restoreBusy.set(false)
            }
        }
    }

    /**
     * The push first, under the same lock as the POST: every write made before the restore reaches
     * the server before it, as on the phone a restore applies on top of what is already there. A
     * command the push leaves queued (one the server does not know yet, or answered retry) goes
     * after the import, as it would have anyway. Returns whether there is a job to poll.
     */
    private suspend fun sendRestore(kind: ServerRestoreKind, file: ByteArray, overwrite: Boolean): Boolean {
        val link = store.read()
        val address = link.address ?: return false
        val token = link.token ?: return false
        val block = serverRestoreBlock(
            linked = outbox.linked(),
            firstPullSettled = outbox.firstPullSettled(),
            uploadPending = outbox.upload() != null,
            restorePending = outbox.restore() != null,
            localRestoreRunning = restoreRunning(),
        )
        if (block != null) {
            restoreFailed(kind, serverRestoreBlockMessage(block))
            return false
        }
        _restore.value = ServerRestoreStatus(kind, busy = true)
        if (!pushLocked()) {
            // Linked with an address and a token (checked above): false means a request failed, and
            // the push left its reason — a revoked token is not an unreachable server.
            restoreFailed(kind, restoreErrorMessage(state.value.lastError ?: ServerException.Reason.UNREACHABLE))
            return false
        }
        val prior = try {
            if (kind == ServerRestoreKind.SOFALOG) {
                // An entry stamped ahead of the server's clock is skipped, and the file winning per
                // title, read as absent: the backup file's own rule (a Ticket Box file was stamped
                // by another app, and the server takes it as the web does).
                val seen = tmdbLinkSets.get()
                val config = client.config(address, token)
                acceptConfig(config, seen)
                val skew = clockSkew(config.serverTime, Instant.now())
                if (uploadClockBlocks(skew)) {
                    restoreFailed(kind, "${clockSkewMessage(skew!!)} Set the clock right before restoring, or the newest entries would be left out.")
                    return false
                }
            }
            client.importJob(address, token, kind)?.startedAt
        } catch (e: ServerException) {
            restoreFailed(kind, restoreErrorMessage(e.reason))
            return false
        }
        val pending = PendingServerRestore(kind = kind.wire, priorJob = prior)
        outbox.setRestore(encodePendingServerRestore(pending))
        _restore.update { it.copy(sent = true) }
        val job = try {
            withContext(NonCancellable) { client.startImport(address, token, kind, file, overwrite) }
        } catch (e: ServerException) {
            // No answer: the file may have arrived all the same. The poll asks the server.
            if (e.reason == ServerException.Reason.UNREACHABLE) return true
            outbox.clearRestore()
            // A server from before the Trakt restore has no such route, and says so as a refusal.
            val message = if (kind == ServerRestoreKind.TRAKT && e.reason == ServerException.Reason.REFUSED) {
                "The server did not take the export. Is it up to date?"
            } else {
                restoreErrorMessage(e.reason)
            }
            restoreFailed(kind, message)
            return false
        }
        outbox.setRestore(encodePendingServerRestore(pending.copy(accepted = true)))
        _restore.update { it.copy(job = job) }
        return true
    }

    /** The page put the last restore's report away. Nothing changes while one is still followed. */
    fun dismissServerRestore() {
        _restore.update { if (it.busy) it else ServerRestoreStatus() }
    }

    @Synchronized
    private fun startRestorePolling() {
        if (!onScreen) return
        val previous = restorePoller
        if (previous?.isActive == true) return
        restorePoller = scope.launch {
            previous?.join()
            pollRestore()
        }
    }

    /**
     * Reads the job until it ends, then pulls — whatever the report says: the phone holds only the
     * server's state and what it pushed, so nothing the server skipped is lost by pulling. An
     * unanswered read stops quietly; the next return to the screen asks again.
     */
    private suspend fun pollRestore() {
        _restore.update { it.copy(busy = true, sent = true) }
        try {
            while (true) {
                val pending = decodePendingServerRestore(outbox.restore()) ?: run {
                    outbox.clearRestore()
                    return
                }
                val kind = ServerRestoreKind.fromWire(pending.kind) ?: run {
                    outbox.clearRestore()
                    return
                }
                val link = store.read()
                val address = link.address ?: return
                val token = link.token ?: return
                val job = try {
                    client.importJob(address, token, kind)
                } catch (e: ServerException) {
                    _restore.update {
                        it.copy(kind = kind, error = "Couldn't reach the server to see how the restore went. It is checked again when you come back.")
                    }
                    return
                }
                if (!serverRestoreReached(pending, job)) {
                    outbox.clearRestore()
                    restoreFailed(kind, "The file did not reach the server. Restore it again.")
                    return
                }
                if (!pending.accepted) outbox.setRestore(encodePendingServerRestore(pending.copy(accepted = true)))
                if (job == null) {
                    // Taken, then lost: the server restarted mid-import. What it wrote stays, and
                    // the same file again replaces rather than duplicates.
                    outbox.clearRestore()
                    restoreFailed(kind, "The server restarted before the restore finished. Restore the file again — that is safe.", sent = true)
                    restartPull()
                    return
                }
                if (job.state == RESTORE_RUNNING) {
                    _restore.update { it.copy(kind = kind, job = job, error = null) }
                    delay(POLL_MS)
                    continue
                }
                outbox.clearRestore()
                _restore.value = ServerRestoreStatus(kind, job = job, sent = true)
                restartPull()
                return
            }
        } finally {
            _restore.update { it.copy(busy = false) }
        }
    }

    private fun restoreFailed(kind: ServerRestoreKind, message: String, sent: Boolean = false) {
        _restore.value = ServerRestoreStatus(kind, busy = false, job = null, error = message, sent = sent)
    }

    private fun restoreErrorMessage(reason: ServerException.Reason): String = when (reason) {
        ServerException.Reason.UNREACHABLE -> "Couldn't reach the server. Restore the file when it is reachable."
        ServerException.Reason.CONFLICT ->
            "The server is already importing a file for your account. Wait for it to finish, then restore again."
        ServerException.Reason.UNAUTHORIZED -> "The server no longer accepts this phone. Unlink and pair again."
        else -> "The server did not take the file."
    }

    // ------------------------------------------------------------------ the pull

    /**
     * Fetches the snapshot and applies it. Silent when the server cannot be reached, like the push;
     * a snapshot unchanged since the last apply costs one request and nothing else.
     */
    suspend fun pull() {
        if (!pullBusy.compareAndSet(false, true)) return
        try {
            val (snapshot, window) = lock.withLock { fetch() } ?: return
            try {
                val outcome = applySnapshot(snapshot, writes, Pending(window)) { progress -> state.update { it.copy(applying = progress) } }
                // The window is read inside the transaction: a push tells it of a refusal before its
                // own transaction forgets the revision, so the two cannot interleave wrongly.
                db.withTransaction {
                    // Unlinked meanwhile: the revision belongs to a link that is gone.
                    if (outbox.linked()) {
                        if (outcome.complete && outcome.exact && !window.sawRefusal()) {
                            outbox.setRevision(snapshot.revision)
                        } else {
                            outbox.clearRevision()
                        }
                    }
                }
                state.update {
                    it.copy(
                        lastPullAt = clock.read().now,
                        pullIncomplete = !outcome.complete,
                        pullSkipped = outcome.skipped,
                        pullError = outcome.error,
                    )
                }
            } finally {
                applying = null
            }
        } finally {
            pullBusy.set(false)
            state.update { it.copy(pulling = false, applying = null) }
        }
    }

    /** The fetch half, under the push's lock. Null when there is nothing to apply. */
    private suspend fun fetch(): Pair<SyncSnapshot, ApplyWindow>? {
        val link = store.read()
        val address = link.address ?: return null
        val token = link.token ?: return null
        if (!outbox.linked()) return null
        // A restore is running on the server: its snapshot would be half the file's. Its end pulls.
        if (outbox.restore() != null) return null
        if (!outbox.firstPullSettled()) {
            // The phone's library is on its way to the server: the pull waits for the import's report.
            if (outbox.upload() != null) {
                state.update { it.copy(awaitingFirstPull = true) }
                return null
            }
            // Nothing on the phone to lose: the server's library is simply taken.
            if (!writes.localLibrary().isEmptyLibrary()) {
                state.update { it.copy(awaitingFirstPull = true) }
                return null
            }
            outbox.settleFirstPull(clock.read().now)
        }
        state.update { it.copy(pulling = true, awaitingFirstPull = false) }
        val snapshot = try {
            client.snapshot(address, token, outbox.revision())
        } catch (e: ServerException) {
            state.update { it.copy(lastError = e.reason) }
            return null
        }
        if (snapshot == null) {
            state.update { it.copy(lastError = null, lastPullAt = clock.read().now, pullIncomplete = false) }
            return null
        }
        state.update { it.copy(lastError = null) }
        // Forgotten before the apply's first write: one cut short (leaving the screen, the process
        // dying) has rewritten some titles, so the old revision no longer names what the phone
        // holds — and should the server's state hash return to it, a 204 would keep the half-apply.
        // A complete, exact apply records the new one at its end.
        outbox.clearRevision()
        return snapshot to ApplyWindow().also { applying = it }
    }

    /** The commands an apply re-applies on top of its snapshot: the queue, plus those acknowledged since the fetch. */
    private inner class Pending(private val window: ApplyWindow) : PendingCommands {
        override suspend fun all(): List<SyncCommand> = merge(window.acknowledged(), outbox.queue())

        /** The title's own, and every list-wide command (filed under [NO_TITLE]) — the query's rule and the window's alike. */
        override suspend fun forTitle(title: SyncTitle): List<SyncCommand> =
            merge(window.acknowledged().filter { it.title == title || it.title == NO_TITLE }, outbox.queueFor(title.show, title.tmdbId))

        override fun written(title: SyncTitle) = window.written(title)

        /** Oldest first by queue order, each command once: one may be in both while the push settles it. */
        private fun merge(acknowledged: List<QueuedCommand>, queued: List<ServerOutboxEntity>): List<SyncCommand> =
            (acknowledged + queued.map { it.queued() })
                .distinctBy { it.id }
                .sortedBy { it.seq }
                .mapNotNull { runCatching { decodeSyncCommand(it.body) }.getOrNull() }
    }

    private companion object {
        const val DEBOUNCE_MS = 3_000L
        const val POLL_MS = 2_000L
        const val MAX_REFUSALS_SHOWN = 20
    }
}

/**
 * What one apply must not lose to a push running beside it: a command the server acknowledged
 * after the snapshot was fetched is in neither the snapshot nor the outbox, so it is kept here
 * until the apply has written its title, then re-applied on top like a queued one. A title the
 * apply has already written took the write like any local write and needs nothing. A custom-list
 * command that names no title (D-048) is kept for the whole apply: every title still to be
 * written, and the lists themselves, read it.
 */
private class ApplyWindow {
    private val written = HashSet<SyncTitle>()
    private val acknowledged = LinkedHashMap<String, QueuedCommand>()
    private var refused = false

    /** The server refused a command during this apply: the phone may hold a write the snapshot cannot take back. */
    @Synchronized
    fun refused() {
        refused = true
    }

    @Synchronized
    fun sawRefusal(): Boolean = refused

    @Synchronized
    fun acknowledged(sent: List<QueuedCommand>, ids: Set<String>) {
        sent.filter { it.id in ids && it.title !in written }.forEach { acknowledged[it.id] = it }
    }

    @Synchronized
    fun acknowledged(): List<QueuedCommand> = acknowledged.values.toList()

    @Synchronized
    fun written(title: SyncTitle) {
        written += title
        acknowledged.values.removeAll { it.title == title }
    }
}
