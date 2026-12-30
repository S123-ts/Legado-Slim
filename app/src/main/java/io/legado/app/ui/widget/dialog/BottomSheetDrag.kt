package io.legado.app.ui.widget.dialog

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.widget.AbsListView
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * 底部面板跟手拖拽关闭：通过 window.callback 代理统一拦截触摸，
 * 子 View 消费掉 DOWN 后根 View 的 OnTouchListener 收不到事件，代理放在窗口分发最外层，
 * 拖拽柄、空白区与内容区（列表/滚动容器在顶部时）都能下拉关闭。
 */
internal fun Window.installBottomSheetDrag(
    fragment: DialogFragment,
    dragFromList: () -> Boolean = { true },
    rootProvider: () -> View?,
) {
    val current = callback ?: return
    if (current is BottomSheetDragCallback) return
    callback = BottomSheetDragCallback(current, fragment, rootProvider, dragFromList)
}

private class BottomSheetDragCallback(
    private val delegate: Window.Callback,
    private val fragment: DialogFragment,
    private val rootProvider: () -> View?,
    private val dragFromList: () -> Boolean,
) : Window.Callback by delegate {

    private val slop = ViewConfiguration.get(fragment.requireContext()).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startTranslationY = 0f
    private var dragging = false
    private var ignoreGesture = false
    private var downInList = false

    private fun animateBack(root: View) {
        if (root.translationY == 0f) return
        root.animate().translationY(0f).setDuration(180L).start()
    }

    private fun dismissDragThreshold(height: Float): Float {
        val density = fragment.resources.displayMetrics.density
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

    private fun isInListAt(root: View, rawX: Float, rawY: Float): Boolean {
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        return isInList(root, rawX - location[0], rawY - location[1])
    }

    /** 触摸点下是否有列表容器（面板内容自带拖选手势时，列表内按下不接管为拖关） */
    private fun isInList(view: View, x: Float, y: Float): Boolean {
        if (view is RecyclerView || view is AbsListView) return true
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                    if (isInList(child, x - child.left, y - child.top)) return true
                }
            }
        }
        return false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val root = rootProvider() ?: return delegate.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                // 回弹动画中途再按下：记录当前偏移作为拖拽基准，避免轻点打断后停在半空
                startTranslationY = root.translationY
                dragging = false
                ignoreGesture = false
                downInList = !dragFromList() && isInListAt(root, event.rawX, event.rawY)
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
                        if (downInList || canScrollUpAt(root, event.rawX, event.rawY)) {
                            // 列表已滚动或内容自带拖选手势：本次手势仍交还列表，不接管为拖关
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
                        && fragment.isCancelable
                        && root.translationY > dismissDragThreshold(root.height.toFloat())
                    ) {
                        fragment.dismissAllowingStateLoss()
                    } else {
                        // 未过阈值、不可取消或系统取消（返回手势/来电抢占）：回弹归零，不关闭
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
