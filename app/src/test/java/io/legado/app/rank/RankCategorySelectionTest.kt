package io.legado.app.rank

import io.legado.app.data.dao.RankBookWithMeta
import io.legado.app.data.entities.RankBook
import io.legado.app.model.rank.RankCategoryDef
import io.legado.app.model.rank.RankCategorySelection
import io.legado.app.model.rank.RankFilter
import io.legado.app.model.rank.source.fanqie.RankCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 已选分类口径（方案 §13.4 M5.1）：
 * null=默认全选；空集合=一个都不选；未知 id 丢弃；顺序跟随来源；
 * 列表必须先按已选过滤再去重。
 */
class RankCategorySelectionTest {

    private val categories: List<RankCategoryDef> = listOf(
        FakeCategory("A"),
        FakeCategory("B"),
        FakeCategory("C")
    )

    private class FakeCategory(override val id: String) : RankCategoryDef {
        override val displayName: String get() = id
        override val gender: Int get() = 1
    }

    @Test
    fun `unset selection means all categories`() {
        assertEquals(setOf("A", "B", "C"), RankCategorySelection.selectedIds(null, categories))
        assertEquals(categories, RankCategorySelection.selectedCategories(null, categories))
        assertEquals(3, RankCategorySelection.count(null, categories))
    }

    @Test
    fun `explicit empty selection means none`() {
        val empty = emptySet<String>()
        assertTrue(RankCategorySelection.selectedIds(empty, categories).isEmpty())
        assertTrue(RankCategorySelection.selectedCategories(empty, categories).isEmpty())
        assertEquals(0, RankCategorySelection.count(empty, categories))
    }

    @Test
    fun `subset keeps source order and drops unknown ids`() {
        val stored = setOf("C", "X", "A")
        assertEquals(listOf("A", "C"), RankCategorySelection.selectedIds(stored, categories).toList())
        assertEquals(
            listOf("A", "C"),
            RankCategorySelection.selectedCategories(stored, categories).map { it.id }
        )
        assertEquals(2, RankCategorySelection.count(stored, categories))
    }

    @Test
    fun `selection with only unknown ids counts as none`() {
        val stored = setOf("X", "Y")
        assertTrue(RankCategorySelection.selectedIds(stored, categories).isEmpty())
        assertEquals(0, RankCategorySelection.count(stored, categories))
    }

    @Test
    fun `fanqie default is 19 categories and empty set selects none`() {
        val all = RankCategorySelection.selectedCategories(null, RankCategory.entries)
        assertEquals(19, all.size)
        assertTrue(RankCategorySelection.selectedCategories(emptySet(), RankCategory.entries).isEmpty())
    }

    @Test
    fun `filter books by category before dedupe keeps selected row`() {
        val unselected = RankBookWithMeta(book("b1", "B", readCountRaw = 9999L), metaRating = 9.0)
        val selected = RankBookWithMeta(book("b1", "A", readCountRaw = 100L), metaRating = 8.0)
        val other = RankBookWithMeta(book("b2", "A", readCountRaw = 50L))
        // 未过滤直接去重会留下 B 分类的最热行；正确顺序是过滤 A 后再去重
        val filtered = RankCategorySelection.filterBooks(listOf(unselected, selected, other), setOf("A"))
        val result = RankFilter.distinctBooks(filtered)
        assertEquals(listOf("b1", "b2"), result.map { it.book.bookId })
        assertEquals(listOf("A", "A"), result.map { it.book.categoryCode })
        assertEquals(8.0, result[0].metaRating)
    }

    @Test
    fun `filter books with empty selection returns empty`() {
        val list = listOf(RankBookWithMeta(book("b1", "A")))
        assertTrue(RankCategorySelection.filterBooks(list, emptySet()).isEmpty())
    }

    private fun book(bookId: String, categoryCode: String, readCountRaw: Long = 0L) = RankBook(
        sourceId = "fanqie",
        bookId = bookId,
        title = bookId,
        author = "作者",
        categoryCode = categoryCode,
        readCountRaw = readCountRaw
    )
}
