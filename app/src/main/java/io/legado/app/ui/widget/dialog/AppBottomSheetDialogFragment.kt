package io.legado.app.ui.widget.dialog

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.LayoutRes
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx
import kotlin.math.min

/**
 * 通用 App 底部滑出壳（设置/书架等非阅读页面使用，不依赖 ReadBookConfig）：
 * 顶部 24dp 圆角、主题背景色、最高占屏比例、宽屏限最大宽度、跟手拖拽关闭。
 */
abstract class AppBottomSheetDialogFragment(
    @LayoutRes layoutID: Int
) : BaseDialogFragment(layoutID) {

    /** 面板最高占屏高比例，子类可覆盖 */
    protected open val maxHeightRatio: Float = 0.85f

    /** 背景遮罩透明度 */
    protected open val dimAmount: Float = 0.35f

    /** 宽屏下最大宽度（dp） */
    protected open val maxWidthDp: Int = 640

    /** 固定占屏高比例；<= 0 表示 wrap_content（内容自带滚动或为短表单） */
    protected open val heightRatio: Float = 0f

    /** 内容列表自带向下拖选手势时覆盖为 false：列表内按下不接管为拖关，标题/底部仍可拖关 */
    protected open val dragDismissFromList: Boolean = true

    protected open fun sheetBackgroundColor(): Int {
        val context = requireContext()
        val bg = context.backgroundColor
        return if (AppConfig.isNightTheme) ColorUtils.nightCardColor(bg) else bg
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        val eInk = AppConfig.isEInkMode
        if (!eInk && dimAmount > 0f) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        window.setBackgroundDrawableResource(android.R.color.transparent)
        val attr = window.attributes
        attr.dimAmount = if (eInk) 0f else dimAmount
        attr.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        window.attributes = attr
        if (!AppConfig.isEInkMode) {
            window.setWindowAnimations(R.style.DialogAnimBottomSheet)
        }
        val metrics = resources.displayMetrics
        val width = min(metrics.widthPixels, maxWidthDp.dpToPx())
        val height = if (heightRatio > 0f) {
            (metrics.heightPixels * heightRatio).toInt()
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        window.setLayout(width, height)
        window.installBottomSheetDrag(this, { dragDismissFromList }) { view }
        if (heightRatio <= 0f) {
            view?.let { root ->
                root.post {
                    val maxHeight = (metrics.heightPixels * maxHeightRatio).toInt()
                    if (root.height > maxHeight) {
                        val lp = root.layoutParams
                        lp.height = maxHeight
                        root.layoutParams = lp
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!AppConfig.isEInkMode) {
            val radius = 24.dpToPx().toFloat()
            view.background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
                setColor(sheetBackgroundColor())
            }
        }
        // 全面屏手势条/三键导航：统一给面板根视图垫底部 inset，一次覆盖所有子面板
        view.applyNavigationBarPadding(withInitialPadding = true)
    }
}
