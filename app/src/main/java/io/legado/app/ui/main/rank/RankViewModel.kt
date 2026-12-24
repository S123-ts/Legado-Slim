package io.legado.app.ui.main.rank

import android.app.Application
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.PreferKey
import io.legado.app.model.rank.RankFilter
import io.legado.app.model.rank.RankFilterState
import io.legado.app.model.rank.RankRepository
import io.legado.app.utils.getPrefBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RankViewModel(application: Application) : BaseViewModel(application) {

    private val app: Application = application

    private val _filterState = MutableStateFlow(RankFilter.load(app))
    val filterState: StateFlow<RankFilterState> = _filterState.asStateFlow()

    fun updateFilter(state: RankFilterState) {
        val normalized = RankFilter.normalizeWord(state)
        _filterState.value = normalized
        RankFilter.save(app, normalized)
    }

    /**
     * 进入榜单页：
     * - 缓存为空（rankLastRefreshTime == 0）→ 当天首次进入无视 rankAutoRefresh 强制抓一次；
     *   抓过（无论成败）当天不再自动重试，避免断网时每次进页面反复发 N 类请求，需手动刷新；
     * - 缓存非空 → rankAutoRefresh 开且当天尚未自动刷新（rankLastAutoRefreshDate != 今天）才抓；
     *   每天只自动触发一次，当天再进只读缓存、仅手动刷新；
     * - 不抓时尝试后台补作者信息。
     */
    fun ensureAutoRefresh() {
        if (RankRepository.refreshing.value) return
        val last = RankRepository.lastRefreshTime()
        val autoDate = RankRepository.lastAutoRefreshDate()
        val notAutoRefreshedToday = autoDate != RankRepository.today()
        val shouldRefresh = if (last == 0L) {
            notAutoRefreshedToday
        } else {
            app.getPrefBoolean(PreferKey.rankAutoRefresh, true) && notAutoRefreshedToday
        }
        if (shouldRefresh) {
            RankRepository.refreshAll(fromAuto = true)
        } else {
            RankRepository.enrichMeta()
        }
    }
}
