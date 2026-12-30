package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.databinding.ViewReadMenuBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.source.getSourceType
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.Selector
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.buttonDisabledColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.ReadBook
import io.legado.app.model.SourceCallBack
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.widget.popupActionMenu
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.ConstraintModify
import io.legado.app.utils.activity
import io.legado.app.utils.applyTint
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.modifyBegin
import io.legado.app.utils.openUrl
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.startActivity
import io.legado.app.utils.visible
import splitties.views.onClick
import splitties.views.onLongClick
import androidx.core.graphics.toColorInt
import io.legado.app.constant.BookType
import io.legado.app.utils.buildMainHandler

/**
 * 阅读界面菜单
 */
class ReadMenu @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    var canShowMenu: Boolean = false
    private val callBack: CallBack get() = activity as CallBack
    private val binding = ViewReadMenuBinding.inflate(LayoutInflater.from(context), this, true)
    private val chapterNameTextSize = binding.tvChapterName.textSize
    private var confirmSkipToChapter: Boolean = false
    /** 收起动画进行中；Activity 用它避免朗读浮条在菜单滑出途中被状态事件重新显示。 */
    var isMenuOutAnimating = false
    /** 逻辑目标态：true=展开，false=收起。用于中途反向时从当前 translationY 接续。 */
    private var menuTargetVisible = false
    /** 动画代次：快速连点时过期回调不再置 INVISIBLE / 触发结束逻辑。 */
    private var menuAnimToken = 0
    private val menuInterpolator = ReadMotion.MENU_INTERPOLATOR
    private val MENU_IN_DURATION = ReadMotion.DURATION_MENU_IN
    private val MENU_OUT_DURATION = ReadMotion.DURATION_MENU_OUT
    private val immersiveMenu: Boolean
        get() = AppConfig.readBarStyleFollowPage && ReadBookConfig.durConfig.curBgType() == 0
    private var bgColor: Int = if (immersiveMenu) {
        kotlin.runCatching {
            ReadBookConfig.durConfig.curBgStr().toColorInt()
        }.getOrDefault(context.bottomBackground)
    } else {
        context.bottomBackground
    }
    private var textColor: Int = if (immersiveMenu) {
        ReadBookConfig.durConfig.curTextColor()
    } else {
        context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
    }

    private var bottomBackgroundList: ColorStateList = Selector.colorBuild()
        .setDefaultColor(bgColor)
        .setPressedColor(ColorUtils.darkenColor(bgColor))
        .create()
    private var onMenuOutEnd: (() -> Unit)? = null
    private val showFloatingButton
        get() = context.getPrefBoolean(
            PreferKey.showFloatingButton,
            false
        )

    init {
        initView()
        upBrightnessState()
        bindEvent()
    }

    private fun initView(reset: Boolean = false) = binding.run {
        upNightIcon()
        tvCustomBtn.setColorFilter(context.accentColor)
        if (immersiveMenu) {
            val lightTextColor = ColorUtils.withAlpha(ColorUtils.lightenColor(textColor), 0.75f)
            titleBar.setTextColor(textColor)
            titleBar.setBackgroundColor(bgColor)
            titleBar.setColorFilter(textColor)
            tvChapterName.setTextColor(lightTextColor)
            tvChapterUrl.setTextColor(lightTextColor)
        } else if (reset) {
            val bgColor = context.primaryColor
            val textColor = context.primaryTextColor
            titleBar.setTextColor(textColor)
            titleBar.setBackgroundColor(bgColor)
            titleBar.setColorFilter(textColor)
            tvChapterName.setTextColor(textColor)
            tvChapterUrl.setTextColor(textColor)
        }
        val brightnessBackground = GradientDrawable()
        brightnessBackground.cornerRadius = 5F.dpToPx()
        brightnessBackground.setColor(ColorUtils.adjustAlpha(bgColor, 0.5f))
        llBrightness.background = brightnessBackground
        if (AppConfig.isEInkMode) {
            titleBar.setBackgroundResource(R.drawable.bg_eink_border_bottom)
            llBottomBg.setBackgroundResource(R.drawable.bg_eink_border_top)
        } else {
            llBottomBg.setBackgroundColor(bgColor)
        }
        fabSearch.backgroundTintList = bottomBackgroundList
        fabSearch.setColorFilter(textColor)
        fabAutoPage.backgroundTintList = bottomBackgroundList
        fabAutoPage.setColorFilter(textColor)
        fabReplaceRule.backgroundTintList = bottomBackgroundList
        fabReplaceRule.setColorFilter(textColor)
        fabNightTheme.backgroundTintList = bottomBackgroundList
        fabNightTheme.setColorFilter(textColor)
        val chapterTextColor = Selector.colorBuild()
            .setDefaultColor(textColor)
            .setDisabledColor(ColorUtils.withAlpha(textColor, 0.4f))
            .create()
        tvPre.setTextColor(chapterTextColor)
        tvNext.setTextColor(chapterTextColor)
        ivCatalog.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvCatalog.setTextColor(textColor)
        ivReadAloud.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvReadAloud.setTextColor(textColor)
        ivFont.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvFont.setTextColor(textColor)
        ivNight.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvNight.setTextColor(textColor)
        ivMore.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        tvMore.setTextColor(textColor)
        vwBrightnessPosAdjust.setColorFilter(textColor, PorterDuff.Mode.SRC_IN)
        seekBrightness.applyTint(context.accentColor)
        llBrightness.setOnClickListener(null)
        seekBrightness.post {
            seekBrightness.progress = AppConfig.readBrightness
        }
        if (AppConfig.showReadTitleBarAddition) {
            titleBarAddition.visible()
        } else {
            titleBarAddition.gone()
        }
        updateTitleAdditionLayout()
        upBrightnessVwPos()
        /**
         * 确保视图不被导航栏遮挡
         */
        applyNavigationBarPadding()
    }

    fun reset() {
        upColorConfig()
        initView(true)
    }

    fun refreshMenuColorFilter() {
        if (immersiveMenu) {
            binding.titleBar.setColorFilter(textColor)
        }
    }

    private fun upColorConfig() {
        bgColor = if (immersiveMenu) {
            kotlin.runCatching {
                ReadBookConfig.durConfig.curBgStr().toColorInt()
            }.getOrDefault(context.bottomBackground)
        } else {
            context.bottomBackground
        }
        textColor = if (immersiveMenu) {
            ReadBookConfig.durConfig.curTextColor()
        } else {
            context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor))
        }
        bottomBackgroundList = Selector.colorBuild()
            .setDefaultColor(bgColor)
            .setPressedColor(ColorUtils.darkenColor(bgColor))
            .create()
    }

    fun upBrightnessState() {
        if (followSystemBrightness(context)) {
            binding.ivBrightnessAuto.setColorFilter(context.accentColor)
            binding.seekBrightness.isEnabled = false
        } else {
            binding.ivBrightnessAuto.setColorFilter(context.buttonDisabledColor)
            binding.seekBrightness.isEnabled = true
        }
        setScreenBrightness(AppConfig.readBrightness.toFloat())
    }

    /** 夜间键与浮动夜间按钮按当前主题切换图标 */
    private fun upNightIcon() = binding.run {
        val res = if (AppConfig.isNightTheme) R.drawable.ic_daytime else R.drawable.ic_brightness
        fabNightTheme.setImageResource(res)
        ivNight.setImageResource(res)
    }

    fun upFloatingButtonState() {
        // 关闭时用 GONE 不占位：INVISIBLE 会让 bottom_menu 顶部凭空高出 72dp，底部朗读条/浮条随之悬空
        binding.llFloatingButton.isVisible = showFloatingButton
    }

    /** 手机与网页阅读位置不一致时，在菜单顶部显示「同步网页进度」入口（含「不提示」） */
    fun upWebSyncBadge(show: Boolean, label: String? = null) {
        if (show && !label.isNullOrBlank()) {
            binding.tvWebSyncBadge.text = label
        }
        ReadMotion.fadeVisible(binding.llWebSyncBadge, show, offsetDp = -4f)
    }

    /**
     * 系统亮度监听，在高阳光亮度时启用
     */
    private var contentObserver: ContentObserver? = null
    fun setScreenBrightness(value: Float) {
        activity?.run {
            fun setBrightness(value: Float) {
                val params = window.attributes
                params.screenBrightness = value
                window.attributes = params
            }
            val autoBrightness = BRIGHTNESS_OVERRIDE_NONE
            if (followSystemBrightness(context) || value == autoBrightness) {
                setBrightness(autoBrightness)
                return
            }
            val brightness = if (value < 1f) 0.004f else value / 255f
            var isSunMax = false
            if (brightness == 1f) {
                val sysBrightness = getCurrentBrightness(context)
                if (sysBrightness == 255) {
                    isSunMax = true
                }
            }
            if (isSunMax) {
                contentObserver = object : ContentObserver(buildMainHandler()) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        super.onChange(selfChange, uri)
                        if (contentObserver == null) return
                        if (uri == Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)) {
                            val sysBrightness = getCurrentBrightness(context)
                            if (sysBrightness < 200) {
                                setBrightness(brightness)
                                contentObserver?.let {
                                    context.contentResolver.unregisterContentObserver(it)
                                }
                                contentObserver = null
                            } else if (sysBrightness < 255) {
                                setBrightness(brightness)
                            } else {
                                setBrightness(autoBrightness)
                            }
                        }
                    }
                }
                val brightnessUri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)
                context.contentResolver.registerContentObserver(
                    brightnessUri,
                    false,
                    contentObserver!!
                )
                setBrightness(autoBrightness)
            } else {
                setBrightness(brightness)
            }
        }
    }

    private fun getCurrentBrightness(context: Context): Int {
        return try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS
            )
        } catch (_: Settings.SettingNotFoundException) {
            -1
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        contentObserver?.let {
            context.contentResolver.unregisterContentObserver(it)
            contentObserver = null
        }
    }

    fun runMenuIn(anim: Boolean = !AppConfig.isEInkMode) {
        // 收起动画被入场打断时取消挂起的收起回调并清动画标记，避免残留到下一次收起/永久吞掉收起
        onMenuOutEnd = null
        isMenuOutAnimating = false
        val showAnim = anim && !AppConfig.isEInkMode
        val token = ++menuAnimToken
        val resumeFromHidden = !menuTargetVisible
        menuTargetVisible = true
        this.visible()
        binding.titleBar.visible()
        binding.bottomMenu.visible()
        // 菜单已可见后再回调：onMenuShow 里的浮条/徽标按 isVisible 判断，提前回调会让浮条先淡出再淡入
        callBack.onMenuShow()
        binding.tvSourceAction.text =
            ReadBook.bookSource?.bookSourceName ?: context.getString(R.string.book_source)
        binding.tvSourceAction.isGone = ReadBook.isLocalBook
        binding.tvCustomBtn.isVisible =
            !ReadBook.isLocalBook && ReadBook.bookSource?.customButton == true
        callBack.upSystemUiVisibility()
        binding.llFloatingButton.isVisible = showFloatingButton
        binding.titleBar.animate().cancel()
        binding.bottomMenu.animate().cancel()
        if (!showAnim) {
            finishMenuIn()
            return
        }
        if (resumeFromHidden) {
            binding.titleBar.alpha = 0f
            binding.bottomMenu.alpha = 0f
        }
        // 首帧 read_menu 可能为 gone，高度要在布局前取（doOnPreDraw）；高度为 0 时直接落终态
        binding.root.doOnPreDraw {
            if (menuAnimToken != token) return@doOnPreDraw
            val titleHeight = binding.titleBar.height.toFloat()
            val bottomHeight = binding.bottomMenu.height.toFloat()
            if (titleHeight <= 0f && bottomHeight <= 0f) {
                finishMenuIn()
                return@doOnPreDraw
            }
            if (resumeFromHidden) {
                binding.titleBar.translationY = -titleHeight
                binding.bottomMenu.translationY = bottomHeight
            }
            binding.titleBar.animate().translationY(0f).alpha(1f)
                .setDuration(MENU_IN_DURATION)
                .setInterpolator(menuInterpolator)
                .withEndAction {
                    if (menuAnimToken == token) finishMenuIn()
                }.start()
            binding.bottomMenu.animate().translationY(0f).alpha(1f)
                .setDuration(MENU_IN_DURATION)
                .setInterpolator(menuInterpolator)
                .start()
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun finishMenuIn() {
        binding.titleBar.translationY = 0f
        binding.titleBar.alpha = 1f
        binding.bottomMenu.translationY = 0f
        binding.bottomMenu.alpha = 1f
        binding.vwMenuBg.setOnClickListener { runMenuOut() }
        callBack.upSystemUiVisibility()
        if (!LocalConfig.readMenuHelpVersionIsLast) {
            callBack.showHelp()
        }
        callBack.onMenuShowEnd()
    }

    fun runMenuOut(anim: Boolean = !AppConfig.isEInkMode, onMenuOutEnd: (() -> Unit)? = null) {
        if (onMenuOutEnd != null) {
            // 收起动画进行中再次调用不能丢掉本次回调：与挂起回调串行合并，动画结束统一执行
            val pending = this.onMenuOutEnd
            this.onMenuOutEnd = if (pending == null) onMenuOutEnd else {
                { pending(); onMenuOutEnd() }
            }
        }
        if (isMenuOutAnimating) {
            return
        }
        val showAnim = anim && !AppConfig.isEInkMode
        val token = ++menuAnimToken
        menuTargetVisible = false
        callBack.onMenuHide()
        if (this.isVisible) {
            isMenuOutAnimating = true
            binding.vwMenuBg.setOnClickListener(null)
            binding.titleBar.animate().cancel()
            binding.bottomMenu.animate().cancel()
            if (!showAnim) {
                finishMenuOut()
                return
            }
            binding.titleBar.animate().translationY(-binding.titleBar.height.toFloat()).alpha(0f)
                .setDuration(MENU_OUT_DURATION)
                .setInterpolator(menuInterpolator)
                .start()
            binding.bottomMenu.animate().translationY(binding.bottomMenu.height.toFloat()).alpha(0f)
                .setDuration(MENU_OUT_DURATION)
                .setInterpolator(menuInterpolator)
                .withEndAction {
                    if (menuAnimToken == token) finishMenuOut()
                }.start()
        } else {
            // 菜单本就不可见：没有动画收尾可挂，立即消费回调，避免泄漏到下一次收起
            dispatchMenuOutEnd()
        }
    }

    private fun finishMenuOut() {
        binding.titleBar.animate().cancel()
        binding.bottomMenu.animate().cancel()
        binding.titleBar.translationY = 0f
        binding.titleBar.alpha = 1f
        binding.bottomMenu.translationY = 0f
        binding.bottomMenu.alpha = 1f
        this.invisible()
        binding.titleBar.invisible()
        binding.bottomMenu.invisible()
        canShowMenu = false
        isMenuOutAnimating = false
        dispatchMenuOutEnd()
        callBack.upSystemUiVisibility()
        callBack.onMenuHideEnd()
    }

    private fun dispatchMenuOutEnd() {
        val callback = onMenuOutEnd
        onMenuOutEnd = null
        callback?.invoke()
    }

    private fun bindEvent() = binding.run {
        vwMenuBg.setOnClickListener { runMenuOut() }
        tvWebSyncBadge.setOnClickListener { callBack.syncToWebProgress() }
        tvWebSyncDismiss.setOnClickListener { callBack.dismissWebSyncProgress() }
        titleBar.toolbar.setOnClickListener {
            callBack.openBookInfoActivity()
        }
        val chapterViewClickListener = OnClickListener {
            if (ReadBook.isLocalBook) {
                return@OnClickListener
            }
            if (AppConfig.readUrlInBrowser) {
                context.openUrl(tvChapterUrl.text.toString().substringBefore(",{"))
            } else {
                Coroutine.async {
                    context.startActivity<WebViewActivity> {
                        val url = tvChapterUrl.text.toString()
                        val bookSource = ReadBook.bookSource
                        putExtra("title", tvChapterName.text)
                        putExtra("url", url)
                        putExtra("sourceOrigin", bookSource?.bookSourceUrl)
                        putExtra("sourceName", bookSource?.bookSourceName)
                        putExtra("sourceType", bookSource?.getSourceType())
                    }
                }
            }
        }
        val chapterViewLongClickListener = OnLongClickListener {
            if (ReadBook.isLocalBook) {
                return@OnLongClickListener true
            }
            context.alert(R.string.open_fun) {
                setMessage(R.string.use_browser_open)
                okButton {
                    AppConfig.readUrlInBrowser = true
                }
                noButton {
                    AppConfig.readUrlInBrowser = false
                }
            }
            true
        }
        tvChapterName.setOnClickListener(chapterViewClickListener)
        tvChapterName.setOnLongClickListener(chapterViewLongClickListener)
        tvChapterUrl.setOnClickListener(chapterViewClickListener)
        tvChapterUrl.setOnLongClickListener(chapterViewLongClickListener)
        tvCustomBtn.setOnClickListener {
            val book = ReadBook.book ?: return@setOnClickListener
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
            activity?.let { activity ->
                SourceCallBack.callBackBtn(
                    activity,
                    SourceCallBack.CLICK_CUSTOM_BUTTON,
                    ReadBook.bookSource,
                    book,
                    chapter,
                    BookType.text
                )
            }
        }
        tvCustomBtn.setOnLongClickListener {
            val book = ReadBook.book ?: return@setOnLongClickListener true
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, ReadBook.durChapterIndex)
            activity?.let { activity ->
                SourceCallBack.callBackBtn(
                    activity,
                    SourceCallBack.LONG_CLICK_CUSTOM_BUTTON,
                    ReadBook.bookSource,
                    book,
                    chapter,
                    BookType.text
                )
            }
            true
        }
        tvSourceAction.onClick {
            val hasLogin = ReadBook.bookSource?.hasLogin() == true
            val canPay = hasLogin
                    && ReadBook.curTextChapter?.isVip == true
                    && ReadBook.curTextChapter?.isPay != true
            popupActionMenu(context) {
                item(context.getString(R.string.login), "login", hasLogin)
                item(context.getString(R.string.chapter_pay), "chapterPay", canPay)
                item(context.getString(R.string.edit_book_source), "editSource")
                item(context.getString(R.string.disable_book_source), "disableSource")
            }.show(tvSourceAction) { action ->
                when (action) {
                    "login" -> callBack.showLogin()
                    "chapterPay" -> callBack.payAction()
                    "editSource" -> callBack.openSourceEditActivity()
                    "disableSource" -> callBack.disableSource()
                }
            }
        }
        ivBrightnessAuto.setOnClickListener {
            context.putPrefBoolean(PreferKey.followSystemBrightness, !followSystemBrightness(context))
            upBrightnessState()
        }
        seekBrightness.setOnSeekBarChangeListener(object : SeekBarChangeListener {

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    setScreenBrightness(progress.toFloat())
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                AppConfig.readBrightness = seekBar.progress
            }

        })
        vwBrightnessPosAdjust.setOnClickListener {
            AppConfig.brightnessVwPos = !AppConfig.brightnessVwPos
            upBrightnessVwPos()
        }
        seekReadPage.setOnSeekBarChangeListener(object : SeekBarChangeListener {

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                binding.vwMenuBg.setOnClickListener(null)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                binding.vwMenuBg.setOnClickListener { runMenuOut() }
                when (AppConfig.progressBarBehavior) {
                    "page" -> ReadBook.skipToPage(seekBar.progress)
                    "chapter" -> {
                        if (confirmSkipToChapter) {
                            callBack.skipToChapter(seekBar.progress)
                        } else {
                            context.alert("章节跳转确认", "确定要跳转章节吗？") {
                                yesButton {
                                    confirmSkipToChapter = true
                                    callBack.skipToChapter(seekBar.progress)
                                }
                                noButton {
                                    upSeekBar()
                                }
                                onCancelled {
                                    upSeekBar()
                                }
                            }
                        }
                    }
                }
            }

        })

        fabSearch.setOnClickListener {
            runMenuOut {
                callBack.openSearchActivity(null)
            }
        }

        fabAutoPage.setOnClickListener {
            runMenuOut {
                callBack.autoPage()
            }
        }

        fabReplaceRule.setOnClickListener { callBack.openReplaceRule() }

        fabNightTheme.setOnClickListener { toggleNightTheme() }

        tvPre.setOnClickListener { ReadBook.moveToPrevChapter(upContent = true, toLast = false) }

        tvNext.setOnClickListener { ReadBook.moveToNextChapter(true) }

        llCatalog.setOnClickListener {
            runMenuOut {
                callBack.openChapterList()
            }
        }

        llReadAloud.setOnClickListener {
            runMenuOut {
                if (BaseReadAloudService.isRun) {
                    callBack.showReadAloudDialog()
                } else {
                    callBack.onClickReadAloud()
                }
            }
        }
        llReadAloud.onLongClick {
            runMenuOut {
                callBack.showReadAloudDialog()
            }
        }
        // Aa 设置
        llFont.setOnClickListener {
            runMenuOut {
                callBack.showReadStyle()
            }
        }
        // 夜间一键切换（主栏恢复；备忘与更多设置分别进溢出菜单 / Aa 面板）
        llNight.setOnClickListener { toggleNightTheme() }
        // 更多：直接复用现有溢出菜单（ReaderMenuConfig 配置项）
        llMore.setOnClickListener { callBack.showReaderOverflowMenu(llMore) }
    }

    private fun toggleNightTheme() {
        AppConfig.isNightTheme = !AppConfig.isNightTheme
        ThemeConfig.applyDayNight(context)
        upNightIcon()
    }

    fun upBookView() {
        binding.titleBar.title = ReadBook.book?.name
        ReadBook.curTextChapter?.let {
            binding.tvChapterName.text = it.title
            binding.tvChapterName.visible()
            if (!ReadBook.isLocalBook) {
                binding.tvChapterUrl.text = it.chapter.getAbsoluteURL()
            } else {
                binding.tvChapterUrl.text = null
                binding.tvChapterUrl.gone()
            }
            updateTitleAdditionLayout()
            upSeekBar()
            binding.tvPre.isEnabled = ReadBook.durChapterIndex != 0
            binding.tvNext.isEnabled = ReadBook.durChapterIndex != ReadBook.simulatedChapterSize - 1
        } ?: let {
            binding.tvChapterName.gone()
            binding.tvChapterUrl.gone()
        }
    }

    private fun updateTitleAdditionLayout() = binding.run {
        val chapterNameOnly = AppConfig.showReadTitleChapterNameOnly
        val scaledDensity = resources.displayMetrics.scaledDensity
        val hasChapterUrl = !tvChapterUrl.text.isNullOrBlank()
        tvChapterName.gravity = Gravity.CENTER_VERTICAL
        tvChapterUrl.gravity = Gravity.CENTER_VERTICAL
        tvChapterName.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            chapterNameTextSize + if (chapterNameOnly) 2f * scaledDensity else 0f
        )
        tvChapterUrl.alpha = if (chapterNameOnly && hasChapterUrl) 0f else 1f
        if (hasChapterUrl) {
            tvChapterUrl.visible()
        } else {
            tvChapterUrl.gone()
        }
        ConstraintSet().apply {
            clone(titleBarAddition)
            val bottomTarget = if (tvChapterUrl.isGone) {
                R.id.tv_chapter_name
            } else {
                R.id.tv_chapter_url
            }
            // 仅章节名时让名称上下贴满（wrap_content 居中），替代原先 doOnLayout 里的二次 translationY 居中
            if (chapterNameOnly) {
                connect(
                    R.id.tv_chapter_name,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM
                )
            } else {
                clear(R.id.tv_chapter_name, ConstraintSet.BOTTOM)
            }
            connect(R.id.tv_custom_btn, ConstraintSet.BOTTOM, bottomTarget, ConstraintSet.BOTTOM)
            connect(R.id.tv_source_action, ConstraintSet.BOTTOM, bottomTarget, ConstraintSet.BOTTOM)
            applyTo(titleBarAddition)
        }
    }

    fun upSeekBar() {
        binding.seekReadPage.apply {
            when (AppConfig.progressBarBehavior) {
                "page" -> {
                    ReadBook.curTextChapter?.let {
                        max = it.pageSize.minus(1)
                        progress = ReadBook.durPageIndex
                    }
                }

                "chapter" -> {
                    max = ReadBook.simulatedChapterSize - 1
                    progress = ReadBook.durChapterIndex
                }
            }
        }
    }

    fun setSeekPage(seek: Int) {
        binding.seekReadPage.progress = seek
    }

    fun setAutoPage(autoPage: Boolean) = binding.run {
        if (autoPage) {
            ReadMotion.switchIcon(fabAutoPage, R.drawable.ic_auto_page_stop)
            fabAutoPage.contentDescription = context.getString(R.string.auto_next_page_stop)
        } else {
            ReadMotion.switchIcon(fabAutoPage, R.drawable.ic_auto_page)
            fabAutoPage.contentDescription = context.getString(R.string.auto_next_page)
        }
        fabAutoPage.setColorFilter(textColor)
    }

    private fun upBrightnessVwPos() {
        if (AppConfig.brightnessVwPos) {
            binding.root.modifyBegin()
                .clear(R.id.ll_brightness, ConstraintModify.Anchor.LEFT)
                .rightToRightOf(R.id.ll_brightness, R.id.vw_menu_root)
                .commit()
        } else {
            binding.root.modifyBegin()
                .clear(R.id.ll_brightness, ConstraintModify.Anchor.RIGHT)
                .leftToLeftOf(R.id.ll_brightness, R.id.vw_menu_root)
                .commit()
        }
    }

    interface CallBack {
        fun autoPage()
        fun openReplaceRule()
        fun openChapterList()
        fun openSearchActivity(searchWord: String?)
        fun openSourceEditActivity()
        fun openBookInfoActivity()
        fun showReadStyle()
        fun showBookMemo()
        /** 弹出阅读溢出菜单（复用 Activity 的 showReaderOverflowMenu） */
        fun showReaderOverflowMenu(anchor: View)
        fun showReadAloudDialog()
        fun upSystemUiVisibility()
        fun onClickReadAloud()
        fun showHelp()
        fun showLogin()
        fun payAction()
        fun disableSource()
        fun skipToChapter(index: Int)
        fun syncToWebProgress()
        /** 忽略本次同步提示：不同步，等网页端位置变化后再提示 */
        fun dismissWebSyncProgress()
        fun onMenuShow()
        fun onMenuHide()
        /** 入场动画结束、底栏已完成布局。用于依赖底栏高度的浮层重新定位。 */
        fun onMenuShowEnd()
        /** 收起动画结束、菜单已不可见。用于底部浮层回落到屏幕底部。 */
        fun onMenuHideEnd()
    }

}

/** 与 Aa 面板「随系统亮度」共用同一开关；旧 key 仅作未迁移时的回退默认 */
internal fun followSystemBrightness(context: Context): Boolean =
    context.getPrefBoolean(
        PreferKey.followSystemBrightness,
        context.getPrefBoolean("brightnessAuto", true)
    )
