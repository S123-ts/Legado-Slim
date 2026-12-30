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
import io.legado.app.lib.theme.readerSheetBackgroundColor
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.dpToPx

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

    /** 固定占屏高比例；<= 0 表示 wrap_content（内容自带滚动或为短表单） */
    protected open val heightRatio: Float = 0f

    /** 面板背景色：沉浸菜单跟随阅读背景，否则跟随主题底部背景 */
    protected open fun sheetBackgroundColor(): Int {
        return requireContext().readerSheetBackgroundColor()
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
        attr.gravity = Gravity.BOTTOM
        window.attributes = attr
        if (!eInk) {
            window.setWindowAnimations(R.style.DialogAnimBottomSheet)
        }
        val metrics = resources.displayMetrics
        val height = if (heightRatio > 0f) {
            (metrics.heightPixels * heightRatio).toInt()
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
        window.installBottomSheetDrag(this) { view }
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
            applySheetBackground(view)
        }
        // 全面屏手势条/三键导航：统一给面板根视图垫底部 inset，一次覆盖所有子面板
        view.applyNavigationBarPadding(withInitialPadding = true)
    }

    private fun applySheetBackground(root: View) {
        val radius = 24.dpToPx().toFloat()
        root.background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(sheetBackgroundColor())
        }
    }
}
