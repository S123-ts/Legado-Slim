package io.legado.app.help.book

import io.legado.app.data.entities.BookChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookHelpChapterIndexContractTest {

    @Test
    fun `equal normalized titles keep the nearest reading position`() {
        val suffixes = listOf("（一）", "（二）", "（三）", "（四）", "（五）", "（六）", "（七）")
        val chapters = MutableList(45) { index ->
            BookChapter(index = index, title = "第${index + 1}章 其他$index")
        }.apply {
            suffixes.forEachIndexed { offset, suffix ->
                val index = offset + 1
                this[index] = BookChapter(index = index, title = "第${index + 1}章 凶鹿$suffix")
            }
        }

        assertEquals(
            3,
            findNearestChapterTitleIndex("第4章 凶鹿（三）", chapters, chapters.indices, 3),
        )
        assertEquals(
            7,
            findNearestChapterTitleIndex("第8章 凶鹿（七）", chapters, chapters.indices, 7),
        )
    }

    @Test
    fun `chapter number lookup is not limited to the nearby index window`() {
        assertEquals(
            174,
            findNearestChapterNumberIndex(chapterNumbers(144 to 114, 174 to 144), 144, 144)
        )
        assertEquals(
            142,
            findNearestChapterNumberIndex(chapterNumbers(142 to 144, 174 to 144), 144, 144)
        )
        assertEquals(
            142,
            findNearestChapterNumberIndex(chapterNumbers(142 to 144, 146 to 144), 144, 144)
        )
        assertNull(findNearestChapterNumberIndex(chapterNumbers(144 to 114), 144, 144))
    }


    private fun chapterNumbers(vararg entries: Pair<Int, Int>): List<Int> {
        return MutableList(200) { -1 }.apply {
            entries.forEach { (index, number) -> this[index] = number }
        }
    }

}
