package io.legado.app.model.rank

import io.legado.app.constant.PreferKey
import io.legado.app.model.rank.source.fanqie.FanqieRankSource
import io.legado.app.utils.getPrefString
import splitties.init.appCtx

/**
 * 榜单来源注册表：接入新来源在 init 注册一行（或调用 register）；
 * 壳层只通过 current()/resolve() 取当前来源，不直接引用任何 source/<name> 实现。
 */
object RankSources {
    private val sources = linkedMapOf<String, RankSource>()

    init {
        register(FanqieRankSource)
    }

    @Synchronized
    fun register(source: RankSource) {
        sources[source.id] = source
    }

    @Synchronized
    internal fun unregister(id: String) {
        sources.remove(id)
    }

    @Synchronized
    fun all(): List<RankSource> = sources.values.toList()

    @Synchronized
    fun get(id: String): RankSource? = sources[id]

    /** 纯解析：按 id 取来源，未知/空回退第一个注册来源 */
    @Synchronized
    fun resolve(id: String?): RankSource? =
        get(id.orEmpty()) ?: sources.values.firstOrNull()

    /** 当前来源：读 PreferKey.rankSourceId，未设置/未知 id 回退第一个注册来源 */
    @Synchronized
    fun current(): RankSource =
        resolve(appCtx.getPrefString(PreferKey.rankSourceId).orEmpty().trim())
            ?: error("未注册任何榜单来源")
}
