package io.legado.app.ui.replace

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.databinding.ItemReplaceRuleBinding
import io.legado.app.lib.prefs.Preference
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.ui.widget.popupActionMenu
import io.legado.app.ui.widget.recycler.DragSelectTouchHelper
import io.legado.app.ui.widget.recycler.ItemTouchCallback
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.visible


class ReplaceRuleAdapter(context: Context, var callBack: CallBack) :
    RecyclerAdapter<ReplaceRule, ItemReplaceRuleBinding>(context),
    ItemTouchCallback.Callback {

    private val selected = linkedSetOf<ReplaceRule>()

    val selection: List<ReplaceRule>
        get() {
            return getItems().filter {
                selected.contains(it)
            }
        }

    val diffItemCallBack = object : DiffUtil.ItemCallback<ReplaceRule>() {

        override fun areItemsTheSame(oldItem: ReplaceRule, newItem: ReplaceRule): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: ReplaceRule, newItem: ReplaceRule): Boolean {
            if (oldItem.name != newItem.name) {
                return false
            }
            if (oldItem.group != newItem.group) {
                return false
            }
            if (oldItem.isEnabled != newItem.isEnabled) {
                return false
            }
            if (oldItem.pattern != newItem.pattern
                || oldItem.replacement != newItem.replacement
                || oldItem.isRegex != newItem.isRegex
            ) {
                return false
            }
            return true
        }

        override fun getChangePayload(oldItem: ReplaceRule, newItem: ReplaceRule): Any? {
            val payload = Bundle()
            if (oldItem.name != newItem.name
                || oldItem.group != newItem.group
                || oldItem.pattern != newItem.pattern
                || oldItem.replacement != newItem.replacement
                || oldItem.isRegex != newItem.isRegex
            ) {
                payload.putBoolean("upName", true)
            }
            if (oldItem.isEnabled != newItem.isEnabled) {
                payload.putBoolean("enabled", newItem.isEnabled)
            }
            if (payload.isEmpty) {
                return null
            }
            return payload
        }
    }

    fun selectAll() {
        getItems().forEach {
            selected.add(it)
        }
        notifyItemRangeChanged(0, itemCount, Bundle().apply {
            putString("selected", null)
        })
        callBack.upCountView()
    }

    fun revertSelection() {
        getItems().forEach {
            if (selected.contains(it)) {
                selected.remove(it)
            } else {
                selected.add(it)
            }
        }
        notifyItemRangeChanged(0, itemCount, Bundle().apply {
            putString("selected", null)
        })
        callBack.upCountView()
    }

    fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        notifyItemRangeChanged(0, itemCount, Bundle().apply {
            putString("selected", null)
        })
        callBack.upCountView()
    }

    override fun getViewBinding(parent: ViewGroup): ItemReplaceRuleBinding {
        return ItemReplaceRuleBinding.inflate(inflater, parent, false)
    }

    override fun onCurrentListChanged() {
        callBack.upCountView()
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemReplaceRuleBinding,
        item: ReplaceRule,
        payloads: MutableList<Any>
    ) {
        binding.run {
            if (payloads.isEmpty()) {
                Preference.applyCardBackground(root.context, root)
                upRuleContent(binding, item)
                swtEnabled.isChecked = item.isEnabled
                cbSelect.isChecked = selected.contains(item)
            } else {
                for (i in payloads.indices) {
                    val bundle = payloads[i] as Bundle
                    bundle.keySet().forEach {
                        when (it) {
                            "selected" -> cbSelect.isChecked = selected.contains(item)
                            "upName" -> upRuleContent(binding, item)
                            "enabled" -> {
                                swtEnabled.isChecked = item.isEnabled
                                upRuleContent(binding, item)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun upRuleContent(binding: ItemReplaceRuleBinding, item: ReplaceRule) {
        binding.run {
            val pattern = formatPattern(item.pattern)
            tvName.text = item.name.ifBlank { pattern }
            tvRegexBadge.visible(item.isRegex)
            val group = item.group?.trim().orEmpty()
            if (group.isEmpty()) {
                tvGroup.visible(false)
            } else {
                tvGroup.visible(true)
                tvGroup.text = group
                tvGroup.setTextColor(root.context.accentTextColor)
                tvGroup.background = GradientDrawable().apply {
                    cornerRadius = 6 * root.resources.displayMetrics.density
                    setColor(ColorUtils.withAlpha(root.context.accentColor, 0.12f))
                }
            }
            val replacement = item.replacement.replace('\n', ' ').trim()
            tvRuleSummary.text = when {
                pattern.isEmpty() -> replacement
                replacement.isEmpty() -> pattern
                else -> "$pattern → $replacement"
            }
            tvRuleSummary.visible(tvRuleSummary.text.isNotEmpty())
            val contentAlpha = if (item.isEnabled) 1f else 0.4f
            tvName.alpha = contentAlpha
            tvRegexBadge.alpha = contentAlpha
            tvGroup.alpha = contentAlpha
            tvRuleSummary.alpha = contentAlpha
        }
    }

    /** 摘要用的单行正则：去掉行内标志与 # 注释行，折叠换行和多余空白 */
    private fun formatPattern(pattern: String): String {
        val lines = pattern.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.isEmpty()) return pattern.replace('\n', ' ').trim()
        return lines.joinToString(" ")
            .replace(Regex("""^\(\?[a-zA-Z]+\)\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .replace("(?: ", "(?:")
            .replace(" |", "|")
            .replace("| ", "|")
            .trim()
    }

    private fun toggleSelection(position: Int, item: ReplaceRule) {
        if (selected.contains(item)) {
            selected.remove(item)
        } else {
            selected.add(item)
        }
        notifyItemChanged(position, Bundle().apply { putString("selected", null) })
        callBack.upCountView()
    }

    override fun onSwiped(adapterPosition: Int) {
        val rule = getItem(adapterPosition) ?: return
        notifyItemChanged(adapterPosition)
        callBack.delete(rule)
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemReplaceRuleBinding) {
        binding.apply {
            root.setOnClickListener {
                getItem(holder.layoutPosition)?.let {
                    callBack.edit(it)
                }
            }
            root.setOnLongClickListener {
                // 可拖拽排序时长按归拖拽，不做多选（多选走左侧复选框）
                if (callBack.canDrag()) return@setOnLongClickListener false
                val position = holder.layoutPosition
                getItem(position)?.let { item ->
                    toggleSelection(position, item)
                    true
                } ?: false
            }
            swtEnabled.setOnUserCheckedChangeListener { isChecked ->
                getItem(holder.layoutPosition)?.let {
                    callBack.enable(isChecked, it)
                }
            }
            cbSelect.setOnClickListener {
                getItem(holder.layoutPosition)?.let {
                    if (cbSelect.isChecked) {
                        selected.add(it)
                    } else {
                        selected.remove(it)
                    }
                }
                callBack.upCountView()
            }
            ivMenuMore.setOnClickListener {
                showMenu(ivMenuMore, holder.layoutPosition)
            }
        }
    }

    private fun showMenu(view: View, position: Int) {
        val item = getItem(position) ?: return
        popupActionMenu(context) {
            item(context.getString(R.string.to_top), "top")
            item(context.getString(R.string.to_bottom), "bottom")
            item(context.getString(R.string.delete), "delete")
            danger("delete")
        }.show(view) { action ->
            when (action) {
                "top" -> callBack.toTop(item)
                "bottom" -> callBack.toBottom(item)
                "delete" -> {
                    // 确认与删除成功由宿主/Flow 刷新收口；这里不动选中集，避免取消确认后状态不一致
                    callBack.delete(item)
                }
            }
        }
    }

    private var dragStartPosition = RecyclerView.NO_POSITION
    private var draggedKey: Long? = null
    private var draggedHolder: RecyclerView.ViewHolder? = null

    override fun canStartDrag() = !listUpdatesPaused

    override fun onDragStarted(viewHolder: RecyclerView.ViewHolder) {
        if (listUpdatesPaused) return
        val position = viewHolder.bindingAdapterPosition
        val source = getItem(position) ?: return
        pauseListUpdates()
        dragStartPosition = position
        draggedKey = source.id
        draggedHolder = viewHolder
    }

    override fun swap(srcPosition: Int, targetPosition: Int): Boolean {
        val source = getItem(srcPosition) ?: return false
        if (getItem(targetPosition) == null) return false
        if (draggedHolder == null || source.id != draggedKey) {
            return false
        }
        swapItem(srcPosition, targetPosition)
        return true
    }

    override fun onClearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        if (viewHolder !== draggedHolder) return
        val start = dragStartPosition
        val key = draggedKey
        dragStartPosition = RecyclerView.NO_POSITION
        draggedKey = null
        draggedHolder = null
        fun finish() {
            resumeListUpdates()
            callBack.reload()
        }
        val end = viewHolder.bindingAdapterPosition
        val moved = getItem(end)?.takeIf { it.id == key }
        if (start == RecyclerView.NO_POSITION || end == RecyclerView.NO_POSITION || start == end || moved == null) {
            finish()
            return
        }
        val after = end > start
        val target = getItem(if (after) end - 1 else end + 1)
        if (target == null) {
            finish()
            return
        }
        callBack.move(moved.id, target.id, after, ::finish)
    }

    val dragSelectCallback: DragSelectTouchHelper.Callback =
        object : DragSelectTouchHelper.AdvanceCallback<ReplaceRule>(Mode.ToggleAndReverse) {
            override fun currentSelectedId(): MutableSet<ReplaceRule> {
                return selected
            }

            override fun getItemId(position: Int): ReplaceRule {
                return getItem(position)!!
            }

            override fun updateSelectState(position: Int, isSelected: Boolean): Boolean {
                getItem(position)?.let {
                    if (isSelected) {
                        selected.add(it)
                    } else {
                        selected.remove(it)
                    }
                    notifyItemChanged(position, Bundle().apply {
                        putString("selected", null)
                    })
                    callBack.upCountView()
                    return true
                }
                return false
            }
        }

    interface CallBack {
        fun canDrag(): Boolean
        fun enable(enable: Boolean, rule: ReplaceRule)
        fun delete(rule: ReplaceRule)
        fun edit(rule: ReplaceRule)
        fun toTop(rule: ReplaceRule)
        fun toBottom(rule: ReplaceRule)
        fun move(ruleId: Long, targetId: Long, after: Boolean, onFinally: () -> Unit)
        fun reload()
        fun upCountView()
    }
}
