package io.legado.app.ui.widget.dialog

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.annotation.LayoutRes
import androidx.core.graphics.toColorInt
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.utils.dpToPx
import kotlin.math.abs

/**
 * 阅读页底部面板通用壳：统一 BottomSheet 外观（顶部圆角、背景随阅读样式派生）、
 * 最高高度限制与跟手拖拽关闭（松手回弹或关闭）。
 * 面板计数不在此处理，由宿主 BaseReadBookActivity 的 openReaderPanel/closeReaderPanel 统一托管。
 */
abstract class ReaderBottomSheetDialogFragment(
    @LayoutRes layoutID: Int
) : BaseDialogFragment(layoutID) {

    /** 面板最高占屏高比例，子类可覆盖 */
    protected open val maxHeightRatio: Float = 0.85f

    /** 背景遮罩透明度，0 表示无遮罩 */
    protected open val dimAmount: Float = 0f

    /** 面板背景色：沉浸菜单跟随阅读背景，否则跟随主题底部背景 */
    protected open fun sheetBackgroundColor(): Int {
        val context = requireContext()
        val immersive = AppConfig.readBarStyleFollowPage &&
            ReadBookConfig.durConfig.curBgType() == 0
        return if (immersive) {
            runCatching { ReadBookConfig.durConfig.curBgStr().toColorInt() }
                .getOrDefault(context.bottomBackground)
        } else {
            context.bottomBackground
        }
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        if (dimAmount > 0f) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        window.setBackgroundDrawableResource(android.R.color.transparent)
        val attr = window.attributes
        attr.dimAmount = dimAmount
        attr.gravity = Gravity.BOTTOM
        window.attributes = attr
        if (!AppConfig.isEInkMode) {
            window.setWindowAnimations(R.style.DialogAnimBottomSheet)
        }
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        installSheetDrag(window)
        view?.let { root ->
            root.post {
                val maxHeight = (resources.displayMetrics.heightPixels * maxHeightRatio).toInt()
                if (root.height > maxHeight) {
                    val lp = root.layoutParams
                    lp.height = maxHeight
                    root.layoutParams = lp
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!AppConfig.isEInkMode) {
            applySheetBackground(view)
        }
    }

    private fun applySheetBackground(root: View) {
        val radius = 24.dpToPx().toFloat()
        root.background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(sheetBackgroundColor())
        }
    }

    /**
     * 通过 window.callback 代理统一拦截触摸：子 View 消费掉 DOWN 后根 View 的 OnTouchListener 收不到事件，
     * 代理放在窗口分发最外层，拖拽柄、空白区与内容区（列表/滚动容器在顶部时）都能下拉关闭。
     */
    private fun installSheetDrag(window: Window) {
        val current = window.callback ?: return
        if (current is SheetDragCallback) return
        window.callback = SheetDragCallback(current)
    }

    private fun dismissDragThreshold(height: Float): Float {
        val density = resources.displayMetrics.density
        // 面板高度的 15%，且最高 96dp、最低 24dp（85% 高面板约拖 96dp 即关，不压手感）
        return (height * 0.15f).coerceAtMost(96f * density).coerceAtLeast(24f * density)
    }

    private fun canScrollUpAt(root: View, rawX: Float, rawY: Float): Boolean {
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        return canScrollUp(root, rawX - location[0], rawY - location[1])
    }

    /** 触摸点下的子树是否存在可向上滚动的容器（canScrollVertically(-1)） */
    private fun canScrollUp(view: View, x: Float, y: Float): Boolean {
        if (view.canScrollVertically(-1)) return true
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                    if (canScrollUp(child, x - child.left, y - child.top)) return true
                }
            }
        }
        return false
    }

    private inner class SheetDragCallback(
        private val delegate: Window.Callback,
    ) : Window.Callback by delegate {

        private val slop = ViewConfiguration.get(requireContext()).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startTranslationY = 0f
        private var dragging = false
        private var ignoreGesture = false

        private fun animateBack(root: View) {
            if (root.translationY == 0f) return
            root.animate().translationY(0f).setDuration(180L).start()
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val root = view ?: return delegate.dispatchTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    // 回弹动画中途再按下：记录当前偏移作为拖拽基准，避免轻点打断后停在半空
                    startTranslationY = root.translationY
                    dragging = false
                    ignoreGesture = false
                    root.animate().cancel()
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    // 多指不接管：拖动中第二指按下视为取消本次拖拽，回弹归零
                    if (dragging) {
                        dragging = false
                        ignoreGesture = true
                        animateBack(root)
                        return true
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && !ignoreGesture) {
                        val dy = event.rawY - downRawY
                        val dx = abs(event.rawX - downRawX)
                        if (dy > slop && dy > dx) {
                            if (canScrollUpAt(root, event.rawX, event.rawY)) {
                                // 列表已滚动：本次手势下拉仍交还列表滚回顶部，不接管为拖关
                                ignoreGesture = true
                            } else {
                                dragging = true
                                // 通知子 View 取消按压/点击态，再接管后续位移
                                val cancel = MotionEvent.obtain(event).apply {
                                    action = MotionEvent.ACTION_CANCEL
                                }
                                delegate.dispatchTouchEvent(cancel)
                                cancel.recycle()
                            }
                        } else if (dy < -slop || dx > slop) {
                            // 上滑或横向手势交给内容区（列表滚动/滑杆/翻页）
                            ignoreGesture = true
                        }
                    }
                    if (dragging) {
                        root.translationY = (startTranslationY + (event.rawY - downRawY))
                            .coerceAtLeast(0f)
                        return true
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        if (event.actionMasked == MotionEvent.ACTION_UP
                            && root.translationY > dismissDragThreshold(root.height.toFloat())
                        ) {
                            dismissAllowingStateLoss()
                        } else {
                            // 未过阈值或系统取消（返回手势/来电抢占）：回弹归零，不关闭
                            animateBack(root)
                        }
                        return true
                    }
                    // 非拖拽手势（轻点/回弹中途轻点）：面板仍有偏移时松手回弹归零
                    animateBack(root)
                }
            }
            return delegate.dispatchTouchEvent(event)
        }
    }
}
