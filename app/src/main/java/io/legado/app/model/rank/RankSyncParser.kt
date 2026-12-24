package io.legado.app.model.rank

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.RankAuthorMeta
import io.legado.app.data.entities.RankBook

/** 数据库同步响应（来源无关；sourceId 由客户端按当前来源强制盖章） */
data class RankSyncPayload(
    val books: List<RankBook>,
    val metas: List<RankAuthorMeta>
)

/**
 * 数据库同步响应解析（纯函数，可单测）。
 * 协议：`{"books":[...RankBook 字段...],"metas":[...RankAuthorMeta 字段...]}`。
 * 非法行跳过；同一主键只保留最后一条；sourceId 一律覆盖为客户端当前来源，
 * 防止服务端串来源数据。**坏 JSON / 非对象返回 null（视为同步失败，不盖时间）**；
 * `{}` 视为有效空载荷。
 */
object RankSyncParser {

    fun parse(body: String, sourceId: String): RankSyncPayload? {
        val root = try {
            val element = JsonParser.parseString(body)
            if (!element.isJsonObject) return null else element.asJsonObject
        } catch (e: Exception) {
            return null
        }
        // 缺键（含 `{}`）视为空载荷；键存在但不是数组则响应格式无效
        val booksElement = root.get("books")
        val metasElement = root.get("metas")
        if (booksElement != null && !booksElement.isJsonArray) return null
        if (metasElement != null && !metasElement.isJsonArray) return null
        val books = LinkedHashMap<String, RankBook>()
        booksElement?.asJsonArray?.forEach { element ->
            val book = parseBook(element, sourceId) ?: return@forEach
            books[book.bookId + "|" + book.categoryCode + "|" + book.rankType] = book
        }
        val metas = LinkedHashMap<String, RankAuthorMeta>()
        metasElement?.asJsonArray?.forEach { element ->
            val meta = parseMeta(element, sourceId) ?: return@forEach
            metas[meta.bookId] = meta
        }
        return RankSyncPayload(books.values.toList(), metas.values.toList())
    }

    /** 服务端水位：`books[].fetchedAt` 最大值（服务端 update_time_db）；无书籍返回 0 */
    fun watermark(payload: RankSyncPayload): Long =
        payload.books.maxOfOrNull { it.fetchedAt }?.coerceAtLeast(0L) ?: 0L

    private fun parseBook(element: JsonElement, sourceId: String): RankBook? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val bookId = text(obj, "bookId")
        if (bookId.isBlank()) return null
        // 服务端查询已过滤 categoryCode is not null；这里再防一层空串（本 App 分类过滤按 id 匹配）
        if (text(obj, "categoryCode").isBlank()) return null
        return RankBook(
            sourceId = sourceId,
            bookId = bookId,
            title = text(obj, "title"),
            author = text(obj, "author"),
            status = text(obj, "status"),
            readCount = text(obj, "readCount"),
            readCountRaw = number(obj, "readCountRaw"),
            lastChapter = text(obj, "lastChapter"),
            updateTime = text(obj, "updateTime"),
            thumbUri = text(obj, "thumbUri"),
            categoryCode = text(obj, "categoryCode"),
            categoryName = text(obj, "categoryName"),
            gender = int(obj, "gender", 1),
            rankType = text(obj, "rankType").ifEmpty { "read" },
            rank = int(obj, "rank", 0),
            wordCount = text(obj, "wordCount"),
            wordCountWan = decimal(obj, "wordCountWan") ?: 0.0,
            createTime = number(obj, "createTime"),
            fetchedAt = number(obj, "fetchedAt")
        )
    }

    private fun parseMeta(element: JsonElement, sourceId: String): RankAuthorMeta? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val bookId = text(obj, "bookId")
        if (bookId.isBlank()) return null
        return RankAuthorMeta(
            sourceId = sourceId,
            bookId = bookId,
            authorGender = nullableInt(obj, "authorGender"),
            rating = decimal(obj, "rating"),
            genderCheckedTime = number(obj, "genderCheckedTime"),
            ratingCheckedTime = number(obj, "ratingCheckedTime")
        )
    }

    private fun text(obj: JsonObject, key: String): String =
        obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

    private fun number(obj: JsonObject, key: String): Long =
        obj.get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asLong }?.getOrNull() ?: 0L

    private fun int(obj: JsonObject, key: String, default: Int): Int =
        obj.get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asInt }?.getOrNull() ?: default

    private fun nullableInt(obj: JsonObject, key: String): Int? =
        obj.get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asInt }?.getOrNull()

    private fun decimal(obj: JsonObject, key: String): Double? =
        obj.get(key)?.takeIf { it.isJsonPrimitive }?.runCatching { asDouble }?.getOrNull()
}
