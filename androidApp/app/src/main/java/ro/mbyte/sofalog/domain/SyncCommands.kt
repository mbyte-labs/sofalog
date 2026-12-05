package ro.mbyte.sofalog.domain

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The linked protocol's command batch, the device's half (SPEC D-040): every write a linked app
 * makes lands in its own database and, in the same transaction, in an outbox of these commands,
 * which the push sends in order to `POST /video/sync/commands`. Nothing in a command is a local id
 * (D-013): a movie and a show are their TMDB id, a season its number, an episode its own TMDB id
 * with its position beside it — TMDB renumbers. The wire is camelCase like the snapshot's; the
 * server's reader is `devicesync.Command`, and `fixtures/video-rules/sync-commands.json` holds both
 * sides to one shape.
 */

const val CMD_WATCH = "watch"
const val CMD_WATCH_DELETE = "watchDelete"
const val CMD_RATE = "rate"
const val CMD_UNRATE = "unrate"
const val CMD_WATCHLIST_ADD = "watchlistAdd"
const val CMD_WATCHLIST_REMOVE = "watchlistRemove"
const val CMD_FAVORITE_ADD = "favoriteAdd"
const val CMD_FAVORITE_REMOVE = "favoriteRemove"
const val CMD_COPY_ADD = "copyAdd"
const val CMD_COPY_REMOVE = "copyRemove"
const val CMD_DROP = "drop"
const val CMD_UNDROP = "undrop"

/** What the server needs to know about a type: the targets it may name and whether it is dated. */
private data class CommandKind(val targets: Set<String>, val dated: Boolean)

/** The server's `commandKinds`, minus `adds`, which only the server's TMDB budget reads. */
private val COMMAND_KINDS = mapOf(
    CMD_WATCH to CommandKind(setOf("movie", "episode"), dated = true),
    CMD_WATCH_DELETE to CommandKind(setOf("movie", "episode"), dated = true),
    CMD_RATE to CommandKind(setOf("movie", "show", "episode"), dated = true),
    CMD_UNRATE to CommandKind(setOf("movie", "show", "episode"), dated = false),
    CMD_WATCHLIST_ADD to CommandKind(setOf("movie", "show"), dated = true),
    CMD_WATCHLIST_REMOVE to CommandKind(setOf("movie", "show"), dated = false),
    CMD_FAVORITE_ADD to CommandKind(setOf("movie", "show"), dated = true),
    CMD_FAVORITE_REMOVE to CommandKind(setOf("movie", "show"), dated = false),
    // No `show`: a show-wide copy is sent as the rows it wrote, one command per season.
    CMD_COPY_ADD to CommandKind(setOf("movie", "season"), dated = true),
    CMD_COPY_REMOVE to CommandKind(setOf("movie", "season"), dated = false),
    CMD_DROP to CommandKind(setOf("show"), dated = true),
    CMD_UNDROP to CommandKind(setOf("show"), dated = false),
)

/**
 * One queued write, exactly as it goes on the wire. A field that does not apply is absent, never
 * null. [at] is the instant the device stamped — the row's own timestamp on the server, never
 * "now" there — and for [CMD_WATCH_DELETE] it names the watch to remove.
 */
@Serializable
data class SyncCommand(
    val id: String,
    val type: String,
    val target: String,
    /** The movie's TMDB id; for a show, season or episode target, the SHOW's. */
    val tmdbId: Long,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTmdbId: Long? = null,
    val at: String? = null,
    val rating: Int? = null,
    val kind: String? = null,
) {
    /** What a retry holds back: every later command on the same title waits with it. */
    val title: SyncTitle get() = SyncTitle(show = target != "movie", tmdbId = tmdbId)
}

/** A movie, or a show with everything under it — the unit the server holds back on a retry. */
data class SyncTitle(val show: Boolean, val tmdbId: Long)

@OptIn(ExperimentalSerializationApi::class)
val syncCommandJson = Json {
    ignoreUnknownKeys = true
    // Absent, not null: the server reads a missing field and a null one alike, but the fixture is
    // written without them, and a smaller body is the one the outbox stores.
    explicitNulls = false
    encodeDefaults = false
}

fun encodeSyncCommand(command: SyncCommand): String = syncCommandJson.encodeToString(SyncCommand.serializer(), command)

fun decodeSyncCommand(body: String): SyncCommand = syncCommandJson.decodeFromString(SyncCommand.serializer(), body)

/**
 * Why the server would refuse this command's envelope before running it, or null — the server's
 * `checkEnvelope`, so the builders below can be held to it. An unknown type is not an envelope
 * fault: the server answers it unsupported.
 */
fun syncEnvelopeError(c: SyncCommand): String? {
    val kind = COMMAND_KINDS[c.type] ?: return null
    return when {
        c.target !in kind.targets -> "a ${c.type} command cannot target \"${c.target}\""
        c.tmdbId < 1 -> "tmdbId must be a positive integer"
        c.target == "episode" && (c.season == null || c.episode == null) -> "an episode target needs season and episode"
        c.target == "season" && c.season == null -> "a season target needs season"
        (c.season ?: 0) < 0 || (c.episode ?: 0) < 0 -> "season and episode cannot be negative"
        c.episodeTmdbId != null && c.episodeTmdbId < 1 -> "episodeTmdbId must be a positive integer"
        kind.dated && c.at.isNullOrEmpty() -> "at is required"
        c.id.isEmpty() || c.id.length > MAX_COMMAND_ID -> "id must be 1 to $MAX_COMMAND_ID characters"
        else -> null
    }
}

/** Whether this build knows the type — the server's question too, answered the same way. */
fun syncCommandKnown(type: String): Boolean = type in COMMAND_KINDS

const val MAX_COMMAND_ID = 64

// ------------------------------------------------------------------ what a command is about

/** A watchable or ratable target, TMDB-addressed: a movie, or an episode of a show. */
sealed interface SyncTarget {
    data class Movie(val tmdbId: Long) : SyncTarget

    data class Show(val tmdbId: Long) : SyncTarget

    data class Season(val showTmdbId: Long, val season: Int) : SyncTarget

    /** [episodeTmdbId] is the episode's own id when the device holds one; the position is the fallback. */
    data class Episode(val showTmdbId: Long, val season: Int, val episode: Int, val episodeTmdbId: Long?) : SyncTarget
}

/** Builds commands with fresh ids. [newId] is the seam tests pin. */
class SyncCommands(private val newId: () -> String) {
    fun watch(target: SyncTarget, at: String) = build(CMD_WATCH, target, at)

    fun watchDelete(target: SyncTarget, at: String) = build(CMD_WATCH_DELETE, target, at)

    fun rate(target: SyncTarget, rating: Int, at: String) = build(CMD_RATE, target, at).copy(rating = rating)

    fun unrate(target: SyncTarget) = build(CMD_UNRATE, target, null)

    fun watchlist(target: SyncTarget, on: Boolean, at: String) =
        if (on) build(CMD_WATCHLIST_ADD, target, at) else build(CMD_WATCHLIST_REMOVE, target, null)

    fun favorite(target: SyncTarget, on: Boolean, at: String) =
        if (on) build(CMD_FAVORITE_ADD, target, at) else build(CMD_FAVORITE_REMOVE, target, null)

    fun copy(target: SyncTarget, kind: String, owned: Boolean, at: String) =
        (if (owned) build(CMD_COPY_ADD, target, at) else build(CMD_COPY_REMOVE, target, null)).copy(kind = kind)

    fun drop(showTmdbId: Long, dropped: Boolean, at: String) =
        if (dropped) build(CMD_DROP, SyncTarget.Show(showTmdbId), at) else build(CMD_UNDROP, SyncTarget.Show(showTmdbId), null)

    private fun build(type: String, target: SyncTarget, at: String?): SyncCommand {
        val id = newId()
        return when (target) {
            is SyncTarget.Movie -> SyncCommand(id, type, "movie", target.tmdbId, at = at)
            is SyncTarget.Show -> SyncCommand(id, type, "show", target.tmdbId, at = at)
            is SyncTarget.Season -> SyncCommand(id, type, "season", target.showTmdbId, season = target.season, at = at)
            is SyncTarget.Episode -> SyncCommand(
                id, type, "episode", target.showTmdbId,
                season = target.season, episode = target.episode,
                episodeTmdbId = target.episodeTmdbId?.takeIf { it > 0 }, at = at,
            )
        }
    }
}

// ------------------------------------------------------------------ the push

/** The server's five answers. */
const val PUSH_APPLIED = "applied"
const val PUSH_ALREADY_APPLIED = "alreadyApplied"
const val PUSH_REFUSED = "refused"
const val PUSH_RETRY = "retry"
const val PUSH_UNSUPPORTED = "unsupported"

/** The most commands one request may carry; the server refuses a larger batch whole. */
const val PUSH_BATCH = 100

@Serializable
data class PushResult(val id: String, val status: String, val reason: String? = null, val message: String? = null)

@Serializable
data class PushResults(val results: List<PushResult> = emptyList())

/** One outbox row as the push reads it. [seq] is the queue's order. */
data class QueuedCommand(val seq: Long, val id: String, val title: SyncTitle, val body: String)

/**
 * The next request: up to [max] queued commands, oldest first, skipping every title [held] back —
 * a title one request answered retry or unsupported keeps its later commands out of the next, or
 * they would run ahead of the write they were queued behind. The server holds titles back within
 * one request; across requests that is the device's to do.
 */
fun nextPushChunk(queue: List<QueuedCommand>, held: Set<SyncTitle>, max: Int = PUSH_BATCH): List<QueuedCommand> =
    queue.asSequence().filter { it.title !in held }.take(max).toList()

/** What one answer does to the outbox. */
data class PushSettlement(
    /** Settled for good — applied, already applied or refused: these leave the outbox. */
    val settled: List<String>,
    /** Kept, and their titles held back for the rest of this push. */
    val kept: List<QueuedCommand>,
    /** The refused ones, with what the server said, for the user. */
    val refused: List<PushResult>,
    /** How many the server did not know: it needs updating, and they stay queued. */
    val unsupported: Int,
    /** Why the kept ones wait, by command id: `clock_ahead`, `provider_unavailable`, … */
    val reasons: Map<String, String>,
)

/**
 * Reads one answer against the request it answers. A command the answer does not mention is kept,
 * as a retry would be: the server always answers every command, so a gap is a fault, and a kept
 * command is only sent again — the server answers a settled id from its record.
 */
fun settlePush(sent: List<QueuedCommand>, answer: PushResults): PushSettlement {
    val byId = answer.results.associateBy { it.id }
    val settled = mutableListOf<String>()
    val kept = mutableListOf<QueuedCommand>()
    val refused = mutableListOf<PushResult>()
    val reasons = mutableMapOf<String, String>()
    var unsupported = 0
    for (command in sent) {
        val result = byId[command.id]
        when (result?.status) {
            PUSH_APPLIED, PUSH_ALREADY_APPLIED -> settled += command.id
            PUSH_REFUSED -> {
                settled += command.id
                refused += result
            }
            PUSH_UNSUPPORTED -> {
                kept += command
                unsupported++
                reasons[command.id] = PUSH_UNSUPPORTED
            }
            else -> {
                kept += command
                reasons[command.id] = result?.reason ?: "no_answer"
            }
        }
    }
    return PushSettlement(settled, kept, refused, unsupported, reasons)
}

fun parsePushResults(body: String): PushResults = syncCommandJson.decodeFromString(PushResults.serializer(), body)

/** The request body: the stored commands verbatim, in order. */
fun pushBody(chunk: List<QueuedCommand>): String = chunk.joinToString(",", prefix = "{\"commands\":[", postfix = "]}") { it.body }
