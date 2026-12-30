package io.legado.app.ui.readaloud

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Outline
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewGlobalReadAloudBarBinding
import io.legado.app.model.BookCover
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.config.ReadAloudConfigDialog
import io.legado.app.ui.book.toc.TocActivity
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.observeEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.toastOnUi
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 全局朗读悬浮球：朗读时显示为封面小圆点。
 * - 点击封面：回到当前朗读的书籍；
 * - 长按：快捷菜单（播放/暂停、上下章、定时、设置、停止）；
 * - 拖动：吸附到左右边缘。
 */
object GlobalReadAloudBar {

    private const val TAG = "global_read_aloud_ball"
    private const val PREF_BALL_TOP = "globalReadAloudBallTop"
    private const val PREF_BALL_LEFT = "globalReadAloudBallLeft"
    private const val EDGE_MARGIN_DP = 8f
    private const val DEFAULT_TOP_RATIO = 0.55f
    private const val BALL_DP = 48f
    private const val COVER_ROTATE_MS = 20_000L
    private const val TIMER_MINUTES = 30

    /** 长按快捷菜单的 itemId；与顺序无关，避免用裸数字判断。 */
    private const val MENU_PLAY_PAUSE = 1
    private const val MENU_PREV_CHAPTER = 2
    private const val MENU_NEXT_CHAPTER = 3
    private const val MENU_TIMER = 4
    private const val MENU_SETTINGS = 5
    private const val MENU_STOP = 6

    /** 正在被拖动的球。按 View 记录而非单个全局监听，多 Activity 栈时各自判断自己的球。 */
    private val draggingBalls: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** 按压/拖动/长按菜单展开中的球：保持不透明，结束后回到空闲半透明。 */
    private val activeBalls: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** 播放中的封面旋转动画；暂停时冻结，离开页面或隐藏时取消。 */
    private val coverRotators = WeakHashMap<View, ObjectAnimator>()

    /** 处于前台的封面：只在前台且播放时旋转，关闭后再按状态事件恢复。 */
    private val frontIcons: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** 球的显隐目标态：淡出动画结束回调按它判断是否仍需隐藏，避免被重新显示打断后误置 GONE。 */
    private val visibleTargets: MutableMap<View, Boolean> = WeakHashMap()

    /** 球的透明度动画：单独用 ObjectAnimator，避免和按压/拖动的缩放动画抢同一个 ViewPropertyAnimator。 */
    private val ballFadeAnimators = WeakHashMap<View, ObjectAnimator>()

    fun attach(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        // 阅读页目录抽屉是半透明覆盖层，朗读控件由下层阅读页自己承担，悬浮球不叠在抽屉上
        if (activity is TocActivity && activity.drawerMode) return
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
            setOnClickListener { openBook(activity) }
        }

        val touchListener = BallTouchListener(
            activity, container, ball, edge, draggingBalls,
            onActive = { active -> setBallActive(ball, active) },
            onLongPress = { showQuickMenu(activity, ball) },
        )
        binding.ivGlobalAloudIcon.setOnTouchListener(touchListener)
        // 旋转或容器尺寸变化后重新夹回可视范围；拖动过程中不要抢位置
        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!touchListener.isDragging) {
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
        if (activity is TocActivity && activity.drawerMode) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ball = container.findViewWithTag<View>(TAG) ?: return
        val binding = ViewGlobalReadAloudBarBinding.bind(ball)
        val hidden = activity.getPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        val showPref = activity.getPrefBoolean(PreferKey.globalReadAloudBallShow, true)
        val edge = (EDGE_MARGIN_DP * ball.resources.displayMetrics.density).toInt()
        if (!showPref || hidden || !BaseReadAloudService.isRun) {
            resetCoverRotation(binding.ivGlobalAloudIcon)
            activeBalls.remove(ball)
            // 隐藏时复位图标透明度，避免按压/长按后重开首帧从 1 闪降到半透明
            binding.ivGlobalAloudIcon.animate().cancel()
            binding.ivGlobalAloudIcon.alpha = 1f
            fadeBall(ball, false)
            return
        }
        fadeBall(ball, true)
        // 拖动中状态事件可能随时到达，此时不能按记忆的左右侧把球拽回去
        if (!draggingBalls.contains(ball)) {
            applyPosition(activity, ball, container, edge)
        }
        val paused = BaseReadAloudService.pause
        loadCover(binding.ivGlobalAloudIcon)
        // 空闲或暂停时半透明减少遮挡，播放中保持不透明；按压/拖动/长按菜单展开时恢复不透明
        val targetAlpha = if (activeBalls.contains(ball) || !paused) 1f else 0.55f
        if (binding.ivGlobalAloudIcon.alpha != targetAlpha) {
            binding.ivGlobalAloudIcon.animate()
                .alpha(targetAlpha)
                .setDuration(180)
                .start()
        }
        updateCoverRotation(binding.ivGlobalAloudIcon, playing = !paused)
        val name = BaseReadAloudService.speechBookName.orEmpty()
        ball.contentDescription = buildString {
            append(ball.context.getString(R.string.read_aloud))
            if (paused) append(" ").append(ball.context.getString(R.string.pause))
            if (name.isNotEmpty()) append(" ").append(name)
        }
    }

    /** 球的显隐做短淡入淡出（淡出结束才 GONE），避免状态切换时整颗球硬闪。 */
    private fun fadeBall(ball: View, visible: Boolean) {
        val running = ballFadeAnimators[ball]?.isRunning == true
        if (visibleTargets[ball] == visible) {
            if (visible && ball.visibility == View.VISIBLE && ball.alpha == 1f) return
            if (!visible && ball.visibility != View.VISIBLE) return
            if (running) return
        }
        visibleTargets[ball] = visible
        ballFadeAnimators.remove(ball)?.cancel()
        if (visible) {
            if (ball.visibility != View.VISIBLE) {
                ball.visibility = View.VISIBLE
                ball.alpha = 0f
            }
            val animator = ObjectAnimator.ofFloat(ball, View.ALPHA, ball.alpha, 1f).apply {
                duration = 180
                interpolator = DecelerateInterpolator()
                start()
            }
            ballFadeAnimators[ball] = animator
        } else {
            if (ball.visibility != View.VISIBLE) return
            val animator = ObjectAnimator.ofFloat(ball, View.ALPHA, ball.alpha, 0f).apply {
                duration = 140
                interpolator = DecelerateInterpolator()
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (visibleTargets[ball] == false) {
                            ball.visibility = View.GONE
                            ball.alpha = 1f
                        }
                    }
                })
                start()
            }
            ballFadeAnimators[ball] = animator
        }
    }

    /** 用户主动关闭悬浮球：本次会话不再出现，下一次开始朗读时由服务清除标记并恢复。 */
    fun hide(activity: AppCompatActivity) {
        activity.putPrefBoolean(PreferKey.globalReadAloudBallHidden, true)
        refresh(activity)
    }

    /** 按压/拖动/长按菜单期间保持球不透明，结束后按播放态回到对应透明度。 */
    private fun setBallActive(ball: View, active: Boolean) {
        if (active) activeBalls.add(ball) else activeBalls.remove(ball)
        val icon = ViewGlobalReadAloudBarBinding.bind(ball).ivGlobalAloudIcon
        val targetAlpha = if (active || BaseReadAloudService.isPlay()) 1f else 0.55f
        if (icon.alpha != targetAlpha) {
            icon.animate().alpha(targetAlpha).setDuration(120).start()
        }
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

    /** 点击封面回到当前朗读的书籍。 */
    private fun openBook(activity: AppCompatActivity) {
        val intent = Intent(activity, ReadBookActivity::class.java)
        BaseReadAloudService.currentSpeechBookUrl
            ?.takeIf { it.isNotBlank() }
            ?.let { intent.putExtra("bookUrl", it) }
        activity.startActivity(intent)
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

    private fun showQuickMenu(activity: AppCompatActivity, anchor: View) {
        PopupMenu(activity, anchor).apply {
            menu.add(
                0, MENU_PLAY_PAUSE, 0,
                if (BaseReadAloudService.pause) R.string.resume else R.string.pause,
            )
            menu.add(0, MENU_PREV_CHAPTER, 1, R.string.previous_chapter)
            menu.add(0, MENU_NEXT_CHAPTER, 2, R.string.next_chapter)
            menu.add(0, MENU_TIMER, 3, R.string.read_aloud_timer_30_minutes)
            menu.add(0, MENU_SETTINGS, 4, R.string.setting)
            menu.add(0, MENU_STOP, 5, R.string.stop)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    MENU_PLAY_PAUSE -> togglePlay(activity)
                    MENU_PREV_CHAPTER -> ReadAloud.prevChapter(activity)
                    MENU_NEXT_CHAPTER -> ReadAloud.nextChapter(activity)
                    MENU_TIMER -> ReadAloud.setTimer(activity, TIMER_MINUTES)
                    MENU_SETTINGS -> ReadAloudConfigDialog().show(
                        activity.supportFragmentManager,
                        "readAloudConfigDialog",
                    )

                    MENU_STOP -> {
                        ReadAloud.stop(activity)
                        hide(activity)
                    }
                }
                true
            }
            setOnDismissListener { setBallActive(anchor, false) }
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
        private val onActive: (Boolean) -> Unit,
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
                    onActive(true)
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
                    val wasLongPress = longPressed
                    isDragging = false
                    draggingBalls.remove(ball)
                    press(false)
                    if (wasDragging) {
                        // 松手吸附到最近一侧；纵向停在哪就记在哪
                        val snapToLeft = params.marginStart + ball.width / 2 < container.width / 2
                        container.context.putPrefBoolean(PREF_BALL_LEFT, snapToLeft)
                        container.context.putPrefInt(PREF_BALL_TOP, params.topMargin)
                        applyPosition(activity, ball, container, edge)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !wasLongPress) {
                        view.performClick()
                    }
                    // 长按弹出菜单期间保持不透明，由菜单 dismiss 回调恢复半透明
                    if (!(wasLongPress && event.actionMasked == MotionEvent.ACTION_UP)) {
                        onActive(false)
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
