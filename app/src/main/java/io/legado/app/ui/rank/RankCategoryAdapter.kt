package io.legado.app.ui.rank

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.ItemRankCategoryBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.rank.RankCategoryDef
import io.legado.app.utils.getCompatColor

class RankCategoryAdapter(
    context: Context,
    private val selected: Set<String>,
    private val callBack: CallBack
) : RecyclerAdapter<RankCategoryDef, ItemRankCategoryBinding>(context) {

    private val density = context.resources.displayMetrics.density
    private val primaryColor = context.primaryColor
    private val primaryTextColor = context.getCompatColor(R.color.primaryText)
    private val surfaceColor = context.getCompatColor(R.color.rank_surface)

    // 卡片背景按主题色缓存 ConstantState（换肤会重建 Activity）；每行从缓存克隆独立实例，避免跨行共享同一 Drawable
    // 选中=主色浅底+主色描边，未选=卡片底+分隔线描边
    private val normalBgState by lazy { buildCardBg(false).constantState }
    private val selectedBgState by lazy { buildCardBg(true).constantState }

    private fun cardBg(selected: Boolean): GradientDrawable {
        val state = if (selected) selectedBgState else normalBgState
        return state?.newDrawable()?.mutate() as? GradientDrawable ?: buildCardBg(selected)
    }

    private fun buildCardBg(selected: Boolean) = GradientDrawable().apply {
        cornerRadius = 14f * density
        val stroke = (1f * density).toInt().coerceAtLeast(1)
        if (selected) {
            setColor(ColorUtils.blendARGB(surfaceColor, primaryColor, 0.12f))
            setStroke(stroke, primaryColor)
        } else {
            setColor(surfaceColor)
            setStroke(stroke, context.getCompatColor(R.color.bg_divider_line))
        }
    }

    override fun getViewBinding(parent: ViewGroup): ItemRankCategoryBinding {
        return ItemRankCategoryBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRankCategoryBinding,
        item: RankCategoryDef,
        payloads: MutableList<Any>
    ) = binding.run {
        val isSelected = item.id in selected
        root.background = cardBg(isSelected)
        tvName.text = item.displayName
        tvName.setTextColor(if (isSelected) primaryColor else primaryTextColor)
        cbSelected.isChecked = isSelected
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRankCategoryBinding) {
        holder.itemView.setOnClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let {
                callBack.onToggle(it)
            }
        }
    }

    interface CallBack {
        fun onToggle(category: RankCategoryDef)
    }
}
