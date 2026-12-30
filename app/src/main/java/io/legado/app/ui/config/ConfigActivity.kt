package io.legado.app.ui.config

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.widget.ArrayAdapter
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ActivityConfigBinding
import io.legado.app.ui.book.read.config.AloudAdvancedConfigFragment
import io.legado.app.ui.book.read.config.AloudConfigFragment
import io.legado.app.ui.book.read.config.ReadAdvancedConfigFragment
import io.legado.app.ui.book.read.config.ReadConfigFragment
import io.legado.app.ui.main.rank.RankModule
import io.legado.app.utils.applyMaxContentWidth
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.observeEvent
import io.legado.app.utils.viewbindingdelegate.viewBinding

class ConfigActivity : VMBaseActivity<ActivityConfigBinding, ConfigViewModel>() {

    override val binding by viewBinding(ActivityConfigBinding::inflate)
    override val viewModel by viewModels<ConfigViewModel>()

    private val searchHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var searchView: SearchView? = null
    private lateinit var searchAdapter: ArrayAdapter<String>
    private var searchResults: List<PreferenceSearchResult> = emptyList()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.root.applyMaxContentWidth()
        binding.searchResultList.applyNavigationBarPadding()
        searchAdapter = ArrayAdapter(this, R.layout.item_config_search, mutableListOf<String>())
        binding.searchResultList.adapter = searchAdapter
        binding.searchResultList.setOnItemClickListener { _, _, position, _ ->
            val result = searchResults.getOrNull(position) ?: return@setOnItemClickListener
            val fragment = supportFragmentManager.findFragmentById(R.id.configFrameLayout)
                as? PreferenceFragmentCompat
            clearSearchResults()
            searchView?.let {
                it.setQuery("", false)
                it.clearFocus()
                it.isIconified = true
            }
            fragment?.scrollToPreference(result.preference)
        }
        // 二级页切换/返回后同步 intent 的 configTag（recreate 时恢复到当前页）并收起搜索结果
        supportFragmentManager.addOnBackStackChangedListener {
            supportFragmentManager.findFragmentById(R.id.configFrameLayout)?.tag?.let { tag ->
                intent.putExtra("configTag", tag)
            }
            resetSearchOverlay()
        }
        when (val configTag = intent.getStringExtra("configTag")) {
            ConfigTag.OTHER_CONFIG -> replaceFragment<OtherConfigFragment>(configTag)
            ConfigTag.ADVANCED_CONFIG -> replaceFragment<AdvancedConfigFragment>(configTag)
            ConfigTag.READ_CONFIG -> replaceFragment<ReadConfigFragment>(configTag)
            ConfigTag.READ_ALOUD_CONFIG -> replaceFragment<ReadAloudConfigFragment>(configTag)
            ConfigTag.READ_ADVANCED_CONFIG -> replaceFragment<ReadAdvancedConfigFragment>(configTag)
            ConfigTag.ALOUD_CONFIG -> replaceFragment<AloudConfigFragment>(configTag)
            ConfigTag.ALOUD_ADVANCED_CONFIG -> replaceFragment<AloudAdvancedConfigFragment>(configTag)
            ConfigTag.THEME_CONFIG -> replaceFragment<ThemeConfigFragment>(configTag)
            ConfigTag.THEME_COLOR_CONFIG -> replaceFragment<ThemeColorConfigFragment>(configTag)
            ConfigTag.BACKUP_CONFIG -> replaceFragment<BackupConfigFragment>(configTag)
            ConfigTag.COVER_CONFIG -> replaceFragment<CoverConfigFragment>(configTag)
            ConfigTag.COVER_FONT_CONFIG -> replaceFragment<CoverFontConfigFragment>(configTag)
            ConfigTag.WELCOME_CONFIG -> replaceFragment<WelcomeConfigFragment>(configTag)
            RankModule.SETTINGS_TAG -> replaceFragment(RankModule.settingsFragmentClass, configTag)
            else -> finish()
        }
    }

    override fun setTitle(resId: Int) {
        super.setTitle(resId)
        binding.titleBar.setTitle(resId)
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.search_view, menu)
        val sv = menu.findItem(R.id.menu_search).actionView as SearchView
        searchView = sv
        sv.apply {
            queryHint = getString(R.string.search)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean {
                    scheduleSearch(query.orEmpty(), immediate = true)
                    return true
                }

                override fun onQueryTextChange(newText: String?): Boolean {
                    scheduleSearch(newText.orEmpty())
                    return true
                }
            })
            setOnCloseListener {
                clearSearchResults()
                false
            }
        }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onDestroy() {
        searchHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    inline fun <reified T : Fragment> replaceFragment(configTag: String) {
        replaceFragment(T::class.java, configTag)
    }

    fun replaceFragment(fragmentClass: Class<out Fragment>, configTag: String) {
        intent.putExtra("configTag", configTag)
        val fragmentManager = supportFragmentManager
        val existing = fragmentManager.findFragmentById(R.id.configFrameLayout)
        @Suppress("DEPRECATION")
        val configFragment = fragmentManager.findFragmentByTag(configTag)
            ?: fragmentClass.getDeclaredConstructor().newInstance()
        if (existing === configFragment) return
        val transaction = fragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out,
            )
            .replace(R.id.configFrameLayout, configFragment, configTag)
        // 首次进入无上层页面不压栈，返回直接退出；同 Activity 内切换二级页才压栈逐级回退
        if (existing != null) {
            transaction.addToBackStack(configTag)
            resetSearchOverlay()
        }
        transaction.commit()
    }

    /** 清空搜索结果并收起搜索框（切换二级页/返回上一级时调用）。 */
    private fun resetSearchOverlay() {
        clearSearchResults()
        searchView?.let { view ->
            if (view.query?.isNotEmpty() == true) {
                view.setQuery("", false)
            }
            view.clearFocus()
            view.isIconified = true
        }
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        observeEvent<String>(EventBus.RECREATE) {
            recreate()
        }
    }

    /** 200ms 防抖实时过滤当前页全部分类子组，结果内嵌覆盖显示。 */
    private fun scheduleSearch(query: String, immediate: Boolean = false) {
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        if (query.isBlank() && !immediate) {
            clearSearchResults()
            return
        }
        val runnable = Runnable { showPreferenceSearchResults(query) }
        searchRunnable = runnable
        if (immediate) {
            runnable.run()
        } else {
            searchHandler.postDelayed(runnable, SEARCH_DEBOUNCE_MS)
        }
    }

    private fun showPreferenceSearchResults(query: String) {
        val normalizedQuery = query.trim()
        if (normalizedQuery.isEmpty()) {
            clearSearchResults()
            return
        }
        val fragment = supportFragmentManager.findFragmentById(R.id.configFrameLayout)
            as? PreferenceFragmentCompat
        val results = fragment?.preferenceScreen?.let {
            findPreferenceSearchResults(it, normalizedQuery)
        }.orEmpty()
        searchResults = results
        searchAdapter.clear()
        searchAdapter.addAll(results.map { it.label })
        searchAdapter.notifyDataSetChanged()
        binding.searchResultList.isVisible = results.isNotEmpty()
        binding.tvSearchEmpty.isVisible = results.isEmpty()
    }

    private fun clearSearchResults() {
        searchResults = emptyList()
        searchAdapter.clear()
        searchAdapter.notifyDataSetChanged()
        binding.searchResultList.isGone = true
        binding.tvSearchEmpty.isGone = true
    }

    private fun findPreferenceSearchResults(
        group: PreferenceGroup,
        query: String,
        categories: List<CharSequence> = emptyList(),
    ): List<PreferenceSearchResult> {
        val results = mutableListOf<PreferenceSearchResult>()
        repeat(group.preferenceCount) { index ->
            val preference = group.getPreference(index)
            if (!preference.isVisible) return@repeat
            if (preference is PreferenceGroup) {
                val childCategories = preference.title
                    ?.takeIf { it.isNotBlank() }
                    ?.let { categories + it }
                    ?: categories
                results += findPreferenceSearchResults(preference, query, childCategories)
                return@repeat
            }
            val matches = configPreferenceMatches(
                query,
                preference.title,
                preference.summary,
                categories,
            )
            if (!matches) {
                return@repeat
            }
            val title = preference.title?.takeIf { it.isNotBlank() }
                ?: preference.summary?.takeIf { it.isNotBlank() }
                ?: return@repeat
            results += PreferenceSearchResult(
                label = (categories + title).joinToString(" > "),
                preference = preference,
            )
        }
        return results
    }

    private data class PreferenceSearchResult(
        val label: String,
        val preference: Preference,
    ) {
        override fun toString(): String = label
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 200L
    }

}

internal fun configPreferenceMatches(
    query: String,
    title: CharSequence?,
    summary: CharSequence?,
    categories: List<CharSequence>,
): Boolean {
    if (query.isBlank()) return false
    return title?.contains(query, ignoreCase = true) == true ||
            summary?.contains(query, ignoreCase = true) == true ||
            categories.any { it.contains(query, ignoreCase = true) }
}
