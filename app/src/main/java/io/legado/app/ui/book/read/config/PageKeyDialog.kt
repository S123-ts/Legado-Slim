package io.legado.app.ui.book.read.config

import android.app.Dialog
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.DialogPageKeyBinding
import io.legado.app.ui.widget.dialog.AppBottomSheetDialogFragment
import io.legado.app.utils.getPrefString
import io.legado.app.utils.hideSoftInput
import io.legado.app.utils.putPrefString
import io.legado.app.utils.viewbindingdelegate.viewBinding
import splitties.views.onClick

/**
 * 自定义翻页按键：走 App 底部滑出统一壳，聚焦输入框按物理键录入键值（逗号分隔）。
 */
class PageKeyDialog : AppBottomSheetDialogFragment(R.layout.dialog_page_key) {

    private val binding by viewBinding(DialogPageKeyBinding::bind)

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return object : Dialog(requireContext(), theme) {
            override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
                if (captureKey(keyCode)) return true
                return super.onKeyDown(keyCode, event)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()
        binding.run {
            etPrev.setText(context.getPrefString(PreferKey.prevKeys))
            etNext.setText(context.getPrefString(PreferKey.nextKeys))
            tvReset.onClick {
                etPrev.setText("")
                etNext.setText("")
            }
            tvOk.setOnClickListener {
                context.putPrefString(PreferKey.prevKeys, etPrev.text?.toString())
                context.putPrefString(PreferKey.nextKeys, etNext.text?.toString())
                dismiss()
            }
        }
    }

    private fun captureKey(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DEL) return false
        if (view == null) return false
        val target = when {
            binding.etPrev.hasFocus() -> binding.etPrev
            binding.etNext.hasFocus() -> binding.etNext
            else -> return false
        }
        val editableText = target.editableText
        if (editableText.isEmpty() or editableText.endsWith(",")) {
            editableText.append(keyCode.toString())
        } else {
            editableText.append(",").append(keyCode.toString())
        }
        return true
    }

    override fun dismiss() {
        dialog?.currentFocus?.hideSoftInput()
        super.dismiss()
    }

}
