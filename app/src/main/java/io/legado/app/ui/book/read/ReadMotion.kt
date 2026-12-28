package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import androidx.annotation.DrawableRes
import java.util.WeakHashMap

/**
 * 阅读页与听书浮层的轻量过渡：显隐淡入淡出、图标切换、底边距平移。
 * 同一视图反复触发时以最后一次调用为准，先取消未完成的动画，避免快速点击留下半透明残留。
 */
object ReadMotion {
    /** 阅读菜单统一动效规格：展开 240ms / 收起 180ms，FastOutSlowIn 曲线 */
    const val DURATION_MENU_IN = 240L
    const val DURATION_MENU_OUT = 180L
    val MENU_INTERPOLATOR: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private const val DURATION_SHOW = 200L
    private const val DURATION_HIDE = 140L
    private const val DURATION_ICON_OUT = 70L
    private const val DURATION_ICON_IN = 150L
    private const val DURATION_MARGIN = 200L

    private val visibleTargets = WeakHashMap<View, Boolean>()
    private val iconTokens = WeakHashMap<ImageView, Long>()
    private val iconRes = WeakHashMap<ImageView, Int>()
    private val marginAnimators = WeakHashMap<View, ValueAnimator>()
    private val marginTargets = WeakHashMap<View, Int>()
    private var iconToken = 0L

    /**
     * 淡入/淡出，淡出动画结束后才置 GONE。
     * offsetDp 非 0 时叠加轻微纵向位移（显示从 offset 回到 0，隐藏从 0 移到 offset）。
     */
    fun fadeVisible(view: View, visible: Boolean, offsetDp: Float = 0f) {
        val offset = offsetDp * view.resources.displayMetrics.density
        val useOffset = offset != 0f
        if (visibleTargets[view] == visible) {
            // 目标未变：已稳定在目标态就不重复启动动画
            if (visible && view.visibility == View.VISIBLE &&
                view.alpha == 1f && (!useOffset || view.translationY == 0f)
            ) {
                return
            }
            if (!visible && view.visibility != View.VISIBLE) return
        }
        visibleTargets[view] = visible
        view.animate().cancel()
        if (visible) {
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                view.alpha = 0f
                if (useOffset) view.translationY = offset
            }
            val animator = view.animate().alpha(1f)
                .setDuration(DURATION_SHOW)
                .setInterpolator(DecelerateInterpolator())
            if (useOffset) animator.translationY(0f)
            animator.start()
        } else {
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.GONE
                view.alpha = 1f
                if (useOffset) view.translationY = 0f
                return
            }
            val animator = view.animate().alpha(0f)
                .setDuration(DURATION_HIDE)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (visibleTargets[view] == false) {
                        view.visibility = View.GONE
                        view.alpha = 1f
                        if (useOffset) view.translationY = 0f
                    }
                }
            if (useOffset) animator.translationY(offset)
            animator.start()
        }
    }

    /** 图标切换：旧图轻缩淡出、换资源后回弹淡入；同一资源重复设置不触发。 */
    fun switchIcon(view: ImageView, @DrawableRes resId: Int) {
        val last = iconRes[view]
        if (last == resId) return
        iconRes[view] = resId
        val token = ++iconToken
        iconTokens[view] = token
        if (last == null) {
            view.setImageResource(resId)
            return
        }
        view.animate().cancel()
        view.animate()
            .alpha(0f).scaleX(0.72f).scaleY(0.72f)
            .setDuration(DURATION_ICON_OUT)
            .withEndAction {
                if (iconTokens[view] != token) return@withEndAction
                view.setImageResource(resId)
                view.animate()
                    .alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(DURATION_ICON_IN)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            .start()
    }

    /** 底边距平滑过渡（菜单展开/收起时底部朗读条抬起与回落）；目标未变且动画在跑时不重启。 */
    fun animateBottomMargin(view: View, target: Int) {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (marginTargets[view] == target) {
            if (marginAnimators[view]?.isRunning == true) return
            if (params.bottomMargin == target) return
        }
        marginTargets[view] = target
        marginAnimators.remove(view)?.cancel()
        val start = params.bottomMargin
        if (start == target) return
        val animator = ValueAnimator.ofInt(start, target).apply {
            duration = DURATION_MARGIN
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                params.bottomMargin = it.animatedValue as Int
                view.layoutParams = params
            }
            start()
        }
        marginAnimators[view] = animator
    }
}
