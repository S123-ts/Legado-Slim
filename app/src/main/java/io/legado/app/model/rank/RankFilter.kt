package io.legado.app.model.rank

import android.content.Context
import io.legado.app.constant.PreferKey
import io.legado.app.data.dao.RankBookWithMeta
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString

/** 筛选状态：wordMin/wordMax（万）、ratingMin（0–10）存字符串，空=不限；status 为 "" / ongoing / done */
data class RankFilterState(
    val wordMin: String = "",
    val wordMax: String = "",
    val ratingMin: String = "",
    val status: String = ""
)

object RankFilter {

    fun load(context: Context): RankFilterState {
        val wordMin = cleanNumber(context.getPrefString(PreferKey.rankWordMin), 0.0, Double.MAX_VALUE)
        val wordMax = cleanNumber(context.getPrefString(PreferKey.rankWordMax), 0.0, Double.MAX_VALUE)
        val ratingMin = cleanNumber(context.getPrefString(PreferKey.rankRatingMin), 0.0, 10.0)
        val rawStatus = context.getPrefString(PreferKey.rankStatus).orEmpty()
        val status = if (rawStatus == "ongoing" || rawStatus == "done") rawStatus else ""
        return normalizeWord(RankFilterState(wordMin, wordMax, ratingMin, status))
    }

    fun save(context: Context, state: RankFilterState) {
        context.putPrefString(PreferKey.rankWordMin, state.wordMin)
        context.putPrefString(PreferKey.rankWordMax, state.wordMax)
        context.putPrefString(PreferKey.rankRatingMin, state.ratingMin)
        context.putPrefString(PreferKey.rankStatus, state.status)
    }

    /** 数字文本清洗：空/非法/越界当空（不限）；合法值规范成 JS Number 风格字符串 */
    fun cleanNumber(raw: String?, min: Double, max: Double): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val value = text.toDoubleOrNull() ?: return ""
        if (value.isNaN() || value.isInfinite() || value < min || value > max) return ""
        return formatNumber(value)
    }

    fun formatNumber(value: Double): String {
        return if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
    }

    /** 字数下限 > 上限时自动交换 */
    fun normalizeWord(state: RankFilterState): RankFilterState {
        var min = state.wordMin
        var max = state.wordMax
        val minValue = min.toDoubleOrNull()
        val maxValue = max.toDoubleOrNull()
        if (minValue != null && maxValue != null && minValue > maxValue) {
            min = state.wordMax
            max = state.wordMin
        }
        return state.copy(wordMin = min, wordMax = max)
    }

    /** 是否有任一筛选条件生效（用于显示重置入口与空态重置按钮） */
    fun hasActiveCondition(state: RankFilterState): Boolean {
        return state.wordMin.isNotEmpty() || state.wordMax.isNotEmpty() ||
            state.ratingMin.isNotEmpty() || state.status.isNotEmpty()
    }

    /**
     * 全部视图去重：入参已按 readCountRaw desc, rank asc 排序（SQL 保证），
     * 保留每个 bookId 第一行；同 bookId 的多行取最早 createTime 作为「新」徽章判据。
     */
    fun distinctBooks(list: List<RankBookWithMeta>): List<RankBookWithMeta> {
        if (list.isEmpty()) return list
        val minCreate = HashMap<String, Long>(list.size)
        for (item in list) {
            val id = item.book.bookId
            val old = minCreate[id]
            minCreate[id] = if (old == null) item.book.createTime else minOf(old, item.book.createTime)
        }
        val seen = HashSet<String>(minCreate.size)
        val result = ArrayList<RankBookWithMeta>(minCreate.size)
        for (item in list) {
            val id = item.book.bookId
            if (!seen.add(id)) continue
            val earliest = minCreate[id] ?: item.book.createTime
            if (earliest != item.book.createTime) {
                result.add(item.copy(book = item.book.copy(createTime = earliest)))
            } else {
                result.add(item)
            }
        }
        return result
    }

    /**
     * 筛选：状态按归一值比对；字数条件（min 或 max 任一）生效时 wordCountWan <= 0 排除，
     * min 开 max 闭；评分条件生效时 metaRating == null 排除。
     */
    fun applyFilter(list: List<RankBookWithMeta>, state: RankFilterState): List<RankBookWithMeta> {
        val minWan = state.wordMin.toDoubleOrNull()
        val maxWan = state.wordMax.toDoubleOrNull()
        val minRating = state.ratingMin.toDoubleOrNull()
        val hasWordCondition = minWan != null || maxWan != null
        if (!hasWordCondition && minRating == null && state.status.isEmpty()) return list
        return list.filter { item ->
            val book = item.book
            if (state.status.isNotEmpty() && book.status != state.status) return@filter false
            if (hasWordCondition) {
                val wan = book.wordCountWan
                if (wan <= 0.0) return@filter false
                if (minWan != null && !(wan > minWan)) return@filter false
                if (maxWan != null && !(wan <= maxWan)) return@filter false
            }
            if (minRating != null) {
                val rating = item.metaRating
                if (rating == null || rating < minRating) return@filter false
            }
            true
        }
    }

    /**
     * 解析行内字数输入：去掉前缀「字数：」与 w/W/万 单位，数值一律按「万字」理解
     * （纯数字区间 100-300 等价 100w-300w）；支持区间（min 开 max 闭，分隔符 - ~ — – ～ － 至 到）、
     * 单值（仅下限）、≤200 / <=200（仅上限）、空 / 全部 / All（不限）。
     * @return Pair(min, max)；格式非法返回 null
     */
    fun parseWordInput(raw: String?): Pair<String, String>? {
        val text = WORD_PREFIX.replace(raw.orEmpty(), "").trim()
        if (isUnlimited(text)) return "" to ""
        val maxOnly = WORD_MAX_ONLY.matchEntire(text)
        if (maxOnly != null) {
            val max = cleanNumber(maxOnly.groupValues[1], 0.0, Double.MAX_VALUE)
            return "" to max
        }
        val range = WORD_RANGE.matchEntire(text)
        if (range != null) {
            val min = cleanNumber(range.groupValues[1], 0.0, Double.MAX_VALUE)
            val max = cleanNumber(range.groupValues[2], 0.0, Double.MAX_VALUE)
            return min to max
        }
        val single = WORD_SINGLE.matchEntire(text)
        if (single != null) {
            val min = cleanNumber(single.groupValues[1], 0.0, Double.MAX_VALUE)
            return min to ""
        }
        return null
    }

    /**
     * 解析行内评分输入：去掉前缀「评分：」；范围 0–10；空 / "全部"（不限）。
     * @return 规范化后的值；"" 表示不限；格式非法返回 null
     */
    fun parseRatingInput(raw: String?): String? {
        val text = RATING_PREFIX.replace(raw.orEmpty(), "").trim()
        if (isUnlimited(text)) return ""
        val value = text.toDoubleOrNull() ?: return null
        if (value.isNaN() || value.isInfinite() || value < 0.0 || value > 10.0) return null
        return formatNumber(value)
    }

    /** 行内字数显示："" / "100w" / "100w-200w" / "≤200w"（由界面回退到「全部」） */
    fun wordLabel(state: RankFilterState): String {
        val min = state.wordMin
        val max = state.wordMax
        return when {
            min.isEmpty() && max.isEmpty() -> ""
            min.isNotEmpty() && max.isNotEmpty() -> "${min}w-${max}w"
            min.isNotEmpty() -> "${min}w"
            else -> "≤${max}w"
        }
    }

    /** 编辑态字数文本（去单位）："100" / "100-300" / "≤200" / ""；可被 parseWordInput 原样解析 */
    fun wordEditLabel(state: RankFilterState): String {
        val min = state.wordMin
        val max = state.wordMax
        return when {
            min.isEmpty() && max.isEmpty() -> ""
            min.isNotEmpty() && max.isNotEmpty() -> "$min-$max"
            min.isNotEmpty() -> min
            else -> "≤$max"
        }
    }

    /** 行内评分显示："" / "9"（由界面回退到「全部」） */
    fun ratingLabel(state: RankFilterState): String {
        return state.ratingMin
    }

    /** 空 / 中英文「全部」均视为不限（输入框失焦回填的是本地化展示文案） */
    private fun isUnlimited(text: String): Boolean =
        text.isEmpty() || text == "全部" || text.equals("All", ignoreCase = true)

    private val WORD_PREFIX = Regex("^\\s*(?:字数|Words)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
    private val RATING_PREFIX = Regex("^\\s*(?:评分|Rating)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
    private val WORD_RANGE = Regex("^(\\d+(?:\\.\\d+)?)\\s*[wW万字]?\\s*[-~—–～－至到]\\s*(\\d+(?:\\.\\d+)?)\\s*[wW万字]?$")
    private val WORD_SINGLE = Regex("^(\\d+(?:\\.\\d+)?)\\s*[wW万字]?$")
    private val WORD_MAX_ONLY = Regex("^(?:≤|<=)\\s*(\\d+(?:\\.\\d+)?)\\s*[wW万字]?$")
}
