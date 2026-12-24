package io.legado.app.model.rank

import io.legado.app.data.entities.RankBook

/** 榜单分类（来源无关）：id 落库 categoryCode，同来源内唯一 */
interface RankCategoryDef {
    val id: String
    val displayName: String
    val gender: Int
}

/** 抓取结果（来源无关）：统一后的书籍列表 + 上游声明的总数（未知为 0） */
data class RankPageResult(
    val books: List<RankBook>,
    val totalNum: Long
)

sealed class MetaParseResult {
    /** gender: 0=女 1=男 null=未知；rating: 0<score<=10 或 null（暂无评分） */
    data class Ok(val gender: Int?, val rating: Double?) : MetaParseResult()

    /** 书已下架（message == BOOK_REMOVE）：盖章跳过，不算线路失败 */
    object BookRemoved : MetaParseResult()

    /** 线路级故障：非 JSON / data 为字符串 / code!=0(非 BOOK_REMOVE) / code=0 但缺书籍对象 */
    data class LineFailure(val reason: String) : MetaParseResult()
}

/**
 * 榜单来源接口：壳层（RankRepository / UI / 筛选）只依赖本接口，不出现来源专有符号。
 * 接入新来源：新建 `model/rank/source/<name>/` 实现本接口，并在 `RankSources` 注册一行。
 */
interface RankSource {

    /** 来源标识，落库 sourceId；小写稳定，发布后不改 */
    val id: String

    /** 来源展示名（"番茄阅读榜"）；来源内常量，不进共享 strings */
    val displayName: String

    /** 分类目录；顺序即抓取顺序；无分类返回空 */
    val categories: List<RankCategoryDef>

    /** 默认榜单地址（设置项可覆盖） */
    val defaultApiUrl: String

    /** 默认作者信息地址（不支持补齐时为空串） */
    val defaultMetaApiUrl: String

    /** 是否支持作者信息补齐 */
    val supportsAuthorMeta: Boolean

    /** 点条目跳搜索用的关键词（默认书名；来源可覆盖，如拼作者） */
    fun searchKeyword(book: RankBook): String = book.title

    /**
     * 抓取一个分类并解析为统一模型。
     * 允许阻塞（调用方在 IO 线程）；网络/HTTP 异常直接抛出，由仓库按该分类失败处理；
     * 返回 null 表示响应无效或空页（调用方按该分类失败：不落库、不 prune、保留旧行）。
     */
    suspend fun fetchPage(category: RankCategoryDef, limit: Int, apiUrl: String): RankPageResult?

    /** 抓取作者信息；来源不支持（supportsAuthorMeta=false）时返回 null */
    suspend fun fetchAuthorMeta(bookId: String, apiUrl: String): MetaParseResult?
}
