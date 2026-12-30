package io.legado.app.ui.book.read

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewReadAloudFloatBarBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.readerOverlayBackgroundColor
import io.legado.app.model.BookCover
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.dpToPx
import kotlin.math.abs

/** 书内是否显示悬浮朗读控件。关闭后正文保持干净，控制入口在菜单「朗读」。 */
private const val READER_ALOUD_CONTROLS_VISIBLE = true
/** 浮条高度，按钮按此高度取触摸区。 */
private const val BAR_HEIGHT_DP = 44
/** 左侧封面缩略图直径。 */
private const val COVER_SIZE_DP = 36
/** 浮条按钮尺寸，图标 24dp、内边距 8dp，视觉间距收紧。 */
private const val BUTTON_SIZE_DP = 40
private const val BUTTON_PADDING_DP = 8
/** 悬浮球直径，与全局朗读球一致。 */
private const val BALL_SIZE_DP = 48
/** 浮条与屏幕边缘的最小间距。 */
private const val EDGE_MARGIN_DP = 8

/**
 * 书内朗读控制：随阅读菜单一起出现/收起（不常驻、不定时隐藏）。
 * 跟随与脱离朗读位置都显示同一条 封面/暂停/设置/关闭 胶囊，点封面打开控制面板；
 * 关闭后在菜单里留一个封面圆球作「听」入口，可从当前页重新开始。
 */
class ReadAloudControls(
    private val binding: ViewReadAloudFloatBarBinding,
    private val refresh: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onOpenPanel: () -> Unit,
    private val onStartReadAloud: () -> Unit,
    private val bottomInset: () -> Int,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val bar = binding.root
    private val barContent = binding.llAloudBar
    private val context = bar.context
    private val prefs = context.defaultSharedPreferences
    private val parent get() = bar.parent as ViewGroup

    /** 用户从浮条关闭听书后显示「听」重开按钮。 */
    private var launcherVisible = false
    /** 当前浮条形态：长条 / 「听」圆球；形态互换时轻淡入，避免尺寸跳变硬切。 */
    private enum class BarMode { NONE, BAR, BALL }
    private var barMode = BarMode.NONE
    /** 已加载封面，避免重复设置造成闪烁。 */
    private var coverKey: String? = null
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var initialX = 0f
    private var initialY = 0f
    /** 拖动开始时缓存底栏高度，避免拖动中每帧遍历视图树。 */
    private var dragBottomInset = 0

    private val layoutListener =
        View.OnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (view === parent && right - left != oldRight - oldLeft && bar.isVisible) {
                refresh()
            }
            if (!dragging) position()
        }

    init {
        prefs.registerOnSharedPreferenceChangeListener(this)
        // 旧默认 90% 会透出正文；按版本戳只迁移一次，理由见 LocalConfig.needResetAloudOpacity
        if (LocalConfig.needResetAloudOpacity &&
            prefs.getInt(PreferKey.readAloudControlsOpacity, 100) == 90
        ) {
            prefs.edit().putInt(PreferKey.readAloudControlsOpacity, 100).apply()
        }
        bar.addOnLayoutChangeListener(layoutListener)
        parent.addOnLayoutChangeListener(layoutListener)
        listOf(binding.ivAloudCover, binding.ivAloudBall).forEach { view ->
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            view.clipToOutline = true
        }
        listOf(
            binding.vAloudDragHandle,
            binding.ivAloudCover,
            binding.ivPauseAloud,
            binding.ivAloudSettings,
            binding.ivAloudClose,
        ).forEach { it.setOnTouchListener(::onTouch) }
        binding.ivAloudCover.setOnClickListener { onOpenPanel() }
        binding.ivAloudSettings.setOnClickListener { onOpenSettings() }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key?.startsWith("readAloudControls") == true) {
            if (key == PreferKey.readAloudControlsX || key == PreferKey.readAloudControlsY) {
                position()
            } else {
                refresh()
            }
        }
    }

    fun update(chromeVisible: Boolean) {
        val isRun = BaseReadAloudService.isRun
        if (!isRun) {
            updateLauncher(chromeVisible)
            return
        }
        val visible = READER_ALOUD_CONTROLS_VISIBLE &&
            ReadAloudBarVisibility.shouldShow(isRun, chromeVisible)
        // 浮条用 x/y 绝对定位（会改写 translationY），显隐只做透明度淡入淡出，不叠位移
        if (visible) switchBarMode(BarMode.BAR)
        ReadMotion.fadeVisible(bar, visible)
        if (!visible) return

        val showPause = prefs.getBoolean(PreferKey.readAloudControlsPause, true)
        binding.ivAloudCover.isVisible = true
        binding.ivPauseAloud.isVisible = showPause
        binding.ivAloudSettings.isVisible = true
        // 关闭键与暂停开关解耦：任何状态下都能一步停止听书
        binding.ivAloudClose.isVisible = true
        ReadMotion.switchIcon(
            binding.ivPauseAloud,
            if (BaseReadAloudService.pause) R.drawable.ic_play_24dp else R.drawable.ic_pause_24dp,
        )
        binding.ivPauseAloud.contentDescription = context.getString(
            if (BaseReadAloudService.pause) R.string.resume else R.string.pause,
        )
        val background = context.readerOverlayBackgroundColor()
        val foreground = context.getPrimaryTextColor(ColorUtils.isColorLight(background))
        val opacity = prefs.getInt(PreferKey.readAloudControlsOpacity, 100).coerceIn(0, 100) / 100f
        (barContent.background?.mutate() as? GradientDrawable)?.apply {
            setColor(ColorUtils.withAlpha(background, opacity))
            setStroke(1.dpToPx(), ColorUtils.withAlpha(foreground, if (AppConfig.isEInkMode) 1f else .25f))
        }
        binding.ivPauseAloud.setColorFilter(foreground)
        binding.ivAloudSettings.setColorFilter(foreground)
        binding.ivAloudClose.setColorFilter(foreground)
        loadCover()
        updateSize(showPause)
        position()
        // 阅读菜单底栏与浮条同批布局；等布局完成后再按菜单高度校正一次
        bar.doOnLayout { if (bar.isVisible) position() }
    }

    /** 关闭听书后在书内右侧显示「听」重开按钮。 */
    fun showLauncher() {
        launcherVisible = true
        refresh()
    }

    /** 从「听」按钮重新开始朗读时收起重开按钮。 */
    fun hideLauncher() {
        launcherVisible = false
    }

    /** 「听」入口复用同一个封面圆球，随阅读菜单出现，不做常驻。 */
    private fun updateLauncher(chromeVisible: Boolean) {
        if (!launcherVisible || !chromeVisible) {
            barMode = BarMode.NONE
            ReadMotion.fadeVisible(bar, false)
            return
        }
        switchBarMode(BarMode.BALL)
        binding.ivAloudBall.setOnClickListener { onStartReadAloud() }
        val size = BALL_SIZE_DP.dpToPx()
        bar.updateLayoutParams<FrameLayout.LayoutParams> {
            this.width = size
            this.height = size
        }
        loadCover()
        val insets = ViewCompat.getRootWindowInsets(parent)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val edge = EDGE_MARGIN_DP.dpToPx()
        val right = (parent.width - (insets?.right ?: 0) - size - edge).coerceAtLeast(edge)
        val top = (parent.height * 0.72f).toInt().coerceIn(
            edge,
            (parent.height - (insets?.bottom ?: 0) - size - edge).coerceAtLeast(edge),
        )
        bar.x = right.toFloat()
        bar.y = top.toFloat()
        ReadMotion.fadeVisible(bar, true)
        // 尺寸从长条切到 48dp 会重排布局，等布局完成后再按新的左边界重新定位
        bar.doOnLayout {
            if (launcherVisible && !BaseReadAloudService.isRun && bar.isVisible) {
                bar.x = right.toFloat()
                bar.y = top.toFloat()
            }
        }
    }

    /** 长条与「听」球互换时轻淡入，避免尺寸跳变硬切；淡入由调用方的 fadeVisible 统一启动。 */
    private fun switchBarMode(mode: BarMode) {
        if (barMode == mode) return
        barMode = mode
        binding.llAloudBar.isVisible = mode == BarMode.BAR
        binding.llAloudBallGroup.isVisible = mode == BarMode.BALL
        if (bar.isVisible) {
            bar.alpha = 0f
        }
    }

    private fun updateSize(showPause: Boolean) {
        val height = BAR_HEIGHT_DP.dpToPx()
        val button = BUTTON_SIZE_DP.dpToPx()
        val padding = BUTTON_PADDING_DP.dpToPx()
        val edge = 4.dpToPx()
        val width = edge + COVER_SIZE_DP.dpToPx() +
            button * (if (showPause) 3 else 2) + edge
        bar.updateLayoutParams<FrameLayout.LayoutParams> {
            this.width = width
            this.height = height
        }
        (barContent.background as? GradientDrawable)?.cornerRadius = height / 2f
        listOf(binding.ivPauseAloud, binding.ivAloudSettings, binding.ivAloudClose).forEach {
            it.minimumWidth = 0
            it.minimumHeight = 0
            it.updateLayoutParams<LinearLayout.LayoutParams> {
                this.width = button
                this.height = button
                gravity = Gravity.CENTER_VERTICAL
            }
            it.setPadding(padding, padding, padding, padding)
        }
    }

    /** 同一本书只加载一次封面，避免重复设置造成闪烁。 */
    private fun loadCover() {
        val cover = ReadAloud.readAloudCover
        val key = cover ?: ""
        if (coverKey == key) return
        coverKey = key
        val targets = listOf(binding.ivAloudCover, binding.ivAloudBall)
        if (cover.isNullOrBlank()) {
            targets.forEach { it.setImageDrawable(BookCover.defaultDrawable) }
            return
        }
        targets.forEach {
            BookCover.load(context, cover)
                .circleCrop()
                .into(it)
        }
    }

    /** 恢复默认位置：清除拖动记忆，下次显示时回到左下角。 */
    fun resetPosition() {
        prefs.edit()
            .remove(PreferKey.readAloudControlsX)
            .remove(PreferKey.readAloudControlsY)
            .apply()
    }

    private fun safeBounds(): FloatArray {
        val insets = ViewCompat.getRootWindowInsets(parent)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val edge = EDGE_MARGIN_DP.dpToPx()
        // 浮条随阅读菜单出现，必须让在底部工具栏上方
        val inset = (if (dragging) dragBottomInset else bottomInset()).coerceAtLeast(0)
        val left = (insets?.left ?: 0).toFloat() + edge
        val top = (insets?.top ?: 0).toFloat() + edge
        return floatArrayOf(left, top,
            (parent.width - (insets?.right ?: 0) - bar.width - edge).toFloat().coerceAtLeast(left),
            (parent.height - (insets?.bottom ?: 0) - bar.height - edge - inset - 8.dpToPx())
                .toFloat().coerceAtLeast(top))
    }

    private fun position() {
        // 停止态的「听」球位置由 updateLauncher 设定，这里不参与
        if (!BaseReadAloudService.isRun) return
        if (bar.width == 0 || parent.height == 0 || dragging) return
        val (left, top, right, bottom) = safeBounds()
        val dock = prefs.getBoolean(PreferKey.readAloudControlsDock, false)
        var x = prefs.getFloat(PreferKey.readAloudControlsX, 0f)
        x = if (x.isFinite()) x.coerceIn(0f, 1f) else 0f
        if (dock) x = if (x < .5f) 0f else 1f
        val y = prefs.getFloat(PreferKey.readAloudControlsY, -1f)
        bar.x = left + (right - left) * x
        bar.y = if (y.isFinite() && y >= 0f) top + (bottom - top) * y.coerceIn(0f, 1f)
            else bottom
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun onTouch(view: View, event: MotionEvent): Boolean {
        if (!prefs.getBoolean(PreferKey.readAloudControlsDrag, false)) {
            // 拖动关闭时热区仍吃掉触摸，防止点空隙穿透到正文误翻页或收起菜单；按钮各自走原生点击
            return view === binding.vAloudDragHandle
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                initialX = bar.x
                initialY = bar.y
                dragging = false
                dragBottomInset = bottomInset()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                    dragging = true
                    MotionEvent.obtain(event).run {
                        action = MotionEvent.ACTION_CANCEL
                        view.onTouchEvent(this)
                        recycle()
                    }
                }
                if (dragging) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    val (left, top, right, bottom) = safeBounds()
                    bar.x = (initialX + dx).coerceIn(left, right)
                    bar.y = (initialY + dy).coerceIn(top, bottom)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val (left, top, right, bottom) = safeBounds()
                    val x = (bar.x - left) / (right - left).coerceAtLeast(1f)
                    val y = (bar.y - top) / (bottom - top).coerceAtLeast(1f)
                    prefs.edit().putFloat(PreferKey.readAloudControlsX, x)
                        .putFloat(PreferKey.readAloudControlsY, y).apply()
                }
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                position()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                position()
            }
        }
        // 交回原生点击/长按处理；拖动时上面的 CANCEL 已抑制两者
        view.onTouchEvent(event)
        return true
    }

    fun dispose() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        bar.removeOnLayoutChangeListener(layoutListener)
        // onDestroy 时视图可能已从父容器移除，bar.parent 为 null 时强转 ViewGroup 会崩
        (bar.parent as? ViewGroup)?.removeOnLayoutChangeListener(layoutListener)
    }
}
