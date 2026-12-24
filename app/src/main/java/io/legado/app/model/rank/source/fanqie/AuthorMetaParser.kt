package io.legado.app.model.rank.source.fanqie

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.model.rank.MetaParseResult

/** 第三方 /info 响应解析（纯函数，可单测；照 FQXS ThirdPartyBookClient.parseMeta） */
object AuthorMetaParser {

    fun parse(body: String): MetaParseResult {
        val root = try {
            JsonParser.parseString(body)
        } catch (e: Exception) {
            return MetaParseResult.LineFailure("非 JSON: ${e.message}")
        }
        if (root == null || !root.isJsonObject) {
            return MetaParseResult.LineFailure("响应不是 JSON 对象")
        }
        val dataElement: JsonElement = root.asJsonObject.get("data")
            ?: return MetaParseResult.LineFailure("缺少 data")
        if (dataElement.isJsonNull) {
            return MetaParseResult.LineFailure("缺少 data")
        }
        if (dataElement.isJsonPrimitive && dataElement.asJsonPrimitive.isString) {
            // 故障时 data 变成 Xposed 堆栈字符串
            return MetaParseResult.LineFailure("第三方返回异常: ${abbreviate(dataElement.asString)}")
        }
        if (!dataElement.isJsonObject) {
            return MetaParseResult.LineFailure("data 不是对象")
        }
        val data = dataElement.asJsonObject
        val code = textOf(data.get("code"))
        if (code != "0") {
            if (textOf(data.get("message")) == "BOOK_REMOVE") {
                return MetaParseResult.BookRemoved
            }
            return MetaParseResult.LineFailure("第三方返回 code=$code")
        }
        val bookElement = data.get("data")
        if (bookElement == null || !bookElement.isJsonObject) {
            return MetaParseResult.LineFailure("缺少书籍对象")
        }
        val book = bookElement.asJsonObject
        if (textOf(book.get("book_id")).isBlank()) {
            return MetaParseResult.LineFailure("书籍对象缺少 book_id")
        }
        return MetaParseResult.Ok(authorGenderOf(book), ratingOf(book))
    }

    private fun textOf(element: JsonElement?): String {
        if (element == null || element.isJsonNull) return ""
        return if (element.isJsonPrimitive) element.asString else ""
    }

    private fun genderCode(element: JsonElement?): Int {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return -1
        val primitive = element.asJsonPrimitive
        if (primitive.isNumber) {
            return try {
                primitive.asInt
            } catch (_: Exception) {
                -1
            }
        }
        if (primitive.isString) {
            return primitive.asString.trim().toIntOrNull() ?: -1
        }
        return -1
    }

    /** 只看 author_info.profile_gender；0/1 之外（2 或缺失）按未知（null） */
    private fun authorGenderOf(book: JsonObject): Int? {
        val authorInfo = book.get("author_info")
        if (authorInfo == null || !authorInfo.isJsonObject) return null
        val raw = genderCode(authorInfo.asJsonObject.get("profile_gender"))
        return if (raw == 0 || raw == 1) raw else null
    }

    /** 评分 0–10；0 表示暂无评分，按 null 处理 */
    private fun ratingOf(book: JsonObject): Double? {
        val element = book.get("score") ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val score = try {
            element.asDouble
        } catch (_: Exception) {
            return null
        }
        return if (score > 0 && score <= 10) score else null
    }

    private fun abbreviate(text: String): String {
        val flat = text.replace(Regex("\\s+"), " ")
        return if (flat.length > 90) flat.substring(0, 90) + "…" else flat
    }
}
