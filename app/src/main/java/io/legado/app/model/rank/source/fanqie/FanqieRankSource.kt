package io.legado.app.model.rank.source.fanqie

import io.legado.app.model.rank.MetaParseResult
import io.legado.app.model.rank.RankCategoryDef
import io.legado.app.model.rank.RankPageResult
import io.legado.app.model.rank.RankSource

/**
 * 番茄阅读榜来源：男频 19 分类、阅读榜（rankMold=2）。
 * 来源专有逻辑（请求参数、字段别名、PUA 解码、状态/字数归一、作者信息 /info）全部收在本包。
 */
object FanqieRankSource : RankSource {
    override val id: String = "fanqie"
    override val displayName: String = "番茄阅读榜"
    override val categories: List<RankCategoryDef> = RankCategory.values().toList()
    override val defaultApiUrl: String = FanqieRankApi.DEFAULT_BASE_URL
    override val defaultMetaApiUrl: String = AuthorMetaApi.DEFAULT_BASE_URL
    override val supportsAuthorMeta: Boolean = true

    private val rankApi = FanqieRankApi()
    private val metaApi = AuthorMetaApi()

    override suspend fun fetchPage(
        category: RankCategoryDef,
        limit: Int,
        apiUrl: String
    ): RankPageResult? {
        val fanqieCategory = category as? RankCategory ?: return null
        val body = rankApi.fetchCategory(fanqieCategory, limit, apiUrl)
        return parsePage(body, fanqieCategory, System.currentTimeMillis())
    }

    /** 纯解析入口（可单测）；非番茄分类或响应无效返回 null */
    internal fun parsePage(body: String, category: RankCategoryDef, now: Long): RankPageResult? {
        val fanqieCategory = category as? RankCategory ?: return null
        return RankParser.parsePage(body, fanqieCategory, now)
    }

    override suspend fun fetchAuthorMeta(bookId: String, apiUrl: String): MetaParseResult? {
        return AuthorMetaParser.parse(metaApi.fetch(bookId, apiUrl))
    }
}
