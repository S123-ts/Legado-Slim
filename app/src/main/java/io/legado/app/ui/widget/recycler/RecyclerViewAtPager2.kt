package io.legado.app.ui.widget.recycler

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

class RecyclerViewAtPager2 : RecyclerView {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(
        context,
        attrs,
        defStyleAttr
    )

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0
    private var startY = 0
    private var capturedSwipeDirection = 0

    /** Receives -1 for a right swipe and 1 for a left swipe. */
    var canHandleHorizontalSwipe: ((Int) -> Boolean)? = null
    var onHorizontalSwipe: ((Int) -> Unit)? = null

    /** 捕获横向手势后回调内容偏移量（像素，左滑为正、右滑为负） */
    var onHorizontalSwipeMove: ((Int) -> Unit)? = null

    /** 横向手势结束回调：偏移量（像素，左滑为正）与是否取消 */
    var onHorizontalSwipeEnd: ((offset: Int, canceled: Boolean) -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x.toInt()
                startY = ev.y.toInt()
                capturedSwipeDirection = 0
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val endX = ev.x.toInt()
                val endY = ev.y.toInt()
                val dx = endX - startX
                if (capturedSwipeDirection != 0) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    onHorizontalSwipeMove?.invoke(-dx)
                    return true
                }
                val direction = horizontalSwipeDirection(
                    startX,
                    startY,
                    endX,
                    endY,
                    touchSlop,
                )
                if (direction != 0) {
                    if (canHandleHorizontalSwipe?.invoke(direction) == true) {
                        capturedSwipeDirection = direction
                        parent.requestDisallowInterceptTouchEvent(true)
                        MotionEvent.obtain(ev).let { cancelEvent ->
                            cancelEvent.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancelEvent)
                            cancelEvent.recycle()
                        }
                        val offset = -dx
                        onHorizontalSwipeMove?.invoke(offset)
                        return true
                    }
                    parent.requestDisallowInterceptTouchEvent(false)
                } else {
                    parent.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP -> {
                parent.requestDisallowInterceptTouchEvent(false)
                if (capturedSwipeDirection != 0) {
                    val direction = capturedSwipeDirection
                    val dx = ev.x.toInt() - startX
                    val offset = -dx
                    val handled = canHandleHorizontalSwipe?.invoke(direction) == true
                    capturedSwipeDirection = 0
                    if (onHorizontalSwipeEnd != null) {
                        onHorizontalSwipeEnd?.invoke(offset, !handled)
                    } else if (handled) {
                        onHorizontalSwipe?.invoke(direction)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                if (capturedSwipeDirection != 0) {
                    capturedSwipeDirection = 0
                    if (onHorizontalSwipeEnd != null) {
                        onHorizontalSwipeEnd?.invoke(0, true)
                    }
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

}

internal fun horizontalSwipeDirection(
    startX: Int,
    startY: Int,
    endX: Int,
    endY: Int,
    touchSlop: Int,
): Int {
    val deltaX = endX - startX
    val deltaY = endY - startY
    if (abs(deltaX) <= touchSlop || abs(deltaX) <= abs(deltaY)) return 0
    return if (deltaX < 0) 1 else -1
}
