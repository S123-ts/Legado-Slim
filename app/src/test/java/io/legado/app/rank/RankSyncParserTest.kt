package io.legado.app.rank

import io.legado.app.model.rank.RankSyncParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 数据库同步响应解析：字段映射、sourceId 盖章、去重、非法行跳过、坏 JSON 兼容。 */
class RankSyncParserTest {

    @Test
    fun `parses books and metas and stamps source id`() {
        val body = """
            {
              "books": [{
                "sourceId":"other","bookId":"b1","title":"书名","author":"作者","status":"ongoing",
                "readCount":"1.2万","readCountRaw":12000,"lastChapter":"第一章","updateTime":"2026-01-01",
                "thumbUri":"","categoryCode":"A","categoryName":"分类A","gender":1,"rankType":"read",
                "rank":2,"wordCount":"10万","wordCountWan":10.0,"createTime":1000,"fetchedAt":2000
              }],
              "metas": [{"sourceId":"other","bookId":"b1","authorGender":0,"rating":9.5,
                "genderCheckedTime":3000,"ratingCheckedTime":4000}]
            }
        """.trimIndent()
        val result = RankSyncParser.parse(body, "fanqie")!!
        assertEquals(1, result.books.size)
        val book = result.books[0]
        assertEquals("fanqie", book.sourceId)
        assertEquals("b1", book.bookId)
        assertEquals("A", book.categoryCode)
        assertEquals(12000L, book.readCountRaw)
        assertEquals(10.0, book.wordCountWan, 0.0001)
        assertEquals(1, result.metas.size)
        val meta = result.metas[0]
        assertEquals("fanqie", meta.sourceId)
        assertEquals(0, meta.authorGender)
        assertEquals(9.5, meta.rating!!, 0.0001)
    }

    @Test
    fun `dedupes by primary key keeping last row`() {
        val body = """
            {"books":[
              {"bookId":"b1","categoryCode":"A","rank":1,"title":"旧"},
              {"bookId":"b1","categoryCode":"A","rank":1,"title":"新"},
              {"bookId":"b1","categoryCode":"B","rank":1,"title":"另一分类"}
            ],
            "metas":[
              {"bookId":"b1","rating":8.0},{"bookId":"b1","rating":9.0}
            ]}
        """.trimIndent()
        val result = RankSyncParser.parse(body, "fanqie")!!
        assertEquals(2, result.books.size)
        assertEquals(setOf("A", "B"), result.books.map { it.categoryCode }.toSet())
        assertEquals("新", result.books.first { it.categoryCode == "A" }.title)
        assertEquals(1, result.metas.size)
        assertEquals(9.0, result.metas[0].rating!!, 0.0001)
    }

    @Test
    fun `skips invalid rows and nullable meta fields`() {
        val body = """
            {"books":[
              {"bookId":"","title":"无 id"},
              {"bookId":"noCat","categoryCode":"","title":"无分类"},
              {"bookId":"ok","categoryCode":"A","title":"有 id","readCountRaw":"坏数字","wordCountWan":"坏","gender":null}
            ],
            "metas":[{"bookId":"ok","authorGender":null,"rating":null}]}
        """.trimIndent()
        val result = RankSyncParser.parse(body, "fanqie")!!
        assertEquals(1, result.books.size)
        assertEquals("ok", result.books[0].bookId)
        assertEquals(0L, result.books[0].readCountRaw)
        assertEquals(0.0, result.books[0].wordCountWan, 0.0001)
        assertEquals(1, result.books[0].gender)
        assertNull(result.metas[0].authorGender)
        assertNull(result.metas[0].rating)
    }

    @Test
    fun `watermark uses max fetchedAt as server cursor`() {
        val body = """
            {"books":[
              {"bookId":"b1","categoryCode":"A","fetchedAt":1766200000000},
              {"bookId":"b2","categoryCode":"A","fetchedAt":1766300000000},
              {"bookId":"b3","categoryCode":"A","fetchedAt":0}
            ],"metas":[{"bookId":"b1","ratingCheckedTime":1766999999999}]}
        """.trimIndent()
        val payload = RankSyncParser.parse(body, "fanqie")!!
        // 水位只取 books[].fetchedAt（服务端 update_time_db），meta 的 checkedTime 不参与
        assertEquals(1766300000000L, RankSyncParser.watermark(payload))
    }

    @Test
    fun `watermark is zero when no books`() {
        val payload = RankSyncParser.parse(
            """{"books":[],"metas":[{"bookId":"b1","ratingCheckedTime":9000}]}""",
            "fanqie"
        )!!
        assertEquals(0L, RankSyncParser.watermark(payload))
        assertEquals(0L, RankSyncParser.watermark(RankSyncParser.parse("{}", "fanqie")!!))
    }

    @Test
    fun `malformed json or non object returns null`() {
        assertNull(RankSyncParser.parse("not json", "fanqie"))
        assertNull(RankSyncParser.parse("[]", "fanqie"))
        assertNull(RankSyncParser.parse("", "fanqie"))
        val empty = RankSyncParser.parse("{}", "fanqie")
        assertNotNull(empty)
        assertTrue(empty!!.books.isEmpty())
        assertTrue(empty.metas.isEmpty())
    }

    @Test
    fun `non array books or metas returns null`() {
        assertNull(RankSyncParser.parse("""{"books":{},"metas":[]}""", "fanqie"))
        assertNull(RankSyncParser.parse("""{"books":[],"metas":"x"}""", "fanqie"))
        assertNull(RankSyncParser.parse("""{"books":null}""", "fanqie"))
        assertNull(RankSyncParser.parse("""{"books":123,"metas":true}""", "fanqie"))
    }
}
