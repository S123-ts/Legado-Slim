package io.legado.app.ui.readaloud

import android.annotation.SuppressLint
import android.graphics.Outline
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewGlobalReadAloudBarBinding
import io.legado.app.model.BookCover
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.observeEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 全局朗读悬浮球：可拖动，松手吸附到屏幕左边缘或右边缘，并记住所在侧与纵向位置。
 * 单击展开控制面板，长按直接播放/暂停，省去展开再点的两步。
 * 阅读页自身已有悬浮控件，故在 ReadBookActivity 上不挂载，避免重复。
 */
object GlobalReadAloudBar {

    private const val TAG = "global_read_aloud_ball"
    private const val DIALOG_TAG = "globalReadAloudDialog"
    private const val PREF_BALL_TOP = "globalReadAloudBallTop"
    private const val PREF_BALL_LEFT = "globalReadAloudBallLeft"
    private const val EDGE_MARGIN_DP = 8f
    private const val DEFAULT_TOP_RATIO = 0.55f

    /** 布局未测量时的高度兜底，与 view_global_read_aloud_bar.xml 的 64dp 保持一致。 */
    private const val BALL_FALLBACK_DP = 64f

    /**
     * 正在被拖动的球。按 View 记录而非单个全局监听：多 Activity 栈时各自判断自己的球，
     * 不会用另一个界面的拖动状态把本界面的球拽回边缘。弱引用键避免拖住 Activity。
     */
    private val draggingBalls: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    fun attach(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (container.findViewWithTag<View>(TAG) != null) return

        val binding = ViewGlobalReadAloudBarBinding.inflate(activity.layoutInflater)
        val ball = binding.root
        ball.tag = TAG
        val edge = (EDGE_MARGIN_DP * activity.resources.displayMetrics.density).toInt()
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            // 水平位置统一用 marginStart 表示：贴左为 edge，贴右为容器宽减球宽，不再切换 gravity
            gravity = Gravity.TOP or Gravity.START
            marginStart = edge
            topMargin = activity.getPrefInt(PREF_BALL_TOP, -1)
        }
        container.addView(ball, params)
        // 封面按圆形裁切；默认封面是 3:4 矩形，不裁会顶出球体
        binding.ivGlobalAloudIcon.run {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }

        val touchListener = BallTouchListener(activity, container, ball, edge, draggingBalls)
        ball.setOnTouchListener(touchListener)
        // 旋转或容器尺寸变化后重新夹回可视范围；拖动过程中不要抢位置
        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!touchListener.isDragging) {
                applyPosition(activity, ball, container, edge)
            }
        }
        container.post { applyPosition(activity, ball, container, edge) }

        ball.setOnClickListener {
            if (activity.supportFragmentManager.findFragmentByTag(DIALOG_TAG) == null) {
                GlobalReadAloudDialog().show(activity.supportFragmentManager, DIALOG_TAG)
            }
        }

        refresh(activity)
        activity.observeEvent<Int>(EventBus.ALOUD_STATE) { refresh(activity) }
    }

    /** 按记忆的左右侧摆放并夹在可视范围内；球只贴左或贴右，不会停在中间挡正文。 */
    private fun applyPosition(
        activity: AppCompatActivity,
        ball: View,
        container: FrameLayout,
        edge: Int,
    ) {
        val params = ball.layoutParams as? FrameLayout.LayoutParams ?: return
        if (container.width <= 0 || container.height <= 0) return
        val density = ball.resources.displayMetrics.density
        // 首次显示时控件尚未测量，用布局里的固定尺寸兜底，避免算到屏幕外
        val ballSize = (BALL_FALLBACK_DP * density).toInt()
        val ballWidth = ball.width.takeIf { it > 0 } ?: ballSize
        val ballHeight = ball.height.takeIf { it > 0 } ?: ballSize
        val maxTop = (container.height - ballHeight - edge).coerceAtLeast(edge)
        val top = if (params.topMargin < 0) {
            (container.height * DEFAULT_TOP_RATIO).toInt()
        } else {
            params.topMargin
        }.coerceIn(edge, maxTop)
        val left = if (activity.getPrefBoolean(PREF_BALL_LEFT, false)) {
            edge
        } else {
            (container.width - ballWidth - edge).coerceAtLeast(edge)
        }
        if (params.topMargin == top && params.marginStart == left) return
        params.topMargin = top
        params.marginStart = left
        ball.layoutParams = params
    }

    /**
     * 每次界面回到前台都刷新，覆盖「在阅读页启动朗读后返回书架」这类不走 onCreate 的场景。
     */
    fun refresh(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ball = container.findViewWithTag<View>(TAG) ?: return
        // 朗读中、暂停、已停止都常驻；只有用户主动关闭（hide）后才隐藏，下次开始朗读恢复
        val hidden = activity.getPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        ball.isVisible = !hidden
        if (hidden) return
        val edge = (EDGE_MARGIN_DP * ball.resources.displayMetrics.density).toInt()
        // 拖动中状态事件可能随时到达，此时不能按记忆的左右侧把球拽回去
        if (!draggingBalls.contains(ball)) {
            applyPosition(activity, ball, container, edge)
        }
        val paused = BaseReadAloudService.pause
        val binding = ViewGlobalReadAloudBarBinding.bind(ball)
        // 图标用书的封面（圆形），没有封面时退回内置默认封面
        loadCover(binding.ivGlobalAloudIcon)
        // 暂停时压低封面亮度：仍是同一本书，但状态一眼可辨
        binding.ivGlobalAloudIcon.alpha = if (paused) 0.55f else 1f
        val name = BaseReadAloudService.speechBookName.orEmpty()
        ball.contentDescription = buildString {
            append(ball.context.getString(R.string.read_aloud))
            if (paused) append(" ").append(ball.context.getString(R.string.pause))
            if (name.isNotEmpty()) append(" ").append(name)
        }
    }

    /** 用户主动关闭悬浮球：本次会话不再出现，下一次开始朗读时由服务清除标记并恢复。 */
    fun hide(activity: AppCompatActivity) {
        activity.putPrefBoolean(PreferKey.globalReadAloudBallHidden, true)
        refresh(activity)
    }

    /** 封面按圆形铺满球；同一本书只加载一次，避免重复设置造成闪烁。 */
    private fun loadCover(icon: ImageView) {
        val cover = ReadAloud.readAloudCover
        val key = cover ?: ""
        if (icon.tag == key) return
        icon.tag = key
        if (cover.isNullOrBlank()) {
            icon.setImageDrawable(BookCover.defaultDrawable)
            return
        }
        BookCover.load(icon.context, cover)
            .circleCrop()
            .into(icon)
    }

    private class BallTouchListener(
        private val activity: AppCompatActivity,
        private val container: FrameLayout,
        private val ball: View,
        private val edge: Int,
        private val draggingBalls: MutableSet<View>,
    ) : View.OnTouchListener {

        private val touchSlop = ViewConfiguration.get(container.context).scaledTouchSlop
        private val density = container.resources.displayMetrics.density
        private var downRawX = 0f
        private var downRawY = 0f
        private var startLeft = 0
        private var startTop = 0
        private var longPressed = false

        /** 拖动期间容器布局变化不改写位置，避免和手指抢位。 */
        var isDragging = false
            private set

        private val longPressRunnable = Runnable {
            longPressed = true
            ball.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (BaseReadAloudService.pause) {
                ReadAloud.resume(activity)
            } else {
                ReadAloud.pause(activity)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = view.layoutParams as? FrameLayout.LayoutParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = params.marginStart
                    startTop = params.topMargin
                    isDragging = false
                    draggingBalls.remove(view)
                    longPressed = false
                    press(true)
                    view.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        draggingBalls.add(view)
                        longPressed = false
                        view.removeCallbacks(longPressRunnable)
                        press(true)
                    }
                    if (isDragging) {
                        val maxLeft = (container.width - view.width - edge).coerceAtLeast(edge)
                        val maxTop = (container.height - view.height - edge).coerceAtLeast(edge)
                        params.marginStart = (startLeft + dx).coerceIn(edge, maxLeft)
                        params.topMargin = (startTop + dy).coerceIn(edge, maxTop)
                        view.layoutParams = params
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = isDragging
                    isDragging = false
                    draggingBalls.remove(view)
                    view.removeCallbacks(longPressRunnable)
                    press(false)
                    if (wasDragging) {
                        // 松手吸附到最近一侧；纵向停在哪就记在哪
                        val snapToLeft = params.marginStart + view.width / 2 < container.width / 2
                        container.context.putPrefBoolean(PREF_BALL_LEFT, snapToLeft)
                        container.context.putPrefInt(PREF_BALL_TOP, params.topMargin)
                        applyPosition(activity, ball, container, edge)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !longPressed) {
                        view.performClick()
                    }
                }
            }
            return true
        }

        /** 按下缩一点、拖动时抬起，给手指一个明确的反馈。 */
        private fun press(down: Boolean) {
            val scaleTarget = when {
                down && !isDragging -> 0.94f
                down -> 1.06f
                else -> 1f
            }
            val liftTarget = if (down) 6f * density else 0f
            ball.animate()
                .scaleX(scaleTarget).scaleY(scaleTarget)
                .translationZ(liftTarget)
                .setDuration(if (down) 90 else 140)
                .start()
        }
    }
}
