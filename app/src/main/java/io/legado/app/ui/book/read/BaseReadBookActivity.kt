package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppConst.charsets
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityBookReadBinding
import io.legado.app.databinding.DialogDownloadChoiceBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.DialogSimulatedReadingBinding
import io.legado.app.help.book.cacheLocalUri
import io.legado.app.help.book.savePreservingCustomCoverUrl
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.model.CacheBook
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.ui.book.read.config.BgTextConfigDialog
import io.legado.app.ui.book.read.config.ClickActionConfigDialog
import io.legado.app.ui.book.read.config.PaddingConfigDialog
import io.legado.app.ui.book.read.config.PageKeyDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.ReaderBottomSheetDialogFragment
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.FileDoc
import io.legado.app.utils.find
import io.legado.app.utils.getPrefString
import io.legado.app.utils.gone
import io.legado.app.utils.isTv
import io.legado.app.utils.setLightStatusBar
import io.legado.app.utils.setNavigationBarColorAuto
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.setOnApplyWindowInsetsListenerCompat
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@SuppressLint("InflateParams", "SetTextI18n")
fun Context.showBookDownloadDialog(book: Book) {
    alert(titleResource = R.string.offline_cache) {
        val alertBinding = DialogDownloadChoiceBinding
            .inflate(LayoutInflater.from(this@showBookDownloadDialog))
            .apply {
                editStart.setText((book.durChapterIndex + 1).toString())
                editEnd.setText(book.totalChapterNum.toString())
            }
        customView { alertBinding.root }
        okButton {
            alertBinding.run {
                val start = editStart.text!!.toString().let {
                    if (it.isEmpty()) 0 else it.toInt()
                }
                val end = editEnd.text!!.toString().let {
                    if (it.isEmpty()) book.totalChapterNum else it.toInt()
                }
                CacheBook.start(this@showBookDownloadDialog, book, start - 1, end - 1)
            }
        }
        cancelButton()
    }
}

/**
 * 阅读界面
 */
abstract class BaseReadBookActivity :
    VMBaseActivity<ActivityBookReadBinding, ReadBookViewModel>(imageBg = false) {

    override val binding by viewBinding(ActivityBookReadBinding::inflate)
    override val viewModel by viewModels<ReadBookViewModel>()
    protected val menuLayoutIsVisible
        get() = bottomDialog > 0 || binding.readMenu.isVisible || binding.searchMenu.bottomMenuVisible

    /** 当前阅读页底部面板凭证：统一托管 bottomDialog，弹窗不再自行增删计数 */
    var activeReaderPanel: DialogFragment? = null
        private set

    val bottomDialog: Int
        get() = if (activeReaderPanel != null) 1 else 0

    /**
     * 统一打开阅读页底部面板：先移交凭证再关闭旧面板，旧面板迟到的 onDismiss 不会清掉新引用。
     */
    fun openReaderPanel(panel: DialogFragment) {
        val old = activeReaderPanel
        activeReaderPanel = panel
        if (old != null && old !== panel) {
            old.dismissAllowingStateLoss()
        }
        panel.show(supportFragmentManager, panel::class.java.simpleName)
        onBottomDialogChange()
    }

    /** 面板关闭时由弹窗回调：只有仍是当前凭证才清空并通知 */
    fun closeReaderPanel(panel: DialogFragment) {
        if (activeReaderPanel === panel) {
            activeReaderPanel = null
            if (!isFinishing && !isDestroyed) {
                onBottomDialogChange()
            }
        }
    }

    /**
     * 查找阅读面板下最顶层仍在展示的子 DialogFragment（字体选择、提示、引擎选择等三级弹窗
     * 走父面板的 childFragmentManager，不在 [activeReaderPanel] 凭证内）。
     * 返回键应先关闭它们，避免父面板先被关闭导致层级错乱或子弹窗残留。
     */
    fun findTopChildDialog(panel: Fragment): DialogFragment? {
        val children = panel.childFragmentManager.fragments
        for (i in children.indices.reversed()) {
            val child = children[i]
            if (!child.isAdded) continue
            findTopChildDialog(child)?.let { return it }
            if (child is DialogFragment && child.dialog?.isShowing == true) return child
        }
        return null
    }

    private val selectBookFolderResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            ReadBook.book?.let { book ->
                FileDoc.fromUri(uri, true).find(book.originName)?.let { doc ->
                    AppConfig.importBookPath = uri.toString()
                    LocalBook.withParserCacheInvalidated(book) {
                        book.cacheLocalUri(doc.uri)
                    }
                    viewModel.loadChapterList(book)
                } ?: ReadBook.upMsg("找不到文件")
            }
        } ?: ReadBook.upMsg("没有权限访问")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ReadBook.msg = null
        setOrientation()
        upLayoutInDisplayCutoutMode()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Activity 重建（切系统字号/深浅模式）后 FragmentManager 会恢复已打开的面板，
            // 回填凭证，避免菜单态误判与再开面板时双面板叠加
            supportFragmentManager.fragments.forEach { fragment ->
                if (fragment.isAdded && (fragment is ReaderBottomSheetDialogFragment ||
                        fragment is ClickActionConfigDialog)
                ) {
                    activeReaderPanel = fragment
                }
            }
        }
        // 阅读页内容延伸进系统栏，由 PageView / 浮层自行按 insets 避让（覆盖 BaseActivity.setupSystemBar 的 fit 设置）
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.navigationBar.setOnApplyWindowInsetsListenerCompat { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updateLayoutParams {
                height = insets.bottom
            }
            windowInsets
        }
    }

    override fun setupSystemBar() {
        super.setupSystemBar()
        // 配置变化 / 多窗口切换时 BaseActivity 会重新调用 setupSystemBar，这里保持阅读页始终 edge-to-edge
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.navigationBar.setBackgroundColor(bottomBackground)
        viewModel.permissionDenialLiveData.observe(this) {
            selectBookFolderResult.launch {
                mode = HandleFileContract.DIR_SYS
                title = "选择书籍所在文件夹"
            }
        }
        if (!LocalConfig.readHelpVersionIsLast) {
            if (isTv) {
                showCustomPageKeyConfig()
            } else {
                showClickRegionalConfig()
            }
        }
    }

    private fun onBottomDialogChange() {
        when (bottomDialog) {
            // 对话框可能在关闭前先回到阅读菜单。
            0 -> if (menuLayoutIsVisible) onMenuShow() else onMenuHide()
            1 -> onMenuShow()
        }
    }

    open fun onMenuShow() {

    }

    open fun onMenuHide() {

    }

    fun showPaddingConfig() {
        openReaderPanel(PaddingConfigDialog())
    }

    fun showBgTextConfig() {
        openReaderPanel(BgTextConfigDialog())
    }

    fun showClickRegionalConfig() {
        openReaderPanel(ClickActionConfigDialog())
    }

    private fun showCustomPageKeyConfig() {
        showDialogFragment<PageKeyDialog>()
    }

    @SuppressLint("SourceLockedOrientationActivity")
    fun setOrientation() {
        when (AppConfig.screenOrientation) {
            "0" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            "1" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "2" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "3" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
            "4" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "5" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        }
    }

    fun upSystemUiVisibility(
        isInMultiWindow: Boolean,
        toolBarHide: Boolean = true,
        useBgMeanColor: Boolean = false
    ) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (toolBarHide && ReadBookConfig.hideNavigationBar) {
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }
        if (toolBarHide && ReadBookConfig.hideStatusBar) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
        if (toolBarHide) {
            setLightStatusBar(ReadBookConfig.durConfig.curStatusIconDark())
        } else {
            val statusBarColor =
                if (AppConfig.readBarStyleFollowPage
                    && ReadBookConfig.durConfig.curBgType() == 0
                    || useBgMeanColor
                ) {
                    ReadBookConfig.bgMeanColor
                } else {
                    ThemeStore.statusBarColor(this, AppConfig.isTransparentStatusBar)
                }
            setLightStatusBar(ColorUtils.isColorLight(statusBarColor))
        }
    }

    override fun upNavigationBarColor() {
        upNavigationBar()
        when {
            binding.readMenu.isVisible -> super.upNavigationBarColor()
            binding.searchMenu.bottomMenuVisible -> super.upNavigationBarColor()
            bottomDialog > 0 -> super.upNavigationBarColor()
            !AppConfig.immNavigationBar -> super.upNavigationBarColor()
            else -> setNavigationBarColorAuto(ReadBookConfig.bgMeanColor)
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun upNavigationBar() {
        binding.navigationBar.gone(!menuLayoutIsVisible)
    }

    fun keepScreenOn(on: Boolean) {
        val isScreenOn =
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (on == isScreenOn) return
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun upLayoutInDisplayCutoutMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                // 窗口固定延伸进刘海（SHORT_EDGES），是否让正文避开刘海由 PageView 按旧开关合并计算
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun showDownloadDialog() {
        ReadBook.book?.let { showBookDownloadDialog(it) }
    }

    fun showSimulatedReading() {
        val book = ReadBook.book ?: return
        val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        val alertBinding = DialogSimulatedReadingBinding.inflate(layoutInflater).apply {
            srEnabled.isChecked = book.getReadSimulating()
            editStart.setText(book.getStartChapter().toString())
            editNum.setText(book.getDailyChapters().toString())
            startDate.setText(book.getStartDate()?.format(dateFormatter))
            startDate.isFocusable = false
            startDate.isCursorVisible = false
            startDate.setOnClickListener {
                val localStartDate = runCatching {
                    LocalDate.parse(startDate.text)
                }.getOrDefault(LocalDate.now())
                val datePickerDialog = DatePickerDialog(
                    root.context,
                    { _, yy, mm, dayOfMonth ->
                        // 使用Java 8的日期和时间API来格式化日期
                        val date = LocalDate.of(yy, mm + 1, dayOfMonth) // Java 8的LocalDate，月份从1开始
                        val formattedDate = date.format(dateFormatter)
                        startDate.setText(formattedDate)
                    }, localStartDate.year,
                    localStartDate.monthValue - 1,
                    localStartDate.dayOfMonth
                )
                datePickerDialog.show()
            }
        }
        alert(titleResource = R.string.simulated_reading) {
            customView { alertBinding.root }
            okButton {
                alertBinding.run {
                    val start = editStart.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val num = editNum.text.toString().toIntOrNull()?.coerceAtLeast(1)
                        ?: book.totalChapterNum.coerceAtLeast(1)
                    val enabled = srEnabled.isChecked
                    val date = startDate.text.toString().let {
                        if (it.isEmpty()) LocalDate.now()
                        else runCatching { LocalDate.parse(it, dateFormatter) }
                            .getOrDefault(LocalDate.now())
                    }
                    book.setStartDate(date)
                    book.setDailyChapters(num)
                    book.setStartChapter(start)
                    book.setReadSimulating(enabled)
                    book.savePreservingCustomCoverUrl()
                    ReadBook.clearTextChapter()
                    viewModel.initData(intent)
                }
            }
            cancelButton()
        }
    }

    fun showCharsetConfig() {
        alert(R.string.set_charset) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "charset"
                editView.setFilterValues(charsets)
                editView.setText(ReadBook.book?.charset)
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    ReadBook.setCharset(it)
                }
            }
            cancelButton()
        }
    }

    fun showPageAnimConfig(success: () -> Unit) {
        val items = arrayListOf<String>()
        items.add(getString(R.string.btn_default_s))
        items.add(getString(R.string.page_anim_cover))
        items.add(getString(R.string.page_anim_slide))
        items.add(getString(R.string.page_anim_simulation))
        items.add(getString(R.string.page_anim_scroll))
        items.add(getString(R.string.page_anim_none))
        selector(R.string.page_anim, items) { _, i ->
            ReadBook.book?.setPageAnim(i - 1)
            success()
        }
    }

    fun isPrevKey(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return false
        }
        val prevKeysStr = getPrefString(PreferKey.prevKeys)
        return prevKeysStr?.split(",")?.contains(keyCode.toString()) ?: false
    }

    fun isNextKey(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return false
        }
        val nextKeysStr = getPrefString(PreferKey.nextKeys)
        return nextKeysStr?.split(",")?.contains(keyCode.toString()) ?: false
    }
}
