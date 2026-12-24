package io.legado.app.model.rank

import io.legado.app.utils.getPrefStringSet
import io.legado.app.utils.putPrefStringSet
import splitties.init.appCtx

/**
 * 本机关注列表（按 bookId 存默认 SharedPreferences）。
 * 仅本机保留：不参与数据库同步，也不随「清理榜单缓存」清空。
 */
object RankFollows {

    private const val PREF_KEY = "rankFollowedIds"

    fun isFollowed(bookId: String): Boolean {
        return appCtx.getPrefStringSet(PREF_KEY)?.contains(bookId) == true
    }

    /** 切换关注状态，返回切换后是否已关注 */
    fun toggle(bookId: String): Boolean {
        val set = appCtx.getPrefStringSet(PREF_KEY)?.toMutableSet() ?: mutableSetOf()
        val followed = if (set.contains(bookId)) {
            set.remove(bookId)
            false
        } else {
            set.add(bookId)
            true
        }
        appCtx.putPrefStringSet(PREF_KEY, set)
        return followed
    }
}
