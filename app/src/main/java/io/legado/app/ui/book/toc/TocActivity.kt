@file:Suppress("DEPRECATION")

package io.legado.app.ui.book.toc

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import com.google.android.material.tabs.TabLayout
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityChapterListBinding
import io.legado.app.help.book.isEpub
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.toc.rule.TxtTocRuleDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.gone
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible

class TocActivity : VMBaseActivity<ActivityChapterListBinding, TocViewModel>(),
    TxtTocRuleDialog.CallBack {

    override val binding by viewBinding(ActivityChapterListBinding::inflate)
    override val viewModel by viewModels<TocViewModel>()

    private lateinit var tabLayout: TabLayout
    private var menu: Menu? = null
    private var searchView: SearchView? = null
    private var drawerClosing = false
    private var drawerWidth = 0
    internal val drawerMode by lazy {
        intent.getBooleanExtra(EXTRA_DRAWER_MODE, false)
    }
    private val drawerPalette: TocPalette? by lazy {
        if (drawerMode) tocPalette(this) else null
    }
    private val waitDialog by lazy { WaitDialog(this) }
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            when (it.requestCode) {
                1 -> viewModel.saveBookmark(uri)
                2 -> viewModel.saveBookmarkMd(uri)
            }
        }
    }

    override fun shouldShowWindowBackground(): Boolean {
        return if (drawerMode) false else super.shouldShowWindowBackground()
    }

    /** 抽屉窗口须保持透明，背景图会铺满整个窗口盖住下层阅读页。 */
    override fun upBackgroundImage() {
        if (drawerMode) return
        super.upBackgroundImage()
    }

    /**
     * 抽屉模式使用透明主题（清单里 TocActivity 已声明 AppTheme.Transparent，ActivityRecord 才按半透明处理、
     * 下层阅读页不会被隐藏）；全屏模式仍走基类正常主题与不透明底色，行为不变。
     */
    override fun initTheme() {
        if (drawerMode) {
            setTheme(R.style.AppTheme_Transparent)
        } else {
            super.initTheme()
        }
    }

    /** 抽屉模式沿用阅读页沉浸式：隐藏系统栏，避免打开抽屉时状态栏/导航栏弹出压住内容。 */
    override fun setupSystemBar() {
        if (!drawerMode) {
            super.setupSystemBar()
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideDrawerSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 首次 hide 在窗口 attach 前可能不生效，获得焦点后再隐藏一次
        if (hasFocus && drawerMode) hideDrawerSystemBars()
    }

    private fun hideDrawerSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        tabLayout = binding.titleBar.findViewById(R.id.tab_layout)
        tabLayout.isTabIndicatorFullWidth = false
        tabLayout.setSelectedTabIndicatorColor(accentColor)
        binding.viewPager.adapter = TabFragmentPageAdapter()
        tabLayout.setupWithViewPager(binding.viewPager)
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                startSearch(tab.position, viewModel.searchKey)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabLayout.tabGravity = TabLayout.GRAVITY_CENTER
        viewModel.bookData.observe(this) {
            menu?.setGroupVisible(R.id.menu_group_text, it.isLocalTxt)
        }
        intent.getStringExtra("bookUrl")?.let {
            viewModel.initBook(it)
        }
        if (drawerMode) setupDrawerMode()
    }

    /** 阅读页目录抽屉：透明窗口 + 左对齐定宽内容 + 右侧 scrim，240ms 滑入滑出。 */
    private fun setupDrawerMode() {
        val palette = drawerPalette ?: return
        drawerWidth = minOf(340.dpToPx(), (resources.displayMetrics.widthPixels * 0.82f).toInt())
        binding.llTocContent.setBackgroundColor(palette.surface)
        binding.titleBar.setBackgroundColor(palette.header)
        binding.titleBar.setTextColor(palette.headerText)
        binding.titleBar.setColorFilter(palette.headerText)
        tabLayout.setTabTextColors(palette.headerTextMuted, palette.accentText)
        tabLayout.setSelectedTabIndicatorColor(palette.accentIcon)
        binding.vDrawerScrim.setBackgroundColor(
            ColorUtils.withAlpha(
                Color.BLACK,
                if (palette.isDarkSurface) 0.5f else 0.34f
            )
        )
        binding.llTocContent.updateLayoutParams<FrameLayout.LayoutParams> {
            width = drawerWidth
            gravity = Gravity.START or Gravity.TOP
        }
        binding.vDrawerScrim.visible()
        binding.vDrawerScrim.alpha = 0f
        binding.vDrawerScrim.setOnClickListener { closeDrawer() }
        // 横屏挖孔/刘海避让：抽屉内容只让出左侧 cutout，不改变窗口其余区域
        ViewCompat.setOnApplyWindowInsetsListener(binding.llTocContent) { view, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(cutout.left, cutout.top, 0, 0)
            insets
        }
        window.setWindowAnimations(0)
        binding.llTocContent.doOnPreDraw {
            binding.llTocContent.translationX = -drawerWidth.toFloat()
            binding.llTocContent.animate().translationX(0f)
                .setDuration(DRAWER_ANIM_DURATION)
                .setInterpolator(DecelerateInterpolator())
                .start()
            binding.vDrawerScrim.animate().alpha(1f)
                .setDuration(DRAWER_ANIM_DURATION)
                .start()
        }
    }

    private fun closeDrawer() {
        setResult(RESULT_CANCELED)
        finish()
    }

    override fun finish() {
        if (!drawerMode || drawerClosing || isFinishing) {
            super.finish()
            return
        }
        drawerClosing = true
        val content = binding.llTocContent
        content.animate().translationX(-content.width.coerceAtLeast(1).toFloat())
            .setDuration(DRAWER_ANIM_DURATION)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { finishDrawerNow() }
            .start()
        binding.vDrawerScrim.animate().alpha(0f)
            .setDuration(DRAWER_ANIM_DURATION)
            .start()
    }

    private fun finishDrawerNow() {
        super.finish()
        // 须在 finish 之后调用才生效，避免系统默认转场盖掉抽屉滑出后的透明收尾
        overridePendingTransition(0, 0)
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_toc, menu)
        this.menu = menu
        val palette = drawerPalette
        val headerColor = palette?.headerText ?: primaryTextColor
        if (palette != null) {
            // 菜单创建后再着色一次：overflow 图标在标题栏初始化时可能尚未生成
            binding.titleBar.setColorFilter(headerColor)
        }
        val search = menu.findItem(R.id.menu_search)
        searchView = (search.actionView as SearchView).apply {
            applyTint(headerColor)
            if (palette != null) {
                findViewById<TextView>(androidx.appcompat.R.id.search_src_text)?.let { text ->
                    text.setTextColor(palette.headerText)
                    text.setHintTextColor(palette.headerTextMuted)
                }
            }
            // 抽屉模式下搜索框不能超出抽屉宽度，否则会被内容容器裁掉
            maxWidth = if (drawerMode && drawerWidth > 0) {
                drawerWidth
            } else {
                resources.displayMetrics.widthPixels
            }
            onActionViewCollapsed()
            setOnCloseListener {
                tabLayout.visible()
                false
            }
            setOnSearchClickListener { tabLayout.gone() }
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean {
                    viewModel.searchKey = query
                    return false
                }

                override fun onQueryTextChange(newText: String): Boolean {
                    viewModel.searchKey = newText
                    startSearch(tabLayout.selectedTabPosition, newText)
                    return false
                }
            })
            setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchView?.isIconified = true
                }
            }
        }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        when (tabLayout.selectedTabPosition) {
            1 -> {
                menu.setGroupVisible(R.id.menu_group_bookmark, true)
                menu.setGroupVisible(R.id.menu_group_toc, false)
                menu.setGroupVisible(R.id.menu_group_text, false)
            }

            2 -> {
                menu.setGroupVisible(R.id.menu_group_bookmark, false)
                menu.setGroupVisible(R.id.menu_group_toc, false)
                menu.setGroupVisible(R.id.menu_group_text, false)
            }

            else -> {
                menu.setGroupVisible(R.id.menu_group_bookmark, false)
                menu.setGroupVisible(R.id.menu_group_toc, true)
                menu.setGroupVisible(
                    R.id.menu_group_text,
                    viewModel.bookData.value?.isLocalTxt == true
                )
            }
        }
        menu.findItem(R.id.menu_reverse_toc)?.isChecked = viewModel.bookData.value?.run {
            if (isEpub || isPdf) getReverseToc() else getReverseTocDisplay()
        } == true
        menu.findItem(R.id.menu_use_replace)?.isChecked =
            AppConfig.tocUiUseReplace
        menu.findItem(R.id.menu_load_word_count)?.isChecked =
            AppConfig.tocCountWords
        menu.findItem(R.id.menu_split_long_chapter)?.isChecked =
            viewModel.bookData.value?.getSplitLongChapter() == true
        menu.findItem(R.id.menu_expand_toc)?.isChecked =
            viewModel.bookData.value?.getTocExpanded() != false
        return super.onMenuOpened(featureId, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_toc_regex -> showDialogFragment(
                TxtTocRuleDialog(viewModel.bookData.value?.tocUrl)
            )

            R.id.menu_split_long_chapter -> {
                viewModel.bookData.value?.let { book ->
                    item.isChecked = !item.isChecked
                    book.setSplitLongChapter(item.isChecked)
                    upBookAndToc(book)
                }
            }

            R.id.menu_expand_toc -> {
                val expanded = !item.isChecked
                item.isChecked = expanded
                viewModel.setTocExpanded(expanded)
            }

            R.id.menu_reverse_toc -> viewModel.reverseToc {
                viewModel.chapterListCallBack?.upChapterList(
                    searchView?.query?.toString(),
                    resetCollapse = true,
                    replaceAll = true,
                )
            }

            R.id.menu_use_replace -> {
                AppConfig.tocUiUseReplace = !item.isChecked
                viewModel.chapterListCallBack?.clearDisplayTitle()
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
            }

            R.id.menu_load_word_count -> {
                AppConfig.tocCountWords = !item.isChecked
                viewModel.upChapterListAdapter()
            }

            R.id.menu_export_bookmark -> exportDir.launch {
                requestCode = 1
            }

            R.id.menu_export_md -> exportDir.launch {
                requestCode = 2
            }

            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun onTocRegexDialogResult(tocRegex: String) {
        viewModel.bookData.value?.let { book ->
            book.tocUrl = tocRegex
            upBookAndToc(book)
        }
    }

    private fun upBookAndToc(book: Book) {
        waitDialog.show()
        viewModel.upBookTocRule(book) {
            waitDialog.dismiss()
            if (ReadBook.book == book) {
                if (it == null) {
                    ReadBook.upMsg(null)
                } else {
                    ReadBook.upMsg("LoadTocError:${it.localizedMessage}")
                }
            }
        }
    }

    private fun startSearch(position: Int, searchKey: String?) {
        when (position) {
            1 -> viewModel.startBookmarkSearch(searchKey)
            2 -> viewModel.startHighlightSearch(searchKey)
            else -> viewModel.startChapterListSearch(searchKey)
        }
    }

    private inner class TabFragmentPageAdapter :
        FragmentPagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getItem(position: Int): Fragment {
            return when (position) {
                1 -> BookmarkFragment()
                2 -> HighlightFragment()
                else -> ChapterListFragment()
            }
        }

        override fun getCount(): Int {
            return 3
        }

        override fun getPageTitle(position: Int): CharSequence {
            return when (position) {
                1 -> getString(R.string.bookmark)
                2 -> getString(R.string.highlight_tab)
                else -> getString(R.string.chapter_list)
            }
        }

    }

    companion object {
        const val EXTRA_DRAWER_MODE = "drawerMode"
        private const val DRAWER_ANIM_DURATION = 240L
    }

}
