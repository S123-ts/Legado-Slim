package io.legado.app.ui.rank

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.RankBlocked
import io.legado.app.databinding.ItemRankBlockedBinding
import io.legado.app.lib.theme.accentColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RankBlockedAdapter(
    context: Context,
    private val callBack: CallBack
) : RecyclerAdapter<RankBlocked, ItemRankBlockedBinding>(context) {

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)

    /** 取消拉黑胶囊：强调色浅底 + 描边，按压用同色 ripple（每行独立实例） */
    private fun unblockBg(): RippleDrawable {
        val accent = context.accentColor
        val density = context.resources.displayMetrics.density
        val corner = 999f * density
        val stroke = (1f * density).toInt().coerceAtLeast(1)
        val content = GradientDrawable().apply {
            cornerRadius = corner
            setColor(ColorUtils.setAlphaComponent(accent, 0x1F))
            setStroke(stroke, accent)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = corner
            setColor(android.graphics.Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x40)),
            content,
            mask
        )
    }

    override fun getViewBinding(parent: ViewGroup): ItemRankBlockedBinding {
        return ItemRankBlockedBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRankBlockedBinding,
        item: RankBlocked,
        payloads: MutableList<Any>
    ) = binding.run {
        tvName.text = item.title
        tvAuthor.text = item.author
        tvTime.text = if (item.blockedTime > 0) timeFormat.format(Date(item.blockedTime)) else ""
        tvUnblock.background = unblockBg()
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRankBlockedBinding) {
        binding.tvUnblock.setOnClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let { callBack.unblock(it) }
        }
    }

    interface CallBack {
        fun unblock(item: RankBlocked)
    }
}
