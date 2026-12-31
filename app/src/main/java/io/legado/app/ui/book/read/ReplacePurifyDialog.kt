package io.legado.app.ui.book.read

import android.content.Context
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
import io.legado.app.databinding.DialogReplacePurifyBinding
import io.legado.app.databinding.ItemCheckBoxBinding
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.ReadBook
import io.legado.app.ui.widget.dialog.AppBottomSheetDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible

/** 阅读页替换净化单入口：总开关 + 模式选择 + 手动规则勾选。 */
class ReplacePurifyDialog : AppBottomSheetDialogFragment(R.layout.dialog_replace_purify) {

    interface Host {
        fun openReplaceRuleFromPurifyPanel()
    }

    private val binding by viewBinding(DialogReplacePurifyBinding::bind)
    private val viewModel by activityViewModels<ReadBookViewModel>()
    private val adapter by lazy { RulesAdapter(requireContext()) }
    private var candidates: List<ReplaceRule> = emptyList()
    private val selectedIds = linkedSetOf<Long>()

    override val heightRatio: Float = 0.75f
    override val dragDismissFromList: Boolean = false

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val book = ReadBook.book
        if (book == null) {
            dismiss()
            return
        }
        binding.toolBar.setBackgroundColor(Color.TRANSPARENT)
        binding.toolBar.setTitleTextColor(ThemeStore.textColorPrimary(requireContext()))
        binding.toolBar.setTitle(R.string.replace_purify)
        binding.tvManage.setOnClickListener {
            (activity as? Host)?.openReplaceRuleFromPurifyPanel()
        }
        candidates = appDb.replaceRuleDao.findManualCandidates().filter { it.isEnabled }
        val candidateIds = candidates.mapTo(hashSetOf(), ReplaceRule::id)
        val savedIds = savedInstanceState?.getLongArray("selectedIds")?.toList()
        selectedIds.addAll(savedIds ?: book.config.manualReplaceRuleIds)
        selectedIds.retainAll(candidateIds)
        binding.rvReplaceRules.layoutManager = LinearLayoutManager(requireContext())
        binding.rvReplaceRules.adapter = adapter
        adapter.setItems(candidates)
        binding.swReplaceEnable.isChecked = book.getUseReplaceRule()
        binding.rgReplaceMode.check(
            if (book.config.manualReplaceRuleEnabled) R.id.rb_replace_selected else R.id.rb_replace_all
        )
        binding.swReplaceEnable.setOnUserCheckedChangeListener { updateControls() }
        binding.rgReplaceMode.setOnCheckedChangeListener { _, _ -> updateControls() }
        binding.tvFooterLeft.setOnClickListener {
            if (selectedIds.size == candidates.size) selectedIds.clear()
            else selectedIds.addAll(candidateIds)
            adapter.notifyDataSetChanged()
            updateControls()
        }
        binding.tvCancel.setOnClickListener { dismiss() }
        binding.tvOk.setOnClickListener {
            val use = binding.swReplaceEnable.isChecked
            val manual = binding.rgReplaceMode.checkedRadioButtonId == R.id.rb_replace_selected
            val ids = candidates.filter { it.id in selectedIds }.map { it.id }
            book.config.useReplaceRule = use
            book.config.manualReplaceRuleEnabled = manual && ids.isNotEmpty()
            book.config.manualReplaceRuleIds = ids
            ReadBook.saveRead()
            viewModel.replaceRuleChanged()
            dismiss()
        }
        updateControls()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray("selectedIds", selectedIds.toLongArray())
    }

    private fun isSelectedMode(): Boolean =
        binding.rgReplaceMode.checkedRadioButtonId == R.id.rb_replace_selected

    private fun updateControls() {
        val enabled = binding.swReplaceEnable.isChecked
        val selectedMode = enabled && isSelectedMode()
        binding.rgReplaceMode.isEnabled = enabled
        for (i in 0 until binding.rgReplaceMode.childCount) {
            binding.rgReplaceMode.getChildAt(i).isEnabled = enabled
        }
        binding.tvFooterLeft.visible(selectedMode)
        binding.rvReplaceRules.visible(selectedMode)
        val active = when {
            !enabled -> 0
            isSelectedMode() -> candidates.count { it.id in selectedIds }
            else -> candidates.size
        }
        binding.tvReplaceCount.text = getString(R.string.replace_purify_count, active)
        val all = selectedIds.size == candidates.size && candidates.isNotEmpty()
        binding.tvFooterLeft.text = getString(
            if (all) R.string.select_cancel_count else R.string.select_all_count,
            selectedIds.size,
            candidates.size
        )
    }

    private inner class RulesAdapter(context: Context) :
        RecyclerAdapter<ReplaceRule, ItemCheckBoxBinding>(context) {

        override fun getViewBinding(parent: ViewGroup): ItemCheckBoxBinding =
            ItemCheckBoxBinding.inflate(inflater, parent, false)

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemCheckBoxBinding,
            item: ReplaceRule,
            payloads: MutableList<Any>
        ) {
            binding.checkBox.text = item.getDisplayNameGroup()
            binding.checkBox.isChecked = item.id in selectedIds
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemCheckBoxBinding) {
            binding.checkBox.setOnUserCheckedChangeListener { checked ->
                getItem(holder.layoutPosition)?.let { item ->
                    if (checked) selectedIds.add(item.id) else selectedIds.remove(item.id)
                    notifyItemChanged(holder.layoutPosition)
                    updateControls()
                }
            }
            binding.root.setOnClickListener { binding.checkBox.performClick() }
        }
    }
}
