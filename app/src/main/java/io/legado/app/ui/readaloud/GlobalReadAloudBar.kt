package io.legado.app.ui.readaloud

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ViewGlobalReadAloudBarBinding
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.observeEvent
import io.legado.app.utils.putPrefInt
import kotlin.math.abs

/**
 * 全局朗读悬浮球：贴屏幕右边缘，可上下拖动并记住位置，点击展开控制面板。
 * 阅读页自身已有悬浮控件，故在 ReadBookActivity 上不挂载，避免重复。
 */
object GlobalReadAloudBar {

    private const val TAG = "global_read_aloud_ball"
    private const val DIALOG_TAG = "globalReadAloudDialog"
    private const val PREF_BALL_TOP = "globalReadAloudBallTop"
    private const val EDGE_MARGIN_DP = 8f
    private const val DEFAULT_TOP_RATIO = 0.55f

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
            gravity = Gravity.TOP or Gravity.END
            marginEnd = edge
            topMargin = activity.getPrefInt(PREF_BALL_TOP, -1)
        }
        container.addView(ball, params)

        container.post { applyTop(ball, container, edge) }

        ball.setOnClickListener {
            if (activity.supportFragmentManager.findFragmentByTag(DIALOG_TAG) == null) {
                GlobalReadAloudDialog().show(activity.supportFragmentManager, DIALOG_TAG)
            }
        }
        ball.setOnTouchListener(BallTouchListener(container, ball, edge))

        refresh(activity)
        activity.observeEvent<Int>(EventBus.ALOUD_STATE) { refresh(activity) }
    }

    /** 恢复上次位置；首次出现落在屏幕右侧偏下，并夹在可视范围内。 */
    private fun applyTop(ball: View, container: FrameLayout, edge: Int) {
        val params = ball.layoutParams as? FrameLayout.LayoutParams ?: return
        // 首次显示时控件尚未测量，用布局里的固定高度兜底，避免算到屏幕外
        val ballHeight = ball.height.takeIf { it > 0 }
            ?: (56 * ball.resources.displayMetrics.density).toInt()
        val maxTop = (container.height - ballHeight - edge).coerceAtLeast(edge)
        val top = if (params.topMargin < 0) {
            (container.height * DEFAULT_TOP_RATIO).toInt()
        } else {
            params.topMargin
        }
        val clamped = top.coerceIn(edge, maxTop)
        if (params.topMargin != clamped) {
            params.topMargin = clamped
            ball.layoutParams = params
        }
    }

    /**
     * 每次界面回到前台都刷新，覆盖「在阅读页启动朗读后返回书架」这类不走 onCreate 的场景。
     */
    fun refresh(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ball = container.findViewWithTag<View>(TAG) ?: return
        val running = BaseReadAloudService.isRun
        ball.isVisible = running
        if (!running) return
        val edge = (EDGE_MARGIN_DP * ball.resources.displayMetrics.density).toInt()
        applyTop(ball, container, edge)
        val paused = BaseReadAloudService.pause
        val binding = ViewGlobalReadAloudBarBinding.bind(ball)
        binding.ivGlobalAloudIcon.setImageResource(
            if (paused) R.drawable.ic_play_24dp else R.drawable.ic_read_aloud,
        )
        val description = ball.context.getString(R.string.read_aloud)
        ball.contentDescription = if (paused) {
            ball.context.getString(R.string.pause) + " " + description
        } else {
            description
        }
    }

    private class BallTouchListener(
        private val container: FrameLayout,
        private val ball: View,
        private val edge: Int,
    ) : View.OnTouchListener {

        private val touchSlop = ViewConfiguration.get(container.context).scaledTouchSlop
        private var downRawY = 0f
        private var startTop = 0
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = view.layoutParams as? FrameLayout.LayoutParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    startTop = params.topMargin
                    dragging = false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && abs(dy) > touchSlop) dragging = true
                    if (dragging) {
                        val maxTop = (container.height - view.height - edge).coerceAtLeast(edge)
                        params.topMargin = (startTop + dy).coerceIn(edge, maxTop)
                        view.layoutParams = params
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        container.context.putPrefInt(PREF_BALL_TOP, params.topMargin)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                    }
                }
            }
            return true
        }
    }
}
