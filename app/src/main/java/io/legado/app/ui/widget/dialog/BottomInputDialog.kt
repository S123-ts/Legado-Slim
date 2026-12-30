package io.legado.app.ui.widget.dialog

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.databinding.DialogBottomInputBinding
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 通用底部输入面板：标题 + 单行输入 + 取消/确定，确定后经 FragmentResult 回传文本。
 */
class BottomInputDialog : AppBottomSheetDialogFragment(R.layout.dialog_bottom_input),
    BottomDialogRequestCarrier {

    private val binding by viewBinding(DialogBottomInputBinding::bind)
    private val title get() = requireArguments().getString(ARG_TITLE).orEmpty()
    private val hint get() = requireArguments().getString(ARG_HINT).orEmpty()
    private val initialText get() = requireArguments().getString(ARG_TEXT).orEmpty()
    override val requestKey: String
        get() = requireArguments().getString(ARG_REQUEST_KEY).orEmpty()
    private val allowEmpty get() = requireArguments().getBoolean(ARG_ALLOW_EMPTY, true)
    private val emptyErrorRes get() = requireArguments().getInt(ARG_EMPTY_ERROR_RES, 0)
    override val dialogAction: String
        get() = requireArguments().getString(ARG_DIALOG_ACTION).orEmpty()
    override val dialogPayload: Bundle
        get() = requireArguments().getBundle(ARG_DIALOG_PAYLOAD) ?: Bundle.EMPTY
    override val dialogHostTag: String
        get() = requireArguments().getString(ARG_DIALOG_HOST).orEmpty()

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // 结果已同步分发；面板销毁后清掉一次性监听，避免重复打开累积
        if (requestKey.isNotEmpty()) {
            fragmentManager?.clearFragmentResultListener(requestKey)
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.tvTitle.text = title
        binding.tvCancel.setTextColor(ThemeStore.textColorPrimary(requireContext()))
        binding.tvOk.setTextColor(requireContext().accentTextColor)
        binding.editView.hint = hint
        binding.editView.setText(initialText)
        binding.editView.setSelection(initialText.length)
        binding.tvCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.tvOk.setOnClickListener {
            val text = binding.editView.text?.toString()?.trim().orEmpty()
            if (!allowEmpty && text.isEmpty()) {
                if (emptyErrorRes != 0) toastOnUi(emptyErrorRes)
                return@setOnClickListener
            }
            parentFragmentManager.setFragmentResult(
                requestKey,
                Bundle().apply { putString(ARG_RESULT_TEXT, text) }
            )
            dismissAllowingStateLoss()
        }
    }

    companion object {
        const val ARG_RESULT_TEXT = "text"
        private const val ARG_TITLE = "title"
        private const val ARG_HINT = "hint"
        private const val ARG_TEXT = "initialText"
        private const val ARG_REQUEST_KEY = "requestKey"
        private const val ARG_ALLOW_EMPTY = "allowEmpty"
        private const val ARG_EMPTY_ERROR_RES = "emptyErrorRes"

        fun newInstance(
            requestKey: String,
            title: String,
            hint: String,
            initialText: String,
            allowEmpty: Boolean,
            emptyErrorRes: Int,
            action: String = "",
            payload: Bundle = Bundle.EMPTY,
            hostTag: String = "",
        ): BottomInputDialog = BottomInputDialog().apply {
            arguments = Bundle().apply {
                putString(ARG_REQUEST_KEY, requestKey)
                putString(ARG_TITLE, title)
                putString(ARG_HINT, hint)
                putString(ARG_TEXT, initialText)
                putBoolean(ARG_ALLOW_EMPTY, allowEmpty)
                putInt(ARG_EMPTY_ERROR_RES, emptyErrorRes)
                putString(ARG_DIALOG_ACTION, action)
                putBundle(ARG_DIALOG_PAYLOAD, payload)
                putString(ARG_DIALOG_HOST, hostTag)
            }
        }
    }
}

private const val BOTTOM_INPUT_REQUEST_PREFIX = "bottom_input_"

fun Fragment.showBottomInput(
    action: String,
    title: String,
    hint: String,
    initialText: String = "",
    allowEmpty: Boolean = true,
    emptyErrorRes: Int = 0,
    payload: Bundle = Bundle.EMPTY,
) {
    val manager = requireActivity().supportFragmentManager
    val requestKey = BOTTOM_INPUT_REQUEST_PREFIX + System.nanoTime()
    registerBottomDialogResult(manager, this, requestKey, action, payload)
    BottomInputDialog.newInstance(
        requestKey, title, hint, initialText, allowEmpty, emptyErrorRes,
        action, payload, fragmentHostTag(this)
    ).show(manager, "bottomInput")
}

fun FragmentActivity.showBottomInput(
    action: String,
    title: String,
    hint: String,
    initialText: String = "",
    allowEmpty: Boolean = true,
    emptyErrorRes: Int = 0,
    payload: Bundle = Bundle.EMPTY,
) {
    val manager = supportFragmentManager
    val requestKey = BOTTOM_INPUT_REQUEST_PREFIX + System.nanoTime()
    registerBottomDialogResult(manager, this, requestKey, action, payload)
    BottomInputDialog.newInstance(
        requestKey, title, hint, initialText, allowEmpty, emptyErrorRes,
        action, payload, HOST_TAG_ACTIVITY
    ).show(manager, "bottomInput")
}
