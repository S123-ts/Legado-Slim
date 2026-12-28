package io.legado.app.ui.main

import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.main.bookshelf.shelf.BookshelfFragment
import io.legado.app.ui.main.explore.ExploreFragment
import io.legado.app.ui.main.my.MyFragment
import io.legado.app.ui.main.rss.RssFragment

class MainTab(
    val menuId: Int,                              // 底部菜单 item id
    val skinSlot: String,                         // 底栏皮肤槽位名
    val isVisible: () -> Boolean,                 // 动态可见性（showDiscovery / showRSS）
    val fragmentId: () -> Int,                    // 稳定 fragment 标识（书架固定 0）
    val createFragment: (Int) -> Fragment,        // 入参 position
    val matches: (Fragment, Int) -> Boolean,      // fragment 与当前 fragmentId 是否匹配
    val onReselect: ((Fragment?) -> Unit)? = null,
    /** 再次点击已选中 Tab 时直接触发 onReselect（不要求 300ms 内连点两次） */
    val reselectDirect: Boolean = false,
    val onRecreate: ((Fragment?) -> Unit)? = null,
)

object MainTabRegistry {
    private const val ID_BOOKSHELF = 0
    private const val ID_EXPLORE = 1
    private const val ID_RSS = 2
    private const val ID_MY = 3

    private val bookshelfTab = MainTab(
        menuId = R.id.menu_bookshelf, skinSlot = "bookshelf",
        isVisible = { true },
        fragmentId = { ID_BOOKSHELF },
        createFragment = { pos -> BookshelfFragment(pos) },
        matches = { f, _ -> f is BookshelfFragment },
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

    /** 固定顺序：书架、[发现]、[RSS]、我的；榜单入口在订阅页头部（RankModule.start），不占底栏 */
    private val tabs: List<MainTab> = listOf(bookshelfTab, exploreTab, rssTab, myTab)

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
