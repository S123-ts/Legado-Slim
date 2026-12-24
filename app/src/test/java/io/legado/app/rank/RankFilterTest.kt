package io.legado.app.rank

import io.legado.app.data.dao.RankBookWithMeta
import io.legado.app.data.entities.RankBook
import io.legado.app.model.rank.RankFilter
import io.legado.app.model.rank.RankFilterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RankFilterTest {

    private fun book(
        id: String,
        wordWan: Double = 100.0,
        status: String = "ongoing",
        createTime: Long = 1000L
    ) = RankBookWithMeta(
        book = RankBook(
            bookId = id,
            wordCountWan = wordWan,
            status = status,
            createTime = createTime
        )
    )

    private fun withMeta(item: RankBookWithMeta, rating: Double?) = item.copy(metaRating = rating)

    @Test
    fun `parseWordInput accepts ranges singles and prefixes`() {
        assertEquals("100" to "200", RankFilter.parseWordInput("100w-200w"))
        assertEquals("100" to "300", RankFilter.parseWordInput("100-300"))
        assertEquals("100" to "300", RankFilter.parseWordInput("100万-300万"))
        assertEquals("100" to "300", RankFilter.parseWordInput("100～300"))
        assertEquals("100" to "300", RankFilter.parseWordInput("100－300"))
        assertEquals("100" to "300", RankFilter.parseWordInput("100至300"))
        assertEquals("100" to "300", RankFilter.parseWordInput(" Words: 100-300 "))
        assertEquals("100" to "200", RankFilter.parseWordInput("字数：100万-200万"))
        assertEquals("100" to "", RankFilter.parseWordInput("100w"))
        assertEquals("150.5" to "", RankFilter.parseWordInput("150.5万"))
        assertEquals("" to "", RankFilter.parseWordInput(""))
        assertEquals("" to "", RankFilter.parseWordInput("全部"))
        assertEquals("" to "", RankFilter.parseWordInput("All"))
        assertEquals("100" to "200", RankFilter.parseWordInput("Words: 100w-200w"))
        assertNull(RankFilter.parseWordInput("abc"))
        assertNull(RankFilter.parseWordInput("100w-"))
        assertNull(RankFilter.parseWordInput("-200w"))
    }

    @Test
    fun `parseRatingInput validates 0 to 10`() {
        assertEquals("9", RankFilter.parseRatingInput("9"))
        assertEquals("8.5", RankFilter.parseRatingInput("评分：8.5"))
        assertEquals("10", RankFilter.parseRatingInput("10"))
        assertEquals("", RankFilter.parseRatingInput(""))
        assertEquals("", RankFilter.parseRatingInput("全部"))
        assertEquals("", RankFilter.parseRatingInput("All"))
        assertEquals("9", RankFilter.parseRatingInput("Rating: 9.0"))
        assertNull(RankFilter.parseRatingInput("11"))
        assertNull(RankFilter.parseRatingInput("-1"))
        assertNull(RankFilter.parseRatingInput("abc"))
    }

    @Test
    fun `normalizeWord swaps reversed range`() {
        val state = RankFilter.normalizeWord(RankFilterState(wordMin = "300", wordMax = "100"))
        assertEquals("100", state.wordMin)
        assertEquals("300", state.wordMax)
        val single = RankFilter.normalizeWord(RankFilterState(wordMax = "200"))
        assertEquals("", single.wordMin)
        assertEquals("200", single.wordMax)
    }

    @Test
    fun `cleanNumber drops invalid values and formats canonically`() {
        assertEquals("8", RankFilter.cleanNumber("08", 0.0, 10.0))
        assertEquals("8.5", RankFilter.cleanNumber(" 8.5 ", 0.0, 10.0))
        assertEquals("", RankFilter.cleanNumber("11", 0.0, 10.0))
        assertEquals("", RankFilter.cleanNumber("NaN", 0.0, 10.0))
        assertEquals("", RankFilter.cleanNumber(null, 0.0, 10.0))
    }

    @Test
    fun `distinctBooks keeps hottest row and earliest createTime`() {
        val items = listOf(
            book("a", createTime = 3000L),
            book("a", createTime = 1000L),
            book("b", createTime = 2000L)
        )
        val result = RankFilter.distinctBooks(items)
        assertEquals(2, result.size)
        assertEquals("a", result[0].book.bookId)
        assertEquals(1000L, result[0].book.createTime)
        assertEquals("b", result[1].book.bookId)
    }

    @Test
    fun `applyFilter returns original list when no condition`() {
        val list = listOf(book("a"), book("b"))
        assertEquals(list, RankFilter.applyFilter(list, RankFilterState()))
    }

    @Test
    fun `applyFilter min open max closed and excludes missing word count`() {
        val list = listOf(
            book("eqMin", wordWan = 100.0),
            book("mid", wordWan = 150.0),
            book("eqMax", wordWan = 200.0),
            book("over", wordWan = 300.0),
            book("missing", wordWan = 0.0)
        )
        val state = RankFilterState(wordMin = "100", wordMax = "200")
        val ids = RankFilter.applyFilter(list, state).map { it.book.bookId }
        assertEquals(listOf("mid", "eqMax"), ids)

        val onlyMax = RankFilter.applyFilter(list, RankFilterState(wordMax = "200"))
            .map { it.book.bookId }
        assertEquals(listOf("eqMin", "mid", "eqMax"), onlyMax)

        val onlyMin = RankFilter.applyFilter(list, RankFilterState(wordMin = "200"))
            .map { it.book.bookId }
        assertEquals(listOf("over"), onlyMin)
    }

    @Test
    fun `applyFilter excludes null rating when rating condition active`() {
        val list = listOf(
            withMeta(book("r9"), 9.0),
            withMeta(book("r8"), 8.0),
            withMeta(book("none"), null)
        )
        val ids = RankFilter.applyFilter(list, RankFilterState(ratingMin = "9")).map { it.book.bookId }
        assertEquals(listOf("r9"), ids)
    }

    @Test
    fun `applyFilter combines status word rating`() {
        val list = listOf(
            withMeta(book("ok", wordWan = 150.0, status = "done"), 9.0),
            withMeta(book("wrongStatus", wordWan = 150.0, status = "ongoing"), 9.0),
            withMeta(book("wrongRating", wordWan = 150.0, status = "done"), 7.0)
        )
        val state = RankFilterState(wordMin = "100", wordMax = "200", ratingMin = "8", status = "done")
        assertEquals(listOf("ok"), RankFilter.applyFilter(list, state).map { it.book.bookId })
    }

    @Test
    fun `wordLabel renders canonical range forms`() {
        assertEquals("", RankFilter.wordLabel(RankFilterState()))
        assertEquals("100w", RankFilter.wordLabel(RankFilterState(wordMin = "100")))
        assertEquals("100w-200w", RankFilter.wordLabel(RankFilterState(wordMin = "100", wordMax = "200")))
        assertEquals("≤200w", RankFilter.wordLabel(RankFilterState(wordMax = "200")))
    }

    @Test
    fun `parseWordInput accepts max only forms and round trips wordLabel`() {
        assertEquals("" to "200", RankFilter.parseWordInput("≤200w"))
        assertEquals("" to "200", RankFilter.parseWordInput("字数：≤200w"))
        assertEquals("" to "200", RankFilter.parseWordInput("<=200w"))
        // 仅上限状态回填到行内输入框后，失焦应可原样解析
        val state = RankFilterState(wordMax = "200")
        assertEquals("" to "200", RankFilter.parseWordInput(RankFilter.wordLabel(state)))
        assertNull(RankFilter.parseWordInput("≤abc"))
        assertNull(RankFilter.parseWordInput("≤"))
    }

    @Test
    fun `wordEditLabel strips unit and round trips through parseWordInput`() {
        assertEquals("", RankFilter.wordEditLabel(RankFilterState()))
        assertEquals("100", RankFilter.wordEditLabel(RankFilterState(wordMin = "100")))
        assertEquals("100-300", RankFilter.wordEditLabel(RankFilterState(wordMin = "100", wordMax = "300")))
        assertEquals("≤200", RankFilter.wordEditLabel(RankFilterState(wordMax = "200")))

        val range = RankFilterState(wordMin = "100", wordMax = "300")
        assertEquals("100" to "300", RankFilter.parseWordInput(RankFilter.wordEditLabel(range)))
        assertEquals("100w-300w", RankFilter.wordLabel(range))
        val minOnly = RankFilterState(wordMin = "100")
        assertEquals("100" to "", RankFilter.parseWordInput(RankFilter.wordEditLabel(minOnly)))
        val maxOnly = RankFilterState(wordMax = "200")
        assertEquals("" to "200", RankFilter.parseWordInput(RankFilter.wordEditLabel(maxOnly)))
    }

    @Test
    fun `hasActiveCondition true when any filter set`() {
        assertFalse(RankFilter.hasActiveCondition(RankFilterState()))
        assertTrue(RankFilter.hasActiveCondition(RankFilterState(wordMin = "100")))
        assertTrue(RankFilter.hasActiveCondition(RankFilterState(wordMax = "200")))
        assertTrue(RankFilter.hasActiveCondition(RankFilterState(ratingMin = "9")))
        assertTrue(RankFilter.hasActiveCondition(RankFilterState(status = "done")))
    }
}
