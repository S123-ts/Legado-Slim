package io.legado.app.ui.config

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.rank.RankRepository
import io.legado.app.model.rank.RankSources
import io.legado.app.ui.rank.RankBlockedActivity
import io.legado.app.ui.rank.RankCategoryActivity
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.putPrefString
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.launch
import splitties.init.appCtx
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RankConfigFragment : PreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_rank)
        upValues()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.setTitle(R.string.rank_setting)
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        listView.setEdgeEffectColor(primaryColor)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                RankRepository.syncing.collect { upSyncStatus(it) }
            }
        }
    }

    /** 同步中/上次同步时间（状态值，不写说明文字） */
    private fun upSyncStatus(syncing: Boolean) {
        findPreference<Preference>("rankDbSync")?.summary = when {
            syncing -> getString(R.string.rank_db_sync_running)
            RankRepository.lastSyncTime() > 0L -> getString(
                R.string.rank_db_sync_last,
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(
                    Date(RankRepository.lastSyncTime())
                )
            )
            else -> null
        }
    }

    override fun onDestroy() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        upValues()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "rankSource" -> {
                showSourceSelector()
                return true
            }

            "rankFetchScope" -> return true

            "rankCategories" -> {
                startActivity<RankCategoryActivity>()
                return true
            }

            PreferKey.rankFetchSize -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.rank_fetch_size))
                    .setMinValue(20)
                    .setMaxValue(100)
                    .setValue(RankRepository.fetchSize())
                    .show {
                        appCtx.putPrefInt(PreferKey.rankFetchSize, it)
                        upValues()
                    }
                return true
            }

            "rankDbSync" -> {
                doDbSync()
                return true
            }

            "rankBlockedManage" -> {
                startActivity<RankBlockedActivity>()
                return true
            }

            "rankClearCache" -> {
                doClearCache()
                return true
            }
        }
        return super.onPreferenceTreeClick(preference)
    }

    /** 多来源时才启用切换；默认仅一个来源不显示该项 */
    private fun showSourceSelector() {
        val sources = RankSources.all()
        if (sources.size <= 1) return
        val labels = sources.map { it.displayName }
        requireContext().selector(labels) { _, index ->
            val selected = sources.getOrNull(index) ?: return@selector
            appCtx.putPrefString(PreferKey.rankSourceId, selected.id)
            upValues()
        }
    }

    /** 点击即同步（不弹确认框，与网页端一致）；syncAll 内部处理地址校验与结果提示 */
    private fun doDbSync() {
        if (!RankRepository.syncAll()) {
            appCtx.toastOnUi(R.string.rank_db_sync_syncing)
        }
    }

    /** 点击即清缓存（不弹确认框，与网页端一致） */
    private fun doClearCache() {
        // 清缓存在仓库单例 scope 内执行，不随设置页销毁取消
        RankRepository.clearCacheAsync {
            appCtx.toastOnUi(R.string.rank_clear_cache_done)
        }
    }

    /** 地址只显示主机名（含端口），单行不截断；解析失败不显示摘要 */
    private fun urlSummary(url: String?): String? {
        val uri = runCatching { URI(url?.trim().orEmpty()) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        return if (uri.port > 0) "$host:${uri.port}" else host
    }

    /** 只展示当前值（不写说明性文字） */
    private fun upValues() {
        findPreference<Preference>("rankSource")?.apply {
            isVisible = RankSources.all().size > 1
            summary = RankSources.current().displayName
        }
        findPreference<Preference>("rankFetchScope")?.summary =
            getString(R.string.rank_fetch_scope_value)
        findPreference<Preference>("rankCategories")?.summary =
            getString(R.string.rank_categories_selected, RankRepository.selectedCategoryCount())
        findPreference<Preference>(PreferKey.rankFetchSize)?.summary =
            RankRepository.fetchSize().toString()
        findPreference<Preference>("rankApiUrl")?.summary = urlSummary(RankRepository.rankApiUrl())
        findPreference<Preference>("rankMetaApiUrl")?.summary =
            urlSummary(RankRepository.metaApiUrl())
        findPreference<Preference>("rankDbSyncUrl")?.summary =
            urlSummary(RankRepository.dbSyncUrl())
        upSyncStatus(RankRepository.syncing.value)
    }
}
