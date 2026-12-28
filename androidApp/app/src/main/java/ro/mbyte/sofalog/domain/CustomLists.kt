package ro.mbyte.sofalog.domain

/*
 * Custom lists (SPEC D-048): the user's own named lists of movies and shows, each with one stored
 * order. These are the pure rules both sides share — what a list may be called, how its items are
 * ordered, and what a new item's or a reorder's positions are. The server's twins are
 * `lists/service_custom.go` and `lists/store_custom.go`; the wire is described in the
 * android-and-sync skill ("Custom lists on the wire").
 */

const val LIST_ORDER_TITLE = "title"
const val LIST_ORDER_RATING = "rating"
const val LIST_ORDER_ADDED = "added"
const val LIST_ORDER_CUSTOM = "custom"

const val LIST_ASC = "asc"
const val LIST_DESC = "desc"

val LIST_ORDER_BYS: List<String> = listOf(LIST_ORDER_TITLE, LIST_ORDER_RATING, LIST_ORDER_ADDED, LIST_ORDER_CUSTOM)
val LIST_DIRECTIONS: List<String> = listOf(LIST_ASC, LIST_DESC)

const val LIST_ID_MAX = 64
const val LIST_NAME_MAX = 100
const val LIST_DESCRIPTION_MAX = 1000

/** One custom list as the app holds it. [uid] is its id on the wire, made up by the side that created it. */
data class CustomList(
    val uid: String,
    val name: String,
    val description: String,
    val orderBy: String,
    val order: String,
    val createdAt: String,
) {
    val descending: Boolean get() = order == LIST_DESC
}

/**
 * How long a name or description is for its limit: characters (code points), as the server counts
 * them (`common.NormaliseCustomList`) — never UTF-16 units, or an emoji would count twice here and
 * a list the server took would be refused on the device.
 */
private fun String.characters(): Int = codePointCount(0, length)

/** A list's name as stored: trimmed. Null when it is not 1 to [LIST_NAME_MAX] characters after that. */
fun cleanListName(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() && it.characters() <= LIST_NAME_MAX }

/** A list's description as stored: trimmed, empty when absent. Null when longer than [LIST_DESCRIPTION_MAX]. */
fun cleanListDescription(raw: String?): String? = raw.orEmpty().trim().takeIf { it.characters() <= LIST_DESCRIPTION_MAX }

fun validListId(id: String?): Boolean = !id.isNullOrEmpty() && id.length <= LIST_ID_MAX

/** "Sorted by rating, descending" — the line at the top of a list's page. */
fun listOrderLabel(orderBy: String, order: String): String {
    val direction = if (order == LIST_DESC) "descending" else "ascending"
    return when (orderBy) {
        LIST_ORDER_TITLE -> "Sorted by title, $direction"
        LIST_ORDER_RATING -> "Sorted by your rating, $direction"
        LIST_ORDER_ADDED -> "Sorted by date added, $direction"
        LIST_ORDER_CUSTOM -> "Custom order, $direction"
        else -> "Sorted by $orderBy, $direction"
    }
}

/**
 * A custom list's items in the list's own order — the server's `listCustomListTargets`, key for
 * key: `title` by case-folded title; `rating` by the user's own rating with unrated titles last in
 * BOTH directions and equal ratings by title ascending; `added` by the date added; `custom` by the
 * stored position, the date added breaking a tie. Descending reverses the key (and, except under
 * `rating`, the (kind, id) pair that ends every order) — never the "unrated last".
 */
fun orderCustomList(entries: List<ListEntry>, orderBy: String, descending: Boolean): List<ListEntry> {
    val pair = compareBy<ListEntry> { it.kind }.thenBy { it.localId }
    fun directed(key: Comparator<ListEntry>): Comparator<ListEntry> = key.then(pair).let { if (descending) it.reversed() else it }
    val order: Comparator<ListEntry> = when (orderBy) {
        LIST_ORDER_TITLE -> directed(compareBy { it.title.lowercase() })
        LIST_ORDER_RATING -> {
            val rating = compareBy<ListEntry> { it.userRating ?: 0 }.let { if (descending) it.reversed() else it }
            compareBy<ListEntry> { it.userRating == null }.then(rating).thenBy { it.title.lowercase() }.then(pair)
        }
        LIST_ORDER_CUSTOM -> directed(compareBy<ListEntry> { it.position }.thenBy { it.addedAt })
        else -> directed(compareBy { it.addedAt })
    }
    return entries.sortedWith(order)
}

/** The position a new item takes: after the highest on its list, 1 on an empty one. */
fun nextListPosition(positions: List<Int>): Int = (positions.maxOrNull() ?: 0) + 1

/**
 * The positions after a reorder. [named] are the items in their new order, [held] every item of
 * the list with its current position: the named ones that are on the list get 1..n — n counting
 * every name sent, as the server counts them without knowing which it holds — and every item the
 * reorder does not name gets `n + its old position`, so the unnamed keep their order after the
 * named and both sides compute the same numbers.
 */
fun <K> reorderedPositions(named: List<K>, held: Map<K, Int>): Map<K, Int> {
    val distinct = named.distinct()
    val n = distinct.size
    val out = LinkedHashMap<K, Int>()
    distinct.forEachIndexed { i, key -> if (key in held) out[key] = i + 1 }
    for ((key, old) in held) if (key !in out) out[key] = n + old
    return out
}
