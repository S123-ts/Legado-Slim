package io.legado.app.ui.main.rank

import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.ui.config.RankConfigFragment
import io.legado.app.ui.main.MainTab

/**
 * 榜单模块单一入口：共享层只通过本对象接入（Tab 注册、设置页入口）。
 * 删除榜单模块时删本包与共享层对 RankModule 的引用即可。
 */
object RankModule {
    const val TAB_ID = 4
    const val SETTINGS_PREF_KEY = "rankSetting"   // 对应 pref_main.xml 的 android:key
    const val SETTINGS_TAG = "rankConfig"         // 对应 ConfigActivity 的 configTag
    const val TAB_SLOT = "rank"                   // 底栏皮肤槽位

    fun tab(): MainTab = MainTab(
        menuId = R.id.menu_rank,
        skinSlot = TAB_SLOT,
        isVisible = { true },
        fragmentId = { TAB_ID },
        createFragment = { position -> RankFragment(position) },
        matches = { fragment, _ -> fragment is RankFragment },
        onReselect = { fragment -> (fragment as? RankFragment)?.gotoTop() },
        reselectDirect = true
    )

    val settingsFragmentClass: Class<out Fragment> get() = RankConfigFragment::class.java
}
