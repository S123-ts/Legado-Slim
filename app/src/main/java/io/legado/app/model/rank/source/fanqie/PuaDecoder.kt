package io.legado.app.model.rank.source.fanqie

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.legado.app.constant.AppLog
import splitties.init.appCtx

/**
 * 番茄私用区（PUA）字符还原器，移植自 FQXS `PuaDecoder.java`。
 * 映射表来自 assets/pua-charset.json：两套数组分别对应起始码位 U+E3E8（372 项）与 U+E3E9（371 项）。
 * 映射表加载失败时降级原样返回，不阻断抓取。
 */
object PuaDecoder {

    private const val CHARSET_ASSET = "pua-charset.json"
    private const val UNMAPPED_MARK = "?"
    private val TABLE_BASE_CODE_POINTS = intArrayOf(0xE3E8, 0xE3E9)
    private const val PUA_RANGE_START = '\uE000'
    private const val PUA_RANGE_END = '\uF8FF'

    private val mappingTables: List<List<String>> by lazy { loadTables() }

    fun containsPua(text: CharSequence?): Boolean {
        if (text == null) return false
        for (c in text) {
            if (c in PUA_RANGE_START..PUA_RANGE_END) return true
        }
        return false
    }

    fun decodeIfNeeded(rawText: String?): String? {
        if (rawText.isNullOrEmpty()) return rawText
        return if (containsPua(rawText)) decode(rawText) else rawText
    }

    fun decode(rawText: String?): String? {
        if (rawText.isNullOrEmpty() || mappingTables.isEmpty()) return rawText
        return decodeWithTables(rawText, mappingTables)
    }

    /** 纯函数版本，便于单测 */
    internal fun decodeWithTables(rawText: String, tables: List<List<String>>): String {
        if (tables.isEmpty()) return rawText
        val decoded = StringBuilder(rawText.length)
        for (originChar in rawText) {
            val mapped = mapChar(originChar, tables)
            decoded.append(mapped ?: originChar)
        }
        return decoded.toString()
    }

    private fun mapChar(originChar: Char, tables: List<List<String>>): String? {
        val codePoint = originChar.code
        for (tableIndex in tables.indices) {
            if (tableIndex >= TABLE_BASE_CODE_POINTS.size) break
            val table = tables[tableIndex]
            val offset = codePoint - TABLE_BASE_CODE_POINTS[tableIndex]
            if (offset < 0 || offset >= table.size) continue
            val mappedChar = table[offset]
            if (mappedChar.isNullOrEmpty() || mappedChar == UNMAPPED_MARK) return null
            return mappedChar
        }
        return null
    }

    private fun loadTables(): List<List<String>> {
        return try {
            appCtx.assets.open(CHARSET_ASSET).bufferedReader().use { reader ->
                val type = object : TypeToken<List<List<String>>>() {}.type
                val tables: List<List<String>>? = Gson().fromJson(reader, type)
                tables ?: emptyList()
            }
        } catch (e: Exception) {
            AppLog.put("PUA 字符映射表加载失败，按原样返回", e)
            emptyList()
        }
    }
}
