package io.legado.app.ui.widget.dialog

import android.content.DialogInterface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.databinding.DialogBottomListBinding
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.utils.dpToPx
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlin.math.min

/**
 * 通用底部列表选择面板：标题 + 单列选项，点击后经 FragmentResult 回调选中下标。
 */
class BottomListDialog : AppBottomSheetDialogFragment(R.layout.dialog_bottom_list),
    BottomDialogRequestCarrier {

    private val binding by viewBinding(DialogBottomListBinding::bind)
    private val title get() = requireArguments().getString(ARG_TITLE).orEmpty()
    private val items get() = requireArguments().getStringArrayList(ARG_ITEMS).orEmpty()
    override val requestKey: String
        get() = requireArguments().getString(ARG_REQUEST_KEY).orEmpty()
    private val selectedIndex get() = requireArguments().getInt(ARG_SELECTED, -1)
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
        val metrics = resources.displayMetrics
        val desired = (64.dpToPx() + items.size * 52.dpToPx())
            .coerceAtMost((metrics.heightPixels * maxHeightRatio).toInt())
            .coerceAtLeast(64.dpToPx() + 52.dpToPx())
        val width = min(metrics.widthPixels, maxWidthDp.dpToPx())
        dialog?.window?.setLayout(width, desired)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.tvTitle.text = title
        val primary = ThemeStore.textColorPrimary(requireContext())
        val accent = requireContext().accentTextColor
        val outValue = TypedValue()
        requireContext().theme.resolveAttribute(
            android.R.attr.selectableItemBackground, outValue, true
        )
        items.forEachIndexed { index, text ->
            val itemView = TextView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    52.dpToPx()
                )
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20.dpToPx(), 0, 20.dpToPx(), 0)
                textSize = 15f
                this.text = text
                setTextColor(if (index == selectedIndex) accent else primary)
                setBackgroundResource(outValue.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    parentFragmentManager.setFragmentResult(
                        requestKey,
                        Bundle().apply { putInt(ARG_INDEX, index) }
                    )
                    dismissAllowingStateLoss()
                }
            }
            binding.llItems.addView(itemView)
        }
    }

    companion object {
        const val ARG_INDEX = "index"
        private const val ARG_TITLE = "title"
        private const val ARG_ITEMS = "items"
        private const val ARG_REQUEST_KEY = "requestKey"
        private const val ARG_SELECTED = "selectedIndex"

        fun newInstance(
            requestKey: String,
            title: String,
            items: List<String>,
            selectedIndex: Int = -1,
            action: String = "",
            payload: Bundle = Bundle.EMPTY,
            hostTag: String = "",
        ): BottomListDialog = BottomListDialog().apply {
            arguments = Bundle().apply {
                putString(ARG_REQUEST_KEY, requestKey)
                putString(ARG_TITLE, title)
                putStringArrayList(ARG_ITEMS, ArrayList(items))
                putInt(ARG_SELECTED, selectedIndex)
                putString(ARG_DIALOG_ACTION, action)
                putBundle(ARG_DIALOG_PAYLOAD, payload)
                putString(ARG_DIALOG_HOST, hostTag)
            }
        }
    }
}

private const val BOTTOM_LIST_REQUEST_PREFIX = "bottom_list_"

fun Fragment.showBottomList(
    action: String,
    title: String,
    items: List<String>,
    payload: Bundle = Bundle.EMPTY,
    selectedIndex: Int = -1,
) {
    if (items.isEmpty()) return
    val manager = requireActivity().supportFragmentManager
    val requestKey = BOTTOM_LIST_REQUEST_PREFIX + System.nanoTime()
    registerBottomDialogResult(manager, this, requestKey, action, payload)
    BottomListDialog.newInstance(
        requestKey, title, items, selectedIndex, action, payload, fragmentHostTag(this)
    ).show(manager, "bottomList")
}

fun FragmentActivity.showBottomList(
    action: String,
    title: String,
    items: List<String>,
    payload: Bundle = Bundle.EMPTY,
    selectedIndex: Int = -1,
) {
    if (items.isEmpty()) return
    val manager = supportFragmentManager
    val requestKey = BOTTOM_LIST_REQUEST_PREFIX + System.nanoTime()
    registerBottomDialogResult(manager, this, requestKey, action, payload)
    BottomListDialog.newInstance(
        requestKey, title, items, selectedIndex, action, payload, HOST_TAG_ACTIVITY
    ).show(manager, "bottomList")
}
