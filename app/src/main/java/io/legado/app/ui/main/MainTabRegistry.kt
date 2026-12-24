package io.legado.app.ui.main

import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1
import io.legado.app.ui.main.bookshelf.style2.BookshelfFragment2
import io.legado.app.ui.main.bookshelf.style3.BookshelfFragment3
import io.legado.app.ui.main.explore.ExploreFragment
import io.legado.app.ui.main.my.MyFragment
import io.legado.app.ui.main.rank.RankModule
import io.legado.app.ui.main.rss.RssFragment

class MainTab(
    val menuId: Int,                              // 底部菜单 item id
    val skinSlot: String,                         // 底栏皮肤槽位名
    val isVisible: () -> Boolean,                 // 动态可见性（showDiscovery / showRSS）
    val fragmentId: () -> Int,                    // 稳定 fragment 标识（书架按分组样式 11/12/13）
    val createFragment: (Int) -> Fragment,        // 入参 position
    val matches: (Fragment, Int) -> Boolean,      // fragment 与当前 fragmentId 是否匹配
    val onReselect: ((Fragment?) -> Unit)? = null,
    /** 再次点击已选中 Tab 时直接触发 onReselect（不要求 300ms 内连点两次） */
    val reselectDirect: Boolean = false,
    val onRecreate: ((Fragment?) -> Unit)? = null,
)

object MainTabRegistry {
    private const val ID_BOOKSHELF = 0
    private const val ID_BOOKSHELF1 = 11
    private const val ID_BOOKSHELF2 = 12
    private const val ID_BOOKSHELF3 = 13
    private const val ID_EXPLORE = 1
    private const val ID_RSS = 2
    private const val ID_MY = 3

    private fun bookshelfStyleId(): Int = when (AppConfig.bookGroupStyle) {
        1 -> ID_BOOKSHELF2
        2 -> ID_BOOKSHELF3
        else -> ID_BOOKSHELF1
    }

    private val bookshelfTab = MainTab(
        menuId = R.id.menu_bookshelf, skinSlot = "bookshelf",
        isVisible = { true },
        fragmentId = { bookshelfStyleId() },
        createFragment = { pos ->
            when (bookshelfStyleId()) {
                ID_BOOKSHELF2 -> BookshelfFragment2(pos)
                ID_BOOKSHELF3 -> BookshelfFragment3(pos)
                else -> BookshelfFragment1(pos)
            }
        },
        matches = { f, fid ->
            when (fid) {
                ID_BOOKSHELF2 -> f is BookshelfFragment2
                ID_BOOKSHELF3 -> f is BookshelfFragment3
                else -> f is BookshelfFragment1
            }
        },
        onReselect = { f -> (f as? BaseBookshelfFragment)?.gotoTop() },
        onRecreate = { f -> (f as? BaseBookshelfFragment)?.upSort() },
    )

    private val exploreTab = MainTab(
        menuId = R.id.menu_discovery, skinSlot = "home",
        isVisible = { AppConfig.showDiscovery },
        fragmentId = { ID_EXPLORE },
        createFragment = { pos -> ExploreFragment(pos) },
        matches = { f, _ -> f is ExploreFragment },
        onReselect = { f -> (f as? ExploreFragment)?.compressExplore() },
    )

    private val rssTab = MainTab(
        menuId = R.id.menu_rss, skinSlot = "notes",
        isVisible = { AppConfig.showRSS },
        fragmentId = { ID_RSS },
        createFragment = { pos -> RssFragment(pos) },
        matches = { f, _ -> f is RssFragment },
    )

    private val myTab = MainTab(
        menuId = R.id.menu_my_config, skinSlot = "settings",
        isVisible = { true },
        fragmentId = { ID_MY },
        createFragment = { pos -> MyFragment(pos) },
        matches = { f, _ -> f is MyFragment },
    )

    /** 固定顺序：书架、[发现]、榜单、[RSS]、我的；删除榜单模块只需删 RankModule.tab() 这一项与 import */
    private val tabs: List<MainTab> = listOf(bookshelfTab, exploreTab, RankModule.tab(), rssTab, myTab)

    fun visibleTabs(): List<MainTab> = tabs.filter { it.isVisible() }
    fun findByMenuId(menuId: Int): MainTab? = tabs.firstOrNull { it.menuId == menuId }
    fun indexOfMenu(menuId: Int): Int = visibleTabs().indexOfFirst { it.menuId == menuId }
    fun tabAt(position: Int): MainTab? = visibleTabs().getOrNull(position)
    fun fragmentIdAt(position: Int): Int = tabAt(position)?.fragmentId() ?: ID_BOOKSHELF
    fun skinSlots(): Map<Int, String> = tabs.associate { it.menuId to it.skinSlot }
    fun defaultHomeMenuId(key: String): Int? = when (key) {
        "bookshelf" -> R.id.menu_bookshelf
        "explore" -> R.id.menu_discovery
        "rss" -> R.id.menu_rss
        "my" -> R.id.menu_my_config
        else -> null
    }
}
