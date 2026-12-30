package io.legado.app.ui.main.rank

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.DiffUtil
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.dao.RankBookWithMeta
import io.legado.app.databinding.ItemRankBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.rank.RankFollows
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.gone
import io.legado.app.utils.ColorUtils as AppColorUtils

class RankAdapter(
    context: Context,
    private val fragment: Fragment,
    private val lifecycle: Lifecycle,
    private val callBack: CallBack
) : RecyclerAdapter<RankBookWithMeta, ItemRankBinding>(context) {

    private val density = context.resources.displayMetrics.density
    private val primaryColor = context.primaryColor
    private val accentColor = context.accentColor
    private val summaryColor = context.getCompatColor(R.color.tv_text_summary)
    private val cardColor = context.getCompatColor(R.color.rank_surface)
    private val accentTextColor = AppColorUtils.ensureContrast(accentColor, cardColor)
    private val followColor = AppColorUtils.ensureContrast(primaryColor, cardColor)

    // 胶囊背景按主题色缓存，convert 内不重复创建（主题切换会重建 Activity/Adapter）
    private val pillFollowOn by lazy {
        pill(followColor, ColorUtils.setAlphaComponent(followColor, 0x1F))
    }
    private val pillNormal by lazy {
        pill(
            ColorUtils.setAlphaComponent(summaryColor, 0x66),
            ColorUtils.setAlphaComponent(summaryColor, 0x14)
        )
    }
    private val pillDanger by lazy {
        pill(accentColor, ColorUtils.setAlphaComponent(accentColor, 0x1F))
    }

    private fun pill(strokeColor: Int, fillColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 999f * density
        setColor(fillColor)
        setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
    }

    /** 胶囊背景：每行独立副本（按压反馈由外层 40dp 触控容器的 ripple 提供） */
    private fun buttonBg(pill: GradientDrawable): GradientDrawable {
        return pill.constantState?.newDrawable()?.mutate() as? GradientDrawable ?: pill
    }

    override fun getViewBinding(parent: ViewGroup): ItemRankBinding {
        return ItemRankBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRankBinding,
        item: RankBookWithMeta,
        payloads: MutableList<Any>
    ) = binding.run {
        val book = item.book
        tvName.text = book.title
        tvAuthor.text = book.author
        // 性别只显示男/女：0=女，其余（1 / null，含未补齐）按频道兜底为男
        val female = item.metaGender == 0
        tvGender.text = context.getString(
            if (female) R.string.rank_gender_female else R.string.rank_gender_male
        )
        tvGender.setBackgroundResource(
            if (female) R.drawable.bg_rank_gender_female else R.drawable.bg_rank_gender_male
        )
        tvGender.setTextColor(
            context.getCompatColor(
                if (female) R.color.rank_gender_female_text else R.color.rank_gender_male_text
            )
        )
        ivCover.load(
            book.thumbUri,
            book.title,
            book.author,
            AppConfig.loadCoverOnlyWifi,
            fragment = fragment,
            lifecycle = lifecycle
        )
        val ratingText = if (item.metaRating == null) {
            context.getString(R.string.rank_rating_none)
        } else {
            "★ " + context.getString(R.string.rank_rating_value, item.metaRating)
        }
        val readLine = context.getString(
            R.string.rank_read_line, book.readCount, book.wordCount, ratingText
        )
        if (item.metaRating != null) {
            val start = readLine.lastIndexOf(ratingText)
            if (start >= 0) {
                val span = SpannableString(readLine)
                val end = start + ratingText.length
                span.setSpan(
                    ForegroundColorSpan(accentTextColor),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                span.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                tvRead.text = span
            } else {
                tvRead.text = readLine
            }
        } else {
            tvRead.text = readLine
        }
        tvLast.text = book.lastChapter
        // 「新」徽章（封面右上角）：7 天内首次入榜
        val isNew = book.createTime > 0 &&
            System.currentTimeMillis() - book.createTime <= NEW_BADGE_MS
        if (isNew) {
            bvUnread.setHighlight(true)
            bvUnread.text = context.getString(R.string.rank_badge_new)
        } else {
            bvUnread.gone()
        }
        // 行末胶囊：关注（本机切换）/ 拉黑（不改按钮文案，点击弹确认）
        val followed = RankFollows.isFollowed(book.bookId)
        tvFollow.text = context.getString(
            if (followed) R.string.rank_followed else R.string.rank_follow
        )
        tvFollow.setTextColor(if (followed) followColor else summaryColor)
        tvFollow.background = buttonBg(if (followed) pillFollowOn else pillNormal)
        tvBlock.setTextColor(accentTextColor)
        tvBlock.background = buttonBg(pillDanger)
    }

    /** 关注状态变化：只刷新对应行（不整表 notifyDataSetChanged） */
    fun notifyFollowChanged(bookId: String) {
        val index = getItems().indexOfFirst { it.book.bookId == bookId }
        if (index >= 0) {
            notifyItemChanged(index + getHeaderCount())
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRankBinding) {
        // 仅书名可点（打开阅读/搜索）；卡片其余区域点击不响应，长按仍可拉黑
        holder.itemView.setOnLongClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let {
                callBack.blockBook(it)
            }
            true
        }
        binding.tvName.setOnClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let {
                callBack.showBookInfo(it)
            }
        }
        binding.flFollow.setOnClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let {
                callBack.toggleFollow(it)
            }
        }
        binding.flBlock.setOnClickListener {
            getItem(holder.bindingAdapterPosition - getHeaderCount())?.let {
                callBack.blockBook(it)
            }
        }
    }

    interface CallBack {
        fun showBookInfo(item: RankBookWithMeta)
        fun blockBook(item: RankBookWithMeta)
        fun toggleFollow(item: RankBookWithMeta)
    }

    companion object {
        private const val NEW_BADGE_MS = 7L * 24 * 60 * 60 * 1000

        /** DiffUtil：同一 bookId 视为同一项；内容按数据类相等判断 */
        val DIFF = object : DiffUtil.ItemCallback<RankBookWithMeta>() {
            override fun areItemsTheSame(
                oldItem: RankBookWithMeta,
                newItem: RankBookWithMeta
            ): Boolean = oldItem.book.bookId == newItem.book.bookId

            override fun areContentsTheSame(
                oldItem: RankBookWithMeta,
                newItem: RankBookWithMeta
            ): Boolean = oldItem == newItem
        }
    }
}
