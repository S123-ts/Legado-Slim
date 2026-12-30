package io.legado.app.lib.prefs

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.dpToPx

/**
 * 偏好弹窗统一底部滑出样式：贴底、顶部 24dp 圆角、全宽、底部滑入滑出、遮罩 0.35。
 * E-Ink 模式保留去遮罩 + 边框分支。
 */
internal fun Window.applyPreferenceBottomSheet() {
    if (AppConfig.isEInkMode) {
        clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val attr = attributes
        attr.dimAmount = 0.0f
        attr.windowAnimations = 0
        attributes = attr
        setBackgroundDrawableResource(R.color.transparent)
        when (attr.gravity) {
            Gravity.TOP -> decorView.setBackgroundResource(R.drawable.bg_eink_border_bottom)
            Gravity.BOTTOM -> decorView.setBackgroundResource(R.drawable.bg_eink_border_top)
            else -> {
                val padding = 2.dpToPx()
                decorView.setPadding(padding, padding, padding, padding)
                decorView.setBackgroundResource(R.drawable.bg_eink_border_dialog)
            }
        }
        return
    }
    val radius = 24.dpToPx().toFloat()
    setBackgroundDrawable(GradientDrawable().apply {
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        setColor(decorView.context.backgroundColor)
    })
    addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    val attr = attributes
    attr.gravity = Gravity.BOTTOM
    attr.dimAmount = 0.35f
    attributes = attr
    setWindowAnimations(R.style.DialogAnimBottomSheet)
    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
