package io.legado.app.rank

import io.legado.app.data.entities.RankBook
import io.legado.app.model.rank.MetaParseResult
import io.legado.app.model.rank.RankCategoryDef
import io.legado.app.model.rank.RankPageResult
import io.legado.app.model.rank.RankSource
import io.legado.app.model.rank.RankSources
import io.legado.app.model.rank.source.fanqie.AuthorMetaApi
import io.legado.app.model.rank.source.fanqie.FanqieRankApi
import io.legado.app.model.rank.source.fanqie.FanqieRankSource
import io.legado.app.model.rank.source.fanqie.RankCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * RankSource 接口契约：身份默认值 / 注册表 / 字段映射 / 空页判失败 / 搜索关键词。
 * 只走纯 JVM 路径（不触 appCtx，不发起网络请求）。
 */
class RankSourceTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `fanqie source declares identity defaults and 19 unique categories`() {
        val source = FanqieRankSource
        assertEquals("fanqie", source.id)
        assertEquals("番茄阅读榜", source.displayName)
        assertEquals(19, source.categories.size)
        assertEquals(19, source.categories.map { it.id }.toSet().size)
        source.categories.forEach { def ->
            assertTrue(def.id.isNotBlank())
            assertTrue(def.displayName.isNotBlank())
            assertEquals(1, def.gender)
        }
        assertTrue(source.defaultApiUrl.startsWith("https://"))
        assertTrue(source.defaultMetaApiUrl.startsWith("https://"))
        assertTrue(source.supportsAuthorMeta)
    }

    @Test
    fun `registry resolves fanqie and falls back for unknown id`() {
        assertTrue(RankSources.all().contains(FanqieRankSource))
        assertTrue(RankSources.resolve("fanqie") === FanqieRankSource)
        assertTrue(RankSources.resolve("unknown") === FanqieRankSource)
        assertTrue(RankSources.resolve(null) === FanqieRankSource)
        assertNotNull(RankSources.get("fanqie"))
        assertNull(RankSources.get("unknown"))
    }

    @Test
    fun `registry supports registering additional source and resolving by id`() {
        val mock = object : RankSource {
            override val id: String = "mock"
            override val displayName: String = "模拟榜单"
            override val categories: List<RankCategoryDef> = listOf(object : RankCategoryDef {
                override val id: String = "MOCK_CAT"
                override val displayName: String = "模拟分类"
                override val gender: Int = 1
            })
            override val defaultApiUrl: String = "https://mock.example/rank"
            override val defaultMetaApiUrl: String = ""
            override val supportsAuthorMeta: Boolean = false
            override suspend fun fetchPage(
                category: RankCategoryDef,
                limit: Int,
                apiUrl: String
            ): RankPageResult = RankPageResult(
                books = listOf(RankBook(bookId = "m1", title = "模拟书")),
                totalNum = 1
            )

            override suspend fun fetchAuthorMeta(bookId: String, apiUrl: String): MetaParseResult? = null
        }
        RankSources.register(mock)
        try {
            assertTrue(RankSources.get("mock") === mock)
            assertTrue(RankSources.resolve("mock") === mock)
            assertTrue(RankSources.all().contains(mock))
        } finally {
            RankSources.unregister(mock.id)
        }
        assertNull(RankSources.get("mock"))
        assertTrue(RankSources.resolve("unknown") === FanqieRankSource)
    }

    @Test
    fun `fanqie source maps raw page fields into neutral book model`() {
        val category = RankCategory.M_WESTERN_FANTASY
        val body = """
            {"data":{"total_num":300,"book_list":[
              {"book_id":"1001","book_name":"测试书名","author":"测试作者","creation_status":"1",
               "read_count":"123456","word_number":"439000","last_chapter_title":"第十章",
               "last_chapter_update_time":"1700000000","thumb_uri":"https://example.com/a.jpg"}
            ]}}
        """.trimIndent()
        val page = FanqieRankSource.parsePage(body, category, now)
        assertNotNull(page)
        page!!
        assertEquals(300L, page.totalNum)
        assertEquals(1, page.books.size)
        val book = page.books[0]
        assertEquals("1001", book.bookId)
        assertEquals("测试书名", book.title)
        assertEquals("测试作者", book.author)
        assertEquals("ongoing", book.status)
        assertEquals("12.3万", book.readCount)
        assertEquals(123456L, book.readCountRaw)
        assertEquals("43.9万", book.wordCount)
        assertEquals(43.9, book.wordCountWan, 0.0001)
        assertEquals("第十章", book.lastChapter)
        assertEquals("2023-11-15 06:13:20", book.updateTime)
        assertEquals("https://example.com/a.jpg", book.thumbUri)
        assertEquals(category.id, book.categoryCode)
        assertEquals(category.displayName, book.categoryName)
        assertEquals(1, book.gender)
        assertEquals("read", book.rankType)
        assertEquals(1, book.rank)
        assertEquals(now, book.createTime)
        assertEquals(now, book.fetchedAt)
    }

    @Test
    fun `fanqie source treats empty or malformed page as failure`() {
        assertNull(FanqieRankSource.parsePage("""{"data":{"book_list":[]}}""", RankCategory.M_WESTERN_FANTASY, now))
        assertNull(FanqieRankSource.parsePage("not json", RankCategory.M_WESTERN_FANTASY, now))
        assertNull(
            FanqieRankSource.parsePage(
                """{"data":{"book_list":[{"book_name":"无ID"}]}}""",
                RankCategory.M_WESTERN_FANTASY,
                now
            )
        )
    }

    @Test
    fun `search keyword defaults to book title`() {
        val book = RankBook(title = "测试书名", author = "测试作者")
        assertEquals("测试书名", FanqieRankSource.searchKeyword(book))
    }

    @Test
    fun `fanqie urls keep existing query params and reject invalid base`() {
        val api = FanqieRankApi()
        val category = RankCategory.M_WESTERN_FANTASY
        val url = api.buildCategoryUrl(category, 70, "https://example.com/api/rank/list?token=abc")
        assertTrue(url.startsWith("https://example.com/api/rank/list?token=abc&"))
        assertTrue(url.contains("category_id=${category.subcategoryId}"))
        assertTrue(url.contains("limit=70"))
        assertEquals(1, Regex("\\?").findAll(url).count())
        try {
            api.buildCategoryUrl(category, 70, "not a url")
            fail("非法榜单地址应抛 IOException")
        } catch (e: IOException) {
            // expected
        }

        val metaApi = AuthorMetaApi()
        val metaUrl = metaApi.buildUrl("123", "https://example.com/info?from=rank")
        assertTrue(metaUrl.startsWith("https://example.com/info?from=rank&"))
        assertTrue(metaUrl.contains("book_id=123"))
        try {
            metaApi.buildUrl("123", "")
            fail("非法作者信息地址应抛 IOException")
        } catch (e: IOException) {
            // expected
        }
    }
}
