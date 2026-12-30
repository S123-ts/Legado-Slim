package io.legado.app.ui.main.bookshelf.shelf

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfSortTest {

    private fun book(
        url: String,
        name: String = url,
        author: String = "a",
        order: Int = 0,
        durChapterTime: Long = 0L,
        latestChapterTime: Long = 0L,
        top: Boolean = false,
    ) = Book(
        bookUrl = url,
        name = name,
        author = author,
        order = order,
        durChapterTime = durChapterTime,
        latestChapterTime = latestChapterTime,
        top = top,
    )

    @Test
    fun topBooksAreFirstUnderEverySortMode() {
        val normalNewest = book("normal", durChapterTime = 300L, latestChapterTime = 300L, order = 1)
        val normalOldest = book("old", durChapterTime = 100L, latestChapterTime = 100L, order = 2)
        val topOldest = book("top-old", durChapterTime = 10L, latestChapterTime = 10L, order = 3, top = true)
        val topNewest = book("top-new", durChapterTime = 200L, latestChapterTime = 200L, order = 4, top = true)

        for (sort in 0..5) {
            val sorted = sortShelfBooks(listOf(normalNewest, normalOldest, topOldest, topNewest), sort)
            assertEquals("sort=$sort", setOf("top-old", "top-new"), sorted.take(2).map { it.bookUrl }.toSet())
            assertEquals("sort=$sort", setOf("normal", "old"), sorted.drop(2).map { it.bookUrl }.toSet())
        }
    }

    @Test
    fun topBooksKeepSecondarySortOrder() {
        val topA = book("a", name = "A", durChapterTime = 100L, top = true)
        val topB = book("b", name = "B", durChapterTime = 200L, top = true)

        assertEquals(
            listOf("b", "a"),
            sortShelfBooks(listOf(topA, topB), 0).map { it.bookUrl },
        )
        assertEquals(
            listOf("a", "b"),
            sortShelfBooks(listOf(topA, topB), 2).map { it.bookUrl },
        )
    }

    @Test
    fun manualSortUsesOrderWithinTopAndNormalGroups() {
        val normal2 = book("n2", order = 2)
        val normal1 = book("n1", order = 1)
        val top2 = book("t2", order = 20, top = true)
        val top1 = book("t1", order = 10, top = true)

        val sorted = sortShelfBooks(listOf(normal2, top2, normal1, top1), 3)
        assertEquals(listOf("t1", "t2", "n1", "n2"), sorted.map { it.bookUrl })
    }

    @Test
    fun noTopBooksPreservesExistingOrder() {
        val first = book("first", durChapterTime = 200L)
        val second = book("second", durChapterTime = 100L)

        assertEquals(
            listOf("first", "second"),
            sortShelfBooks(listOf(first, second), 0).map { it.bookUrl },
        )
    }
}
