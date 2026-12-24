package io.legado.app.model.rank.source.fanqie

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.RankBook
import io.legado.app.model.rank.RankPageResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 番茄榜单响应解析（纯函数，可单测；照 FQXS RankServiceImpl / NovelTextParser） */
object RankParser {

    private val WORD_COUNT_PREFIX = Regex("^\\s*([0-9]+(?:\\.[0-9]+)?)")
    private const val MILLIS_THRESHOLD = 100_000_000_000L

    /**
     * 解析一个分类的榜单响应。
     * 非 JSON、列表节点缺失或为空的 返回 null —— 调用方按该分类失败处理（不 upsert、不清理旧行）。
     */
    fun parsePage(body: String, category: RankCategory, now: Long): RankPageResult? {
        val root = try {
            JsonParser.parseString(body)
        } catch (e: Exception) {
            return null
        }
        if (root == null || !root.isJsonObject) return null
        val rootObj = root.asJsonObject
        val dataObj = rootObj.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        val listNode = findListNode(dataObj, rootObj) ?: return null
        if (listNode.size() == 0) return null
        val books = ArrayList<RankBook>(listNode.size())
        var rank = 1
        for (element in listNode) {
            if (!element.isJsonObject) continue
            val book = parseBook(element.asJsonObject, category, rank, now) ?: continue
            rank++
            books.add(book)
        }
        if (books.isEmpty()) return null
        val total = firstLong(dataObj ?: rootObj, "total_num", "totalNum")
        return RankPageResult(books, total)
    }

    /** 上游列表字段回退：data.book_list → data.list → 根 list（照 FQXS findListNode） */
    private fun findListNode(data: JsonObject?, root: JsonObject): JsonArray? {
        if (data != null) {
            for (name in arrayOf("book_list", "list")) {
                val node = data.get(name)
                if (node != null && node.isJsonArray) return node.asJsonArray
            }
        }
        val topList = root.get("list")
        return if (topList != null && topList.isJsonArray) topList.asJsonArray else null
    }

    internal fun parseBook(
        book: JsonObject,
        category: RankCategory,
        rank: Int,
        now: Long
    ): RankBook? {
        val bookId = firstText(book, "bookId", "book_id")
        if (bookId.isBlank()) return null
        val title = PuaDecoder.decodeIfNeeded(firstText(book, "bookName", "book_name", "title")).orEmpty()
        val author = PuaDecoder.decodeIfNeeded(firstText(book, "author", "authorName", "author_name")).orEmpty()
        val lastChapter = PuaDecoder.decodeIfNeeded(
            firstText(book, "lastChapterTitle", "last_chapter_title", "lastChapter")
        ).orEmpty()
        val readRawText = firstText(book, "read_count", "readCount")
        val wordRawText = firstText(book, "wordNumber", "word_number", "wordCount", "word_count")
        return RankBook(
            bookId = bookId,
            title = title,
            author = author,
            status = normalizeStatus(firstText(book, "creationStatus", "creation_status", "status")),
            readCount = formatCountText(readRawText),
            readCountRaw = readRawText.trim().toLongOrNull() ?: 0L,
            lastChapter = lastChapter,
            updateTime = parseTimestamp(book),
            thumbUri = firstText(book, "thumbUri", "thumb_uri", "cover"),
            categoryCode = category.id,
            categoryName = category.displayName,
            gender = category.gender,
            rankType = "read",
            rank = rank,
            wordCount = formatCountText(wordRawText),
            wordCountWan = parseWordCountToWan(wordRawText),
            createTime = now,
            fetchedAt = now
        )
    }

    /** 状态归一：数字 0 或含「完结」→ done；其余数字或含「连载」→ ongoing；空/其它 → "" */
    internal fun normalizeStatus(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        if (value.all { it.isDigit() }) {
            return if (value.toIntOrNull() == 0) "done" else "ongoing"
        }
        if (value.contains("连载")) return "ongoing"
        if (value.contains("完结")) return "done"
        return ""
    }

    internal fun formatCount(num: Long): String {
        return if (num >= 10000) String.format(Locale.CHINA, "%.1f万", num / 10000.0) else num.toString()
    }

    /** 展示用计数：纯数字折成 x.x万，非数字原样保留（如 "44.6万字"） */
    internal fun formatCountText(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        val num = value.toLongOrNull() ?: return value
        return formatCount(num)
    }

    /**
     * 字数折成「万」：照 FQXS NovelTextParser.parseWordCountToWan。
     * 带单位（「万」「万字」等）按万；纯数字按原始字数 / 10000；无法解析返回 0。
     */
    internal fun parseWordCountToWan(wordCount: String?): Double {
        if (wordCount.isNullOrBlank()) return 0.0
        val value = wordCount.trim()
        val matcher = WORD_COUNT_PREFIX.find(value) ?: return 0.0
        val number = matcher.groupValues[1].toDoubleOrNull() ?: return 0.0
        val suffix = value.substring(matcher.range.last + 1).trim()
        return if (suffix.isEmpty()) number / 10000.0 else number
    }

    private fun parseTimestamp(book: JsonObject): String {
        val timeStr = firstText(
            book,
            "lastChapterUpdateTime", "last_chapter_update_time",
            "updateTime", "update_time", "lastUpdateTime"
        )
        if (timeStr.isEmpty()) return ""
        val raw = timeStr.trim().toLongOrNull() ?: return timeStr
        if (raw <= 0L) return ""
        // 兼容秒级（10 位）与毫秒级（13 位）时间戳：>= 1e11 视为毫秒
        val millis = if (raw >= MILLIS_THRESHOLD) raw else raw * 1000L
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(millis))
    }

    private fun firstText(node: JsonObject, vararg fieldNames: String): String {
        for (name in fieldNames) {
            val child: JsonElement = node.get(name) ?: continue
            if (child.isJsonNull || !child.isJsonPrimitive) continue
            val value = child.asString
            if (value.isNotBlank()) return value
        }
        return ""
    }

    private fun firstLong(node: JsonObject, vararg fieldNames: String): Long {
        return firstText(node, *fieldNames).trim().toLongOrNull() ?: 0L
    }
}
