package io.legado.app.ui.readaloud

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Outline
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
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
import io.legado.app.utils.toastOnUi
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 全局朗读悬浮球：朗读时显示为封面小圆点，点击在原位横向展开控制条，
 * 再次点击封面收起。可拖动并吸附到左右边缘。
 */
object GlobalReadAloudBar {

    private const val TAG = "global_read_aloud_ball"
    private const val PREF_BALL_TOP = "globalReadAloudBallTop"
    private const val PREF_BALL_LEFT = "globalReadAloudBallLeft"
    private const val EDGE_MARGIN_DP = 8f
    private const val DEFAULT_TOP_RATIO = 0.55f
    private const val BALL_DP = 48f
    private const val ACTION_DP = 48f
    private const val ACTION_COUNT = 2
    private const val EXPAND_DURATION_MS = 180L
    private const val COVER_ROTATE_MS = 20_000L
    private const val TIMER_MINUTES = 30

    /** 长按快捷菜单的 itemId；与顺序无关，避免用裸数字判断。 */
    private const val MENU_PREV_CHAPTER = 1
    private const val MENU_NEXT_CHAPTER = 2
    private const val MENU_TIMER = 3
    private const val MENU_STOP = 4

    /** 正在被拖动的球。按 View 记录而非单个全局监听，多 Activity 栈时各自判断自己的球。 */
    private val draggingBalls: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** 展开状态独立记录，快速连点时不受尚在执行中的宽度动画影响。 */
    private val expandedBalls: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** 展开/收起动画按 View 保存，快速连点时先取消上一段动画。 */
    private val widthAnimators = WeakHashMap<View, ValueAnimator>()

    /** 播放中的封面旋转动画；暂停时冻结，离开页面或隐藏时取消。 */
    private val coverRotators = WeakHashMap<View, ObjectAnimator>()

    /** 处于前台的封面：只在前台且播放时旋转，关闭后再按状态事件恢复。 */
    private val frontIcons: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    fun attach(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (container.findViewWithTag<View>(TAG) != null) return

        val binding = ViewGlobalReadAloudBarBinding.inflate(activity.layoutInflater)
        val ball = binding.root
        ball.tag = TAG
        val density = activity.resources.displayMetrics.density
        val edge = (EDGE_MARGIN_DP * density).toInt()
        val ballSize = (BALL_DP * density).roundToInt()
        val params = FrameLayout.LayoutParams(ballSize, ballSize).apply {
            // 水平位置统一用 marginStart 表示：贴左为 edge，贴右为容器宽减球宽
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
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    coverRotators.remove(v)?.cancel()
                    frontIcons.remove(v)
                }
            })
            setOnClickListener {
                setExpanded(
                    activity,
                    container,
                    ball,
                    edge,
                    expanded = !binding.llGlobalAloudActions.isVisible,
                )
            }
        }

        binding.btnGlobalAloudPlay.setOnClickListener { togglePlay(activity) }
        binding.btnGlobalAloudClose.setOnClickListener {
            ReadAloud.stop(activity)
            hide(activity)
        }

        val touchListener = BallTouchListener(activity, container, ball, edge, draggingBalls) {
            showQuickMenu(activity, ball)
        }
        binding.ivGlobalAloudIcon.setOnTouchListener(touchListener)
        // 旋转或容器尺寸变化后重新夹回可视范围；拖动过程中不要抢位置
        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!touchListener.isDragging && !widthAnimators.containsKey(ball)) {
                applyPosition(activity, ball, container, edge)
            }
        }
        container.post { applyPosition(activity, ball, container, edge) }

        refresh(activity)
        activity.observeEvent<Int>(EventBus.ALOUD_STATE) { refresh(activity) }
    }

    /** 只有朗读服务运行中才显示；停止、未启动或用户主动关闭后隐藏。 */
    fun refresh(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ball = container.findViewWithTag<View>(TAG) ?: return
        val binding = ViewGlobalReadAloudBarBinding.bind(ball)
        val hidden = activity.getPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        val edge = (EDGE_MARGIN_DP * ball.resources.displayMetrics.density).toInt()
        if (hidden || !BaseReadAloudService.isRun) {
            resetCoverRotation(binding.ivGlobalAloudIcon)
            setExpanded(activity, container, ball, edge, expanded = false, animate = false)
            ball.isVisible = false
            return
        }
        ball.isVisible = true
        // 拖动中状态事件可能随时到达，此时不能按记忆的左右侧把球拽回去
        if (!draggingBalls.contains(ball)) {
            applyPosition(activity, ball, container, edge)
        }
        val paused = BaseReadAloudService.pause
        // 图标用书的封面（圆形），没有封面时退回内置默认封面
        loadCover(binding.ivGlobalAloudIcon)
        // 暂停时压低封面亮度：仍是同一本书，但状态一眼可辨
        binding.ivGlobalAloudIcon.alpha = if (paused) 0.55f else 1f
        updateCoverRotation(binding.ivGlobalAloudIcon, playing = !paused)
        binding.btnGlobalAloudPlay.setImageResource(
            if (paused) R.drawable.ic_play_24dp else R.drawable.ic_pause_24dp,
        )
        binding.btnGlobalAloudPlay.contentDescription = activity.getString(
            if (paused) R.string.audio_play else R.string.pause,
        )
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

    /** Activity 前后台切换；退后台停住旋转，前台再交给 refresh 恢复。 */
    fun setFrontVisible(activity: AppCompatActivity, visible: Boolean) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ball = container.findViewWithTag<View>(TAG) ?: return
        val icon = ViewGlobalReadAloudBarBinding.bind(ball).ivGlobalAloudIcon
        if (visible) {
            frontIcons.add(icon)
        } else {
            frontIcons.remove(icon)
            coverRotators[icon]?.pause()
        }
    }

    private fun updateCoverRotation(icon: ImageView, playing: Boolean) {
        val current = coverRotators[icon]
        if (!playing || !frontIcons.contains(icon)) {
            current?.pause()
            return
        }
        val animator = current ?: ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f).apply {
            duration = COVER_ROTATE_MS
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            start()
        }.also { coverRotators[icon] = it }
        if (animator.isPaused) {
            animator.resume()
        } else if (!animator.isStarted) {
            animator.start()
        }
    }

    private fun resetCoverRotation(icon: ImageView) {
        coverRotators.remove(icon)?.cancel()
        icon.rotation = 0f
    }

    /** 长按全局球：上一章 / 下一章 / 定时 30 分钟 / 停止。 */
    private fun showQuickMenu(activity: AppCompatActivity, anchor: View) {
        PopupMenu(activity, anchor).apply {
            menu.add(0, MENU_PREV_CHAPTER, 0, R.string.previous_chapter)
            menu.add(0, MENU_NEXT_CHAPTER, 1, R.string.next_chapter)
            menu.add(0, MENU_TIMER, 2, R.string.read_aloud_timer_30_minutes)
            menu.add(0, MENU_STOP, 3, R.string.stop)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    MENU_PREV_CHAPTER -> ReadAloud.prevChapter(activity)
                    MENU_NEXT_CHAPTER -> ReadAloud.nextChapter(activity)
                    MENU_TIMER -> ReadAloud.setTimer(activity, TIMER_MINUTES)
                    MENU_STOP -> {
                        ReadAloud.stop(activity)
                        hide(activity)
                    }
                }
                true
            }
            show()
        }
    }

    private fun togglePlay(activity: AppCompatActivity) {
        if (!BaseReadAloudService.isRun) {
            activity.toastOnUi(R.string.read_aloud_stopped_hint)
            refresh(activity)
            return
        }
        if (BaseReadAloudService.pause) {
            ReadAloud.resume(activity)
        } else {
            ReadAloud.pause(activity)
        }
        refresh(activity)
    }

    /** 从圆点原位展开为横向控制条，贴右时向左生长，贴左时向右生长。 */
    private fun setExpanded(
        activity: AppCompatActivity,
        container: FrameLayout,
        ball: View,
        edge: Int,
        expanded: Boolean,
        animate: Boolean = true,
    ) {
        val binding = ViewGlobalReadAloudBarBinding.bind(ball)
        if (expandedBalls.contains(ball) == expanded) return
        widthAnimators.remove(ball)?.cancel()
        val params = ball.layoutParams as? FrameLayout.LayoutParams ?: return
        val density = ball.resources.displayMetrics.density
        val collapsedWidth = (BALL_DP * density).roundToInt()
        val expandedWidth = ((BALL_DP + ACTION_DP * ACTION_COUNT) * density).roundToInt()
        val targetWidth = if (expanded) {
            min(expandedWidth, (container.width - edge * 2).coerceAtLeast(collapsedWidth))
        } else {
            collapsedWidth
        }
        if (expanded) {
            expandedBalls.add(ball)
            binding.llGlobalAloudActions.isVisible = true
        } else {
            expandedBalls.remove(ball)
        }
        val startWidth = params.width.takeIf { it > 0 } ?: collapsedWidth

        fun applyWidth(width: Int) {
            params.width = width
            ball.layoutParams = params
            applyPosition(activity, ball, container, edge)
        }

        if (!animate || startWidth == targetWidth) {
            applyWidth(targetWidth)
            if (!expanded) binding.llGlobalAloudActions.isVisible = false
            return
        }

        val animator = ValueAnimator.ofInt(startWidth, targetWidth).apply {
            duration = EXPAND_DURATION_MS
            addUpdateListener { applyWidth(it.animatedValue as Int) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (widthAnimators[ball] !== animation) return
                    widthAnimators.remove(ball)
                    binding.llGlobalAloudActions.isVisible = expanded
                }
            })
        }
        widthAnimators[ball] = animator
        animator.start()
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
        val fallback = (BALL_DP * density).roundToInt()
        val ballWidth = params.width.takeIf { it > 0 } ?: ball.width.takeIf { it > 0 } ?: fallback
        val ballHeight = params.height.takeIf { it > 0 } ?: ball.height.takeIf { it > 0 } ?: fallback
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
        private val onLongPress: () -> Unit,
    ) : View.OnTouchListener {

        private val touchSlop = ViewConfiguration.get(container.context).scaledTouchSlop
        private val density = container.resources.displayMetrics.density
        private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        private var longPressed = false
        private val longPressRunnable = Runnable {
            longPressed = true
            onLongPress()
        }
        private var downRawX = 0f
        private var downRawY = 0f
        private var startLeft = 0
        private var startTop = 0

        /** 拖动期间容器布局变化不改写位置，避免和手指抢位。 */
        var isDragging = false
            private set

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = ball.layoutParams as? FrameLayout.LayoutParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = params.marginStart
                    startTop = params.topMargin
                    isDragging = false
                    longPressed = false
                    draggingBalls.remove(ball)
                    ball.postDelayed(longPressRunnable, longPressTimeout)
                    press(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        ball.removeCallbacks(longPressRunnable)
                        isDragging = true
                        draggingBalls.add(ball)
                        press(true)
                    }
                    if (isDragging) {
                        val maxLeft = (container.width - ball.width - edge).coerceAtLeast(edge)
                        val maxTop = (container.height - ball.height - edge).coerceAtLeast(edge)
                        params.marginStart = (startLeft + dx).coerceIn(edge, maxLeft)
                        params.topMargin = (startTop + dy).coerceIn(edge, maxTop)
                        ball.layoutParams = params
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ball.removeCallbacks(longPressRunnable)
                    val wasDragging = isDragging
                    isDragging = false
                    draggingBalls.remove(ball)
                    press(false)
                    if (wasDragging) {
                        // 松手吸附到最近一侧；纵向停在哪就记在哪
                        val snapToLeft = params.marginStart + ball.width / 2 < container.width / 2
                        container.context.putPrefBoolean(PREF_BALL_LEFT, snapToLeft)
                        container.context.putPrefInt(PREF_BALL_TOP, params.topMargin)
                        applyPosition(activity, ball, container, edge)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !longPressed) {
                        view.performClick()
                    }
                    longPressed = false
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
