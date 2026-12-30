package io.legado.app.ui.book.read

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.databinding.DialogRecyclerViewBinding
import io.legado.app.databinding.ItemCheckBoxBinding
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.ReadBook
import io.legado.app.ui.widget.dialog.AppBottomSheetDialogFragment
import io.legado.app.ui.widget.recycler.DragSelectTouchHelper
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible

/** 为当前书或书源导入预览选择替换规则。 */
class ManualReplaceRulesDialog() : AppBottomSheetDialogFragment(R.layout.dialog_recycler_view) {
    constructor(ids: List<Long>, requestId: String?) : this() {
        arguments = Bundle().apply {
            putBoolean("sourceReplacement", true)
            putLongArray("selectedIds", ids.toLongArray())
            putString("requestId", requestId)
        }
    }

    interface Callback {
        fun onManualSourceRulesSelected(ids: List<Long>, requestId: String?)
    }

    private val sourceReplacement get() = arguments?.getBoolean("sourceReplacement") == true

    private val binding by viewBinding(DialogRecyclerViewBinding::bind)
    private val viewModel by activityViewModels<ReadBookViewModel>()
    private val adapter by lazy { RulesAdapter(requireContext()) }
    private var candidates: List<ReplaceRule> = emptyList()

    override val heightRatio: Float = 0.75f

    /** 列表支持向下拖选（DragSelectTouchHelper），列表内按下不接管为拖关 */
    override val dragDismissFromList: Boolean = false

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val book = ReadBook.book
        if (!sourceReplacement && book == null) {
            dismissAllowingStateLoss()
            return
        }
        binding.toolBar.setBackgroundColor(Color.TRANSPARENT)
        binding.toolBar.setTitleTextColor(ThemeStore.textColorPrimary(requireContext()))
        binding.toolBar.setTitle(R.string.manual_replace_rule)
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter
        candidates = if (sourceReplacement) appDb.replaceRuleDao.findEnabledBySourceScope()
            else appDb.replaceRuleDao.findManualCandidates()
        val selected = savedInstanceState?.getLongArray("selectedIds")?.toList()
            ?: if (sourceReplacement) arguments?.getLongArray("selectedIds")?.toList().orEmpty()
            else book!!.config.manualReplaceRuleIds
        adapter.selectedIds.addAll(selected)
        adapter.selectedIds.retainAll(candidates.mapTo(hashSetOf(), ReplaceRule::id))
        adapter.setItems(candidates)

        binding.tvCancel.visible()
        binding.tvCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.tvOk.visible()
        binding.tvOk.setOnClickListener {
            val ids = candidates.filter { it.id in adapter.selectedIds }.map { it.id }
            if (sourceReplacement) {
                (parentFragment as? Callback)?.onManualSourceRulesSelected(ids, arguments?.getString("requestId"))
            } else {
                book!!.config.manualReplaceRuleIds = ids
                // 选过规则才进入手动模式；清空选择即回到全局启用规则
                book!!.config.manualReplaceRuleEnabled = ids.isNotEmpty()
                // 手动选规则是显式启用净化：EPUB/图片书默认关闭总开关，不置 true 规则会被静默拦掉
                if (ids.isNotEmpty()) {
                    book!!.config.useReplaceRule = true
                }
                ReadBook.saveRead()
                viewModel.replaceRuleChanged()
            }
            dismissAllowingStateLoss()
        }
        binding.tvFooterLeft.visible()
        binding.tvFooterLeft.setOnClickListener {
            if (adapter.selectedIds.size == candidates.size) {
                adapter.selectedIds.clear()
            } else {
                adapter.selectedIds.addAll(candidates.map(ReplaceRule::id))
            }
            adapter.notifyDataSetChanged()
            updateFooter()
        }
        updateFooter()

        val dragSelectTouchHelper = DragSelectTouchHelper(adapter.dragSelectCallback)
            .setSlideArea(16, 50)
        dragSelectTouchHelper.attachToRecyclerView(binding.recyclerView)
        dragSelectTouchHelper.activeSlideSelect()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLongArray("selectedIds", adapter.selectedIds.toLongArray())
        super.onSaveInstanceState(outState)
    }

    private fun updateFooter() {
        val selected = adapter.selectedIds.size
        val all = selected == candidates.size
        binding.tvFooterLeft.text = getString(
            if (all) R.string.select_cancel_count else R.string.select_all_count,
            selected,
            candidates.size,
        )
    }

    private inner class RulesAdapter(context: android.content.Context) :
        RecyclerAdapter<ReplaceRule, ItemCheckBoxBinding>(context) {

        val selectedIds = linkedSetOf<Long>()

        override fun getViewBinding(parent: ViewGroup): ItemCheckBoxBinding {
            return ItemCheckBoxBinding.inflate(inflater, parent, false)
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemCheckBoxBinding,
            item: ReplaceRule,
            payloads: MutableList<Any>,
        ) {
            binding.checkBox.text = item.getDisplayNameGroup()
            binding.checkBox.isChecked = item.id in selectedIds
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemCheckBoxBinding) {
            binding.checkBox.setOnUserCheckedChangeListener { isChecked ->
                getItem(holder.layoutPosition)?.let { item ->
                    if (isChecked) selectedIds.add(item.id) else selectedIds.remove(item.id)
                    notifyItemChanged(holder.layoutPosition)
                    updateFooter()
                }
            }
            binding.root.setOnClickListener { binding.checkBox.performClick() }
        }

        val dragSelectCallback =
            object : DragSelectTouchHelper.AdvanceCallback<ReplaceRule>(Mode.ToggleAndReverse) {
                override fun currentSelectedId(): MutableSet<ReplaceRule> {
                    return getItems().filter { it.id in selectedIds }.toMutableSet()
                }

                override fun getItemId(position: Int): ReplaceRule {
                    return getItem(position)!!
                }

                override fun updateSelectState(position: Int, isSelected: Boolean): Boolean {
                    val item = getItem(position) ?: return false
                    if (isSelected) selectedIds.add(item.id) else selectedIds.remove(item.id)
                    notifyItemChanged(position)
                    updateFooter()
                    return true
                }
            }
    }
}
