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

// Custom lists (D-048): all six carry `listId`, the id the creating side made up.
const val CMD_LIST_CREATE = "listCreate"
const val CMD_LIST_UPDATE = "listUpdate"
const val CMD_LIST_DELETE = "listDelete"
const val CMD_LIST_ADD = "listAdd"
const val CMD_LIST_REMOVE = "listRemove"
const val CMD_LIST_REORDER = "listReorder"

/** The four that name no title: they are about the list itself, or about every item on it. */
private val LIST_WIDE = setOf(CMD_LIST_CREATE, CMD_LIST_UPDATE, CMD_LIST_DELETE, CMD_LIST_REORDER)
private val LIST_COMMANDS = LIST_WIDE + setOf(CMD_LIST_ADD, CMD_LIST_REMOVE)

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
    // The list-wide four name no target at all; `listAdd` and `listRemove` name a movie or a show.
    CMD_LIST_CREATE to CommandKind(emptySet(), dated = true),
    CMD_LIST_UPDATE to CommandKind(emptySet(), dated = false),
    CMD_LIST_DELETE to CommandKind(emptySet(), dated = false),
    CMD_LIST_ADD to CommandKind(setOf("movie", "show"), dated = true),
    CMD_LIST_REMOVE to CommandKind(setOf("movie", "show"), dated = false),
    CMD_LIST_REORDER to CommandKind(emptySet(), dated = false),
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
    /** Empty (and absent on the wire) for the custom-list commands that name no title. */
    val target: String = "",
    /** The movie's TMDB id; for a show, season or episode target, the SHOW's. 0 (absent) with no target. */
    val tmdbId: Long = 0,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTmdbId: Long? = null,
    val at: String? = null,
    val rating: Int? = null,
    val kind: String? = null,
    // ---- custom lists (D-048)
    val listId: String? = null,
    val name: String? = null,
    val description: String? = null,
    val orderBy: String? = null,
    val order: String? = null,
    /** A `listAdd`'s place on its list, computed from the device's own rows. */
    val position: Int? = null,
    /** A `listReorder`'s items, in their new order. */
    val items: List<SyncListItem>? = null,
) {
    /**
     * What a retry holds back: every later command on the same title waits with it. A command
     * that names no title ([listWide]) answers the placeholder [NO_TITLE], which is no title.
     */
    val title: SyncTitle get() = if (listWide) NO_TITLE else SyncTitle(show = target != "movie", tmdbId = tmdbId)

    /** A custom-list command about the list itself or all of its items: it names no title. */
    val listWide: Boolean get() = type in LIST_WIDE

    /** The custom list the command is about, for the commands that have one. */
    val list: SyncList? get() = listId?.takeIf { type in LIST_COMMANDS && it.isNotEmpty() }?.let(::SyncList)

    /** Whether folding [title]'s state has to read this command: its own, and every list-wide one. */
    fun concerns(title: SyncTitle): Boolean = listWide || this.title == title
}

/** One item of a `listReorder`: a movie or a show by TMDB id. */
@Serializable
data class SyncListItem(val target: String = "", val tmdbId: Long = 0)

/** What the server holds back on a retry: a title, or a custom list (D-048). */
sealed interface SyncHold

/** A movie, or a show with everything under it — the unit the server holds back on a retry. */
data class SyncTitle(val show: Boolean, val tmdbId: Long) : SyncHold

/** A custom list by its wire id: a retry on it keeps later commands on the same list in order. */
data class SyncList(val id: String) : SyncHold

/** The title of a command that names none — how a list-wide command is filed in the outbox. */
val NO_TITLE = SyncTitle(show = false, tmdbId = 0)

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
    if (c.type in LIST_COMMANDS) listEnvelopeError(c, kind)?.let { return it }
    if (c.type in LIST_WIDE) return if (c.id.isEmpty() || c.id.length > MAX_COMMAND_ID) "id must be 1 to $MAX_COMMAND_ID characters" else null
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

/** What only a custom-list command can get wrong; the title of a `listAdd` / `listRemove` is checked with the rest. */
private fun listEnvelopeError(c: SyncCommand, kind: CommandKind): String? = when {
    !validListId(c.listId) -> "listId must be 1 to $LIST_ID_MAX characters"
    kind.dated && c.at.isNullOrEmpty() -> "at is required"
    c.type == CMD_LIST_CREATE || c.type == CMD_LIST_UPDATE -> when {
        cleanListName(c.name) == null -> "name must be 1 to $LIST_NAME_MAX characters"
        cleanListDescription(c.description) == null -> "description must be at most $LIST_DESCRIPTION_MAX characters"
        c.orderBy !in LIST_ORDER_BYS -> "orderBy must be one of ${LIST_ORDER_BYS.joinToString()}"
        c.order !in LIST_DIRECTIONS -> "order must be asc or desc"
        else -> null
    }
    c.type == CMD_LIST_ADD && c.position != null && c.position < 1 -> "position must be a positive integer"
    c.type == CMD_LIST_REORDER -> when {
        c.items == null -> "items is required"
        c.items.any { it.target != "movie" && it.target != "show" } -> "a reorder names movies and shows"
        c.items.any { it.tmdbId < 1 } -> "tmdbId must be a positive integer"
        c.items.distinct().size != c.items.size -> "an item is named twice"
        else -> null
    }
    else -> null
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

    // ---- custom lists (D-048). A list is its wire id; a title on it is a movie or a show.

    fun listCreate(list: CustomList) = SyncCommand(
        newId(), CMD_LIST_CREATE,
        listId = list.uid, name = list.name, description = list.description.ifEmpty { null },
        orderBy = list.orderBy, order = list.order, at = list.createdAt,
    )

    /** States all four: an absent description clears it. */
    fun listUpdate(list: CustomList) = SyncCommand(
        newId(), CMD_LIST_UPDATE,
        listId = list.uid, name = list.name, description = list.description.ifEmpty { null },
        orderBy = list.orderBy, order = list.order,
    )

    fun listDelete(listId: String) = SyncCommand(newId(), CMD_LIST_DELETE, listId = listId)

    /** [target] is a [SyncTarget.Movie] or a [SyncTarget.Show]; [position] the place the device gave the item. */
    fun listAdd(listId: String, target: SyncTarget, at: String, position: Int) =
        build(CMD_LIST_ADD, target, at).copy(listId = listId, position = position)

    fun listRemove(listId: String, target: SyncTarget) = build(CMD_LIST_REMOVE, target, null).copy(listId = listId)

    /** [items] in their new order, each a movie or a show. */
    fun listReorder(listId: String, items: List<SyncTitle>) = SyncCommand(
        newId(), CMD_LIST_REORDER,
        listId = listId, items = items.map { SyncListItem(if (it.show) "show" else "movie", it.tmdbId) },
    )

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

/**
 * One outbox row as the push reads it. [seq] is the queue's order. [title] is [NO_TITLE] for a
 * custom-list command that names none, and [listId] the custom list a list command is about.
 */
data class QueuedCommand(val seq: Long, val id: String, val title: SyncTitle, val body: String, val listId: String? = null) {
    /** What the command waits behind and holds back: its title, its list, or both (`listAdd`, `listRemove`). */
    val holds: Set<SyncHold> get() = setOfNotNull(title.takeIf { it != NO_TITLE }, listId?.let(::SyncList))
}

/**
 * The next request: up to [max] queued commands, oldest first, skipping every title and custom
 * list [held] back — one a request answered retry or unsupported keeps its later commands out of
 * the next, or they would run ahead of the write they were queued behind. A command passed over
 * holds back what it is about in turn, as the server's `held_back` does: a `listAdd` waiting on
 * its title keeps a later reorder of its list behind it. The server holds back within one
 * request; across requests that is the device's to do.
 */
fun nextPushChunk(queue: List<QueuedCommand>, held: Set<SyncHold>, max: Int = PUSH_BATCH): List<QueuedCommand> {
    val waiting = held.toMutableSet()
    val chunk = ArrayList<QueuedCommand>(minOf(max, queue.size))
    for (command in queue) {
        if (chunk.size >= max) break
        val holds = command.holds
        if (holds.any { it in waiting }) waiting += holds else chunk += command
    }
    return chunk
}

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
