package io.legado.app.lib.prefs

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.view.forEach
import androidx.preference.ListPreferenceDialogFragmentCompat
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.filletBackground
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx

class ListPreferenceDialog : ListPreferenceDialogFragmentCompat() {

    companion object {

        fun newInstance(key: String?): ListPreferenceDialog {
            val fragment = ListPreferenceDialog()
            val b = Bundle(1)
            b.putString(ARG_KEY, key)
            fragment.arguments = b
            return fragment
        }

    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.window?.setBackgroundDrawable(requireContext().filletBackground)
        dialog.window?.decorView?.post {
            (dialog as AlertDialog).run {
                getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(accentColor)
                getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accentColor)
                getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(accentColor)
                listView?.forEach {
                    it.applyTint(accentColor)
                }
            }
        }
        return dialog
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        if (AppConfig.isEInkMode) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val attr = window.attributes
            attr.dimAmount = 0.0f
            attr.windowAnimations = 0
            window.attributes = attr
            window.setBackgroundDrawableResource(R.color.transparent)
            when (attr.gravity) {
                Gravity.TOP -> window.decorView.setBackgroundResource(R.drawable.bg_eink_border_bottom)
                Gravity.BOTTOM -> window.decorView.setBackgroundResource(R.drawable.bg_eink_border_top)
                else -> {
                    val padding = 2.dpToPx()
                    window.decorView.setPadding(padding, padding, padding, padding)
                    window.decorView.setBackgroundResource(R.drawable.bg_eink_border_dialog)
                }
            }
            return
        }
        // BottomSheet 单选列表：贴底、顶部圆角、全宽、底部滑入滑出
        val radius = 24.dpToPx().toFloat()
        window.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(requireContext().backgroundColor)
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val attr = window.attributes
        attr.gravity = Gravity.BOTTOM
        attr.dimAmount = 0.35f
        window.attributes = attr
        window.setWindowAnimations(R.style.DialogAnimBottomSheet)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

}