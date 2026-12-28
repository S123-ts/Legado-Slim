package io.legado.app.help.readerweb

import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getPrefString
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefString
import splitties.init.appCtx

/** 单端最后读到的位置：章序号 + 段首字符偏移 + 章节标题 + 时间 */
data class ReaderWebMark(
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTitle: String? = null,
    val durChapterTime: Long = 0L,
)

/** 最近阅读位置历史最多保留的条数（同一章只留最新一条） */
internal const val READER_WEB_HISTORY_MAX = 20

/** 最多为最近多少本书保留历史（控制偏好 JSON 体积，其余书只留双端位置） */
internal const val READER_WEB_HISTORY_BOOK_MAX = 20

/** 一本书在手机与电脑各自最后读到的位置，互不覆盖 */
data class ReaderWebMarks(
    val phone: ReaderWebMark? = null,
    val web: ReaderWebMark? = null,
    /** 手机端已点「不提示」忽略的网页位置；网页端位置变化后才重新提示 */
    val webDismissed: ReaderWebMark? = null,
    /** 最近阅读位置历史（时间倒序，同一章只保留最新位置），供网页端「位置」面板点击跳回 */
    val history: List<ReaderWebMark> = emptyList(),
) {
    /** 更新手机记忆，不影响电脑记忆 */
    fun withPhone(mark: ReaderWebMark): ReaderWebMarks = copy(phone = mark)

    /** 更新电脑记忆，不影响手机记忆 */
    fun withWeb(mark: ReaderWebMark): ReaderWebMarks = copy(web = mark)

    fun withWebDismissed(mark: ReaderWebMark?): ReaderWebMarks = copy(webDismissed = mark)

    /**
     * 记入最近位置历史：同一章的旧条目被替换（避免逐段保存刷屏），
     * 其余按 [ReaderWebMark.durChapterTime] 倒序插入，超出 [READER_WEB_HISTORY_MAX] 截断。
     */
    fun withHistory(mark: ReaderWebMark): ReaderWebMarks {
        val next = ArrayList<ReaderWebMark>(minOf(history.size + 1, READER_WEB_HISTORY_MAX))
        var inserted = false
        for (old in history) {
            if (old.durChapterIndex == mark.durChapterIndex) continue
            if (!inserted && mark.durChapterTime >= old.durChapterTime) {
                next.add(mark)
                inserted = true
            }
            if (next.size >= READER_WEB_HISTORY_MAX) break
            next.add(old)
        }
        if (!inserted && next.size < READER_WEB_HISTORY_MAX) next.add(mark)
        return copy(history = next)
    }

    /** 旧数据没有历史时，用手机/电脑最后位置回填（按时间倒序、同章去重） */
    fun withBackfilledHistory(): ReaderWebMarks {
        if (history.isNotEmpty()) return this
        val out = ArrayList<ReaderWebMark>(2)
        val seed = listOfNotNull(phone, web).sortedByDescending { it.durChapterTime }
        for (mark in seed) {
            if (out.none { it.durChapterIndex == mark.durChapterIndex }) out.add(mark)
        }
        return if (out.isEmpty()) this else copy(history = out)
    }

    /** 网页端当前位置是否就是手机端忽略过的那次（章+段位置相同），是则本次不再提示 */
    fun isWebDismissed(mark: ReaderWebMark): Boolean {
        val dismissed = webDismissed ?: return false
        return dismissed.durChapterIndex == mark.durChapterIndex &&
            dismissed.durChapterPos == mark.durChapterPos
    }
}

data class ReaderWebMarksResponse(val marks: ReaderWebMarks)

/**
 * 只保留最近 [READER_WEB_HISTORY_BOOK_MAX] 本书（外加 [keepUrl]）的历史，
 * 其余书清空 history 但保留手机/电脑位置，避免偏好 JSON 随书数增长。
 */
internal fun pruneMarksHistory(
    all: Map<String, ReaderWebMarks>,
    keepUrl: String? = null,
): Map<String, ReaderWebMarks> {
    val withHistory = all.entries.filter { it.value.history.isNotEmpty() }
    if (withHistory.size <= READER_WEB_HISTORY_BOOK_MAX) return all
    val keep = withHistory
        .sortedByDescending { it.value.history.maxOf { mark -> mark.durChapterTime } }
        .take(READER_WEB_HISTORY_BOOK_MAX)
        .map { it.key }
        .toMutableSet()
    if (keepUrl != null) keep.add(keepUrl)
    return all.mapValues { (url, marks) ->
        if (marks.history.isNotEmpty() && url !in keep) marks.copy(history = emptyList()) else marks
    }
}

/**
 * 双端阅读位置记忆：按 bookUrl 持久化手机与电脑各自最后读到的位置。
 * 与「读得更多」合并后的主进度独立，供双向跳转使用。
 */
object ReaderWebMarksStore {

    private val lock = Any()

    fun all(): Map<String, ReaderWebMarks> = synchronized(lock) {
        val json = appCtx.getPrefString(PreferKey.readerWebMarks) ?: return emptyMap()
        GSON.fromJsonObject<Map<String, ReaderWebMarks>>(json).getOrElse { emptyMap() }
    }

    fun get(bookUrl: String): ReaderWebMarks =
        (all()[bookUrl] ?: ReaderWebMarks()).withBackfilledHistory()

    fun recordPhone(bookUrl: String, mark: ReaderWebMark) {
        update(bookUrl) { it.withPhone(mark).withHistory(mark) }
        postEvent(EventBus.READER_WEB_MARKS, bookUrl)
    }

    fun recordWeb(bookUrl: String, mark: ReaderWebMark) {
        update(bookUrl) { it.withWeb(mark).withHistory(mark) }
        postEvent(EventBus.READER_WEB_MARKS, bookUrl)
    }

    /** 手机端忽略本次「同步网页进度」提示：记住网页端当前位置，不同步，等网页端位置变化后再提示 */
    fun dismissWeb(bookUrl: String, mark: ReaderWebMark) {
        update(bookUrl) { it.withWebDismissed(mark) }
    }

    private fun update(bookUrl: String, transform: (ReaderWebMarks) -> ReaderWebMarks) {
        synchronized(lock) {
            val all = all().toMutableMap()
            val current = (all[bookUrl] ?: ReaderWebMarks()).withBackfilledHistory()
            all[bookUrl] = transform(current)
            val pruned = pruneMarksHistory(all, bookUrl)
            appCtx.putPrefString(PreferKey.readerWebMarks, GSON.toJson(pruned))
        }
    }
}
