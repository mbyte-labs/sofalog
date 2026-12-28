package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The custom lists' pure rules (D-048): the stated fields, the one item order, and positions. */
class CustomListsTest {
    private fun entry(
        tmdbId: Long,
        title: String,
        kind: ListItemKind = ListItemKind.MOVIE,
        rating: Int? = null,
        addedAt: String = "2026-01-01T00:00:00Z",
        position: Int = 0,
        localId: Long = tmdbId,
    ) = ListEntry(kind, localId, tmdbId, title, null, null, null, null, rating, false, addedAt, position)

    private fun List<ListEntry>.titles() = map { it.title }

    @Test
    fun `a name is trimmed and 1 to 100 characters, a description at most 1000`() {
        assertEquals("Heists", cleanListName("  Heists \n"))
        assertNull(cleanListName("   "))
        assertNull(cleanListName(null))
        assertEquals("a".repeat(100), cleanListName("a".repeat(100)))
        assertNull(cleanListName("a".repeat(101)))
        assertEquals("", cleanListDescription(null))
        assertEquals("x", cleanListDescription(" x "))
        assertNull(cleanListDescription("d".repeat(1001)))
        // The limits count characters, as the server does: an emoji is one, not its two UTF-16 units.
        assertEquals("\uD83C\uDFAC".repeat(100), cleanListName("\uD83C\uDFAC".repeat(100)))
        assertNull(cleanListName("\uD83C\uDFAC".repeat(101)))
        assertEquals("\uD83C\uDFAC".repeat(1000), cleanListDescription("\uD83C\uDFAC".repeat(1000)))
        assertNull(cleanListDescription("\uD83C\uDFAC".repeat(1001)))
        assertTrue(validListId("5d0c7a52-0001"))
        assertFalse(validListId(""))
        assertFalse(validListId("i".repeat(65)))
    }

    @Test
    fun `the order is said in words`() {
        assertEquals("Sorted by title, ascending", listOrderLabel(LIST_ORDER_TITLE, LIST_ASC))
        assertEquals("Sorted by your rating, descending", listOrderLabel(LIST_ORDER_RATING, LIST_DESC))
        assertEquals("Sorted by date added, descending", listOrderLabel(LIST_ORDER_ADDED, LIST_DESC))
        assertEquals("Custom order, ascending", listOrderLabel(LIST_ORDER_CUSTOM, LIST_ASC))
    }

    @Test
    fun `by title ignores case and reverses whole`() {
        val items = listOf(entry(1, "beta"), entry(2, "Alpha"), entry(3, "Gamma"))
        assertEquals(listOf("Alpha", "beta", "Gamma"), orderCustomList(items, LIST_ORDER_TITLE, false).titles())
        assertEquals(listOf("Gamma", "beta", "Alpha"), orderCustomList(items, LIST_ORDER_TITLE, true).titles())
    }

    @Test
    fun `by rating puts unrated titles last in both directions and breaks ties by title ascending`() {
        val items = listOf(
            entry(1, "Unrated B"), entry(2, "Nine", rating = 9), entry(3, "Seven b", rating = 7),
            entry(4, "Seven a", rating = 7), entry(5, "Unrated A"),
        )
        assertEquals(
            listOf("Seven a", "Seven b", "Nine", "Unrated A", "Unrated B"),
            orderCustomList(items, LIST_ORDER_RATING, false).titles(),
        )
        assertEquals(
            listOf("Nine", "Seven a", "Seven b", "Unrated A", "Unrated B"),
            orderCustomList(items, LIST_ORDER_RATING, true).titles(),
        )
    }

    @Test
    fun `by date added compares instants`() {
        val items = listOf(
            entry(1, "Second", addedAt = "2026-01-02T00:00:00Z"),
            entry(2, "First", addedAt = "2026-01-01T00:00:00.500Z"),
            entry(3, "Third", addedAt = "2026-01-03T00:00:00Z"),
        )
        assertEquals(listOf("First", "Second", "Third"), orderCustomList(items, LIST_ORDER_ADDED, false).titles())
        assertEquals(listOf("Third", "Second", "First"), orderCustomList(items, LIST_ORDER_ADDED, true).titles())
    }

    @Test
    fun `a custom order is by position, ties by date added`() {
        val items = listOf(
            entry(1, "Three", position = 3),
            entry(2, "Two, later", position = 2, addedAt = "2026-01-05T00:00:00Z"),
            entry(3, "Two, earlier", position = 2, addedAt = "2026-01-04T00:00:00Z"),
            entry(4, "One", position = 1),
        )
        assertEquals(listOf("One", "Two, earlier", "Two, later", "Three"), orderCustomList(items, LIST_ORDER_CUSTOM, false).titles())
        assertEquals(listOf("Three", "Two, later", "Two, earlier", "One"), orderCustomList(items, LIST_ORDER_CUSTOM, true).titles())
    }

    @Test
    fun `a movie and a show of one id are two items, the movie first`() {
        val items = listOf(entry(5, "Same", ListItemKind.SHOW), entry(5, "Same", ListItemKind.MOVIE))
        assertEquals(listOf(ListItemKind.MOVIE, ListItemKind.SHOW), orderCustomList(items, LIST_ORDER_TITLE, false).map { it.kind })
    }

    @Test
    fun `a new item goes last`() {
        assertEquals(1, nextListPosition(emptyList()))
        assertEquals(8, nextListPosition(listOf(2, 7, 3)))
    }

    @Test
    fun `a reorder numbers the named items from one and pushes the rest behind them`() {
        val held = mapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4)
        // Named: c, a. Unnamed keep their relative order after them: n + old position.
        assertEquals(mapOf("c" to 1, "a" to 2, "b" to 4, "d" to 6), reorderedPositions(listOf("c", "a"), held))
        // Everything named: 1..n.
        assertEquals(mapOf("d" to 1, "c" to 2, "b" to 3, "a" to 4), reorderedPositions(listOf("d", "c", "b", "a"), held))
    }

    @Test
    fun `a custom list's card shows the first posters of its own order`() {
        val items = listOf(
            entry(1, "B").copy(posterPath = "/b.jpg"),
            entry(2, "A", ListItemKind.SHOW).copy(posterPath = "/a.jpg"),
            entry(3, "C"),
        )
        val summary = summarizeCustomList(items, LIST_ORDER_TITLE, false)
        assertEquals(2, summary.movies)
        assertEquals(1, summary.shows)
        assertEquals(listOf("/a.jpg", "/b.jpg"), summary.posters)
    }
}
