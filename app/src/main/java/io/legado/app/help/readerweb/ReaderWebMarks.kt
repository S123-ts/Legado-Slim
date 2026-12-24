package io.legado.app.help.readerweb

import io.legado.app.constant.PreferKey
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import splitties.init.appCtx

/** 单端最后读到的位置：章序号 + 段首字符偏移 + 章节标题 + 时间 */
data class ReaderWebMark(
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTitle: String? = null,
    val durChapterTime: Long = 0L,
)

/** 一本书在手机与电脑各自最后读到的位置，互不覆盖 */
data class ReaderWebMarks(
    val phone: ReaderWebMark? = null,
    val web: ReaderWebMark? = null,
) {
    /** 更新手机记忆，不影响电脑记忆 */
    fun withPhone(mark: ReaderWebMark): ReaderWebMarks = copy(phone = mark)

    /** 更新电脑记忆，不影响手机记忆 */
    fun withWeb(mark: ReaderWebMark): ReaderWebMarks = copy(web = mark)
}

data class ReaderWebMarksResponse(val marks: ReaderWebMarks)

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

    fun get(bookUrl: String): ReaderWebMarks = all()[bookUrl] ?: ReaderWebMarks()

    fun recordPhone(bookUrl: String, mark: ReaderWebMark) = update(bookUrl) {
        it.withPhone(mark)
    }

    fun recordWeb(bookUrl: String, mark: ReaderWebMark) = update(bookUrl) {
        it.withWeb(mark)
    }

    private fun update(bookUrl: String, transform: (ReaderWebMarks) -> ReaderWebMarks) {
        synchronized(lock) {
            val all = all().toMutableMap()
            all[bookUrl] = transform(all[bookUrl] ?: ReaderWebMarks())
            appCtx.putPrefString(PreferKey.readerWebMarks, GSON.toJson(all))
        }
    }
}
