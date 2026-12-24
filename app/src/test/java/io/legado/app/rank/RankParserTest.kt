package io.legado.app.rank

import io.legado.app.model.rank.source.fanqie.RankCategory
import io.legado.app.model.rank.source.fanqie.RankParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RankParserTest {

    private val category = RankCategory.M_WESTERN_FANTASY
    private val now = 1_700_000_000_000L

    @Test
    fun `parsePage reads data book_list with snake_case fields`() {
        val body = """
            {
              "code": 0,
              "data": {
                "total_num": 300,
                "book_list": [
                  {
                    "book_id": "1001",
                    "book_name": "测试书名",
                    "author": "测试作者",
                    "creation_status": "1",
                    "read_count": "123456",
                    "word_number": "439000",
                    "last_chapter_title": "第十章",
                    "last_chapter_update_time": "1700000000",
                    "thumb_uri": "https://example.com/a.jpg"
                  },
                  {
                    "bookId": "1002",
                    "bookName": "别名书名",
                    "authorName": "别名作者",
                    "status": "0",
                    "readCount": "9999",
                    "wordCount": "43.9万字"
                  }
                ]
              }
            }
        """.trimIndent()

        val page = RankParser.parsePage(body, category, now)
        assertNotNull(page)
        page!!
        assertEquals(300L, page.totalNum)
        assertEquals(2, page.books.size)

        val first = page.books[0]
        assertEquals("1001", first.bookId)
        assertEquals("测试书名", first.title)
        assertEquals("测试作者", first.author)
        assertEquals("ongoing", first.status)
        assertEquals(123456L, first.readCountRaw)
        assertEquals("12.3万", first.readCount)
        assertEquals("43.9万", first.wordCount)
        assertEquals(43.9, first.wordCountWan, 0.0001)
        assertEquals("第十章", first.lastChapter)
        assertEquals("2023-11-15 06:13:20", first.updateTime)
        assertEquals("https://example.com/a.jpg", first.thumbUri)
        assertEquals(category.code, first.categoryCode)
        assertEquals(category.displayName, first.categoryName)
        assertEquals(1, first.gender)
        assertEquals(1, first.rank)

        val second = page.books[1]
        assertEquals("1002", second.bookId)
        assertEquals("done", second.status)
        assertEquals(9999L, second.readCountRaw)
        assertEquals("43.9万字", second.wordCount)
        assertEquals(43.9, second.wordCountWan, 0.0001)
        assertEquals(2, second.rank)
        assertEquals(now, second.createTime)
    }

    @Test
    fun `parsePage falls back to data list then root list`() {
        val dataList = """{"data":{"list":[{"book_id":"1","book_name":"A"}]}}"""
        val page1 = RankParser.parsePage(dataList, category, now)
        assertNotNull(page1)
        assertEquals("1", page1!!.books[0].bookId)

        val rootList = """{"list":[{"book_id":"2","book_name":"B"}]}"""
        val page2 = RankParser.parsePage(rootList, category, now)
        assertNotNull(page2)
        assertEquals("2", page2!!.books[0].bookId)
    }

    @Test
    fun `parsePage treats empty or malformed body as category failure`() {
        assertNull(RankParser.parsePage("not json", category, now))
        assertNull(RankParser.parsePage("{}", category, now))
        assertNull(RankParser.parsePage("""{"data":{"book_list":[]}}""", category, now))
        assertNull(RankParser.parsePage("""{"data":{"book_list":[{"book_name":"无ID"}]}}""", category, now))
        assertNull(RankParser.parsePage("[]", category, now))
    }

    @Test
    fun `parsePage skips entries without book id and keeps rank contiguous`() {
        val body = """
            {"data":{"book_list":[
              {"book_id":"1","book_name":"A"},
              {"book_name":"无ID"},
              {"book_id":"2","book_name":"B"}
            ]}}
        """.trimIndent()
        val page = RankParser.parsePage(body, category, now)!!
        assertEquals(2, page.books.size)
        assertEquals(1, page.books[0].rank)
        assertEquals(2, page.books[1].rank)
    }

    @Test
    fun `normalizeStatus maps numbers and chinese text`() {
        assertEquals("done", RankParser.normalizeStatus("0"))
        assertEquals("ongoing", RankParser.normalizeStatus("1"))
        assertEquals("ongoing", RankParser.normalizeStatus("连载中"))
        assertEquals("done", RankParser.normalizeStatus("已完结"))
        assertEquals("done", RankParser.normalizeStatus("完结"))
        assertEquals("", RankParser.normalizeStatus(""))
        assertEquals("", RankParser.normalizeStatus("未知状态"))
    }

    @Test
    fun `parseWordCountToWan handles raw numbers and unit strings`() {
        assertEquals(43.9, RankParser.parseWordCountToWan("439000"), 0.0001)
        assertEquals(43.9, RankParser.parseWordCountToWan("43.9万字"), 0.0001)
        assertEquals(43.9, RankParser.parseWordCountToWan("43.9w"), 0.0001)
        assertEquals(0.0, RankParser.parseWordCountToWan(""), 0.0001)
        assertEquals(0.0, RankParser.parseWordCountToWan(null), 0.0001)
        assertEquals(0.0, RankParser.parseWordCountToWan("未知"), 0.0001)
        assertTrue(RankParser.parseWordCountToWan("5000") < 1.0)
    }

    @Test
    fun `parsePage accepts millisecond timestamps`() {
        val body = """
            {"data":{"book_list":[
              {"book_id":"1","book_name":"A","last_chapter_update_time":"1700000000000"}
            ]}}
        """.trimIndent()
        val page = RankParser.parsePage(body, category, now)
        assertNotNull(page)
        assertEquals("2023-11-15 06:13:20", page!!.books[0].updateTime)
    }

    @Test
    fun `formatCountText folds numbers and keeps unit text`() {
        assertEquals("12.3万", RankParser.formatCountText("123456"))
        assertEquals("9999", RankParser.formatCountText("9999"))
        assertEquals("44.6万字", RankParser.formatCountText("44.6万字"))
        assertEquals("", RankParser.formatCountText("  "))
    }
}
