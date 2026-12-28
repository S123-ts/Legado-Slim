package io.legado.app.ui.main.bookshelf.shelf

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCollection
import io.legado.app.databinding.ItemBookshelfGrid2Binding
import io.legado.app.databinding.ItemBookshelfGridBinding
import io.legado.app.databinding.ItemBookshelfGridCollectionBinding
import io.legado.app.databinding.ItemBookshelfListBinding
import io.legado.app.databinding.ItemBookshelfListCollectionBinding
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.updateBookshelfReadProgress
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.visible
import splitties.views.onLongClick

/**
 * 书架适配器：支持列表 / 网格三列，书籍条目与书组条目混排。
 */
class ShelfAdapter(
    private val context: Context,
    private val callBack: CallBack,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val inflater: LayoutInflater = LayoutInflater.from(context)
    private val isGrid = AppConfig.bookshelfLayout >= 2
    private val showBookname = AppConfig.showBookname

    private val diffItemCallback = object : DiffUtil.ItemCallback<Any>() {
        override fun areItemsTheSame(oldItem: Any, newItem: Any): Boolean {
            return when {
                oldItem is Book && newItem is Book -> oldItem.bookUrl == newItem.bookUrl
                oldItem is ShelfCollectionItem && newItem is ShelfCollectionItem ->
                    oldItem.collection.id == newItem.collection.id

                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: Any, newItem: Any): Boolean {
            return when {
                oldItem is Book && newItem is Book ->
                    oldItem.durChapterTime == newItem.durChapterTime &&
                        oldItem.durChapterTitle == newItem.durChapterTitle &&
                        oldItem.latestChapterTitle == newItem.latestChapterTitle &&
                        oldItem.name == newItem.name &&
                        oldItem.author == newItem.author &&
                        oldItem.lastCheckCount == newItem.lastCheckCount &&
                        oldItem.getDisplayCover() == newItem.getDisplayCover() &&
                        oldItem.getUnreadChapterNum() == newItem.getUnreadChapterNum()

                oldItem is ShelfCollectionItem && newItem is ShelfCollectionItem ->
                    oldItem.collection == newItem.collection &&
                        oldItem.books.size == newItem.books.size &&
                        oldItem.coverSignature == newItem.coverSignature

                else -> false
            }
        }
    }

    private val differ by lazy { AsyncListDiffer(this, diffItemCallback) }

    fun submitList(items: List<Any>) {
        differ.submitList(items)
    }

    fun getItem(position: Int): Any? = differ.currentList.getOrNull(position)

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int {
        return if (getItem(position) is ShelfCollectionItem) TYPE_COLLECTION else TYPE_BOOK
    }

    fun notification(bookUrl: String) {
        for (i in 0 until itemCount) {
            when (val item = getItem(i)) {
                is Book -> if (item.bookUrl == bookUrl) {
                    notifyItemChanged(i)
                    return
                }

                is ShelfCollectionItem -> if (item.previewBooks.any { it.bookUrl == bookUrl }) {
                    notifyItemChanged(i)
                }
            }
        }
    }

    fun notifyAllChanged() {
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == TYPE_COLLECTION) {
            return if (isGrid) {
                CollectionGridViewHolder(
                    ItemBookshelfGridCollectionBinding.inflate(inflater, parent, false)
                )
            } else {
                CollectionListViewHolder(
                    ItemBookshelfListCollectionBinding.inflate(inflater, parent, false)
                )
            }
        }
        if (isGrid) {
            return if (showBookname == 2) {
                GridBookViewHolder2(ItemBookshelfGrid2Binding.inflate(inflater, parent, false))
            } else {
                GridBookViewHolder(ItemBookshelfGridBinding.inflate(inflater, parent, false))
            }
        }
        return ListBookViewHolder(ItemBookshelfListBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is ListBookViewHolder -> (getItem(position) as? Book)?.let {
                holder.registerListener(it)
                holder.onBind(it)
            }

            is GridBookViewHolder -> (getItem(position) as? Book)?.let {
                holder.registerListener(it)
                holder.onBind(it)
            }

            is GridBookViewHolder2 -> (getItem(position) as? Book)?.let {
                holder.registerListener(it)
                holder.onBind(it)
            }

            is CollectionListViewHolder -> (getItem(position) as? ShelfCollectionItem)?.let {
                holder.onBind(it)
            }

            is CollectionGridViewHolder -> (getItem(position) as? ShelfCollectionItem)?.let {
                holder.onBind(it)
            }
        }
    }

    inner class CollectionListViewHolder(val binding: ItemBookshelfListCollectionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private val memberCovers = listOf(
            binding.ivMember1,
            binding.ivMember2,
            binding.ivMember3,
            binding.ivMember4,
        )

        fun onBind(item: ShelfCollectionItem) = binding.run {
            tvName.text = item.collection.name
            tvCount.text = context.getString(R.string.bookshelf_section_count, item.books.size)
            ivCover.load(null, item.previewBooks)
            if (item.previewBooks.isEmpty()) {
                llMembers.gone()
            } else {
                llMembers.visible()
                memberCovers.forEachIndexed { index, cover ->
                    val book = item.previewBooks.getOrNull(index)
                    if (book == null) {
                        cover.gone()
                    } else {
                        cover.visible()
                        cover.load(
                            book.displayCover,
                            book.name,
                            book.author,
                            sourceOrigin = book.coverSourceOrigin,
                        )
                    }
                }
            }
            root.setOnClickListener {
                callBack.onCollectionClick(item.collection)
            }
        }
    }

    inner class CollectionGridViewHolder(val binding: ItemBookshelfGridCollectionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: ShelfCollectionItem) = binding.run {
            tvName.text = item.collection.name
            tvCount.text = context.getString(R.string.bookshelf_section_count, item.books.size)
            ivCover.load(null, item.previewBooks)
            root.setOnClickListener {
                callBack.onCollectionClick(item.collection)
            }
        }
    }

    inner class ListBookViewHolder(val binding: ItemBookshelfListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: Book) = binding.run {
            tvName.text = item.name
            tvAuthor.text = item.author
            tvRead.text = item.durChapterTitle
            tvLast.text = item.latestChapterTitle
            ivCover.load(item, false)
            flHasNew.visible()
            ivAuthor.visible()
            ivLast.visible()
            ivRead.visible()
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.root.setOnClickListener {
                callBack.onBookClick(item)
            }
            binding.root.onLongClick {
                callBack.onBookLongClick(item)
            }
        }

        private fun upRefresh(binding: ItemBookshelfListBinding, item: Book) {
            binding.pbReadProgress.updateBookshelfReadProgress(item, binding.tvReadPercent)
            if (!item.isLocal && callBack.isUpdate(item.bookUrl)) {
                binding.bvUnread.invisible()
                binding.rlLoading.visible()
            } else {
                binding.rlLoading.gone()
                if (AppConfig.showUnread) {
                    binding.bvUnread.setHighlight(item.lastCheckCount > 0)
                    binding.bvUnread.setBadgeCount(item.getUnreadChapterNum())
                } else {
                    binding.bvUnread.invisible()
                }
            }
        }
    }

    inner class GridBookViewHolder(val binding: ItemBookshelfGridBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: Book) = binding.run {
            if (showBookname == 1) {
                tvName.gone()
            } else {
                tvName.visible()
                tvName.text = item.name
            }
            ivCover.load(item, false)
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.root.setOnClickListener {
                callBack.onBookClick(item)
            }
            binding.root.onLongClick {
                callBack.onBookLongClick(item)
            }
        }

        private fun upRefresh(binding: ItemBookshelfGridBinding, item: Book) {
            binding.pbReadProgress.updateBookshelfReadProgress(item)
            if (!item.isLocal && callBack.isUpdate(item.bookUrl)) {
                binding.bvUnread.invisible()
                binding.rlLoading.visible()
            } else {
                binding.rlLoading.inVisible()
                if (AppConfig.showUnread) {
                    binding.bvUnread.setBadgeCount(item.getUnreadChapterNum())
                    binding.bvUnread.setHighlight(item.lastCheckCount > 0)
                } else {
                    binding.bvUnread.invisible()
                }
            }
        }
    }

    inner class GridBookViewHolder2(val binding: ItemBookshelfGrid2Binding) :
        RecyclerView.ViewHolder(binding.root) {

        fun onBind(item: Book) = binding.run {
            tvName.text = item.name
            ivCover.load(item, false)
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.root.setOnClickListener {
                callBack.onBookClick(item)
            }
            binding.root.onLongClick {
                callBack.onBookLongClick(item)
            }
        }

        private fun upRefresh(binding: ItemBookshelfGrid2Binding, item: Book) {
            binding.pbReadProgress.updateBookshelfReadProgress(item)
            if (!item.isLocal && callBack.isUpdate(item.bookUrl)) {
                binding.bvUnread.invisible()
                binding.rlLoading.visible()
            } else {
                binding.rlLoading.inVisible()
                if (AppConfig.showUnread) {
                    binding.bvUnread.setBadgeCount(item.getUnreadChapterNum())
                    binding.bvUnread.setHighlight(item.lastCheckCount > 0)
                } else {
                    binding.bvUnread.invisible()
                }
            }
        }
    }

    interface CallBack {
        fun onBookClick(book: Book)
        fun onBookLongClick(book: Book)
        fun onCollectionClick(collection: BookCollection)
        fun isUpdate(bookUrl: String): Boolean
    }

    private companion object {
        const val TYPE_BOOK = 0
        const val TYPE_COLLECTION = 1
    }
}
