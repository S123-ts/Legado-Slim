package io.legado.app.ui.main.bookshelf.shelf

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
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
import io.legado.app.lib.prefs.Preference
import io.legado.app.ui.main.bookshelf.updateBookshelfReadProgress
import io.legado.app.utils.dpToPx
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.visible

/**
 * 书架适配器：支持列表 / 网格三列，书籍条目与书组条目混排；
 * 支持多选态（选中角标）与手动排序拖拽态。
 */
class ShelfAdapter(
    private val context: Context,
    private val callBack: CallBack,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val inflater: LayoutInflater = LayoutInflater.from(context)
    private val isGrid = AppConfig.bookshelfLayout >= 2
    private val showBookname = AppConfig.showBookname
    private val swipeMax = 76.dpToPx()
    private val swipeThreshold = 38.dpToPx()
    private var recyclerView: RecyclerView? = null

    var swipeExpandedUrl: String? = null
        private set

    var selectionMode: Boolean = false
        private set
    var sortMode: Boolean = false
        private set
    private val selectedUrls = HashSet<String>()
    private var sortItems: MutableList<Any>? = null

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
                        oldItem.top == newItem.top &&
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

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
        swipeExpandedUrl = null
    }

    fun submitList(items: List<Any>) {
        if (swipeExpandedUrl != null &&
            items.none { it is Book && it.bookUrl == swipeExpandedUrl }
        ) {
            swipeExpandedUrl = null
        }
        if (sortMode) {
            val current = sortItems
            if (current == null || current.size != items.size) {
                sortItems = items.toMutableList()
            } else {
                val byUrl = items.filterIsInstance<Book>().associateBy { it.bookUrl }
                sortItems = current.map { item ->
                    if (item is Book) byUrl[item.bookUrl] ?: item else item
                }.toMutableList()
            }
            differ.submitList(items)
            return
        }
        sortItems = null
        differ.submitList(items)
    }

    fun getItem(position: Int): Any? {
        return sortItems?.getOrNull(position) ?: differ.currentList.getOrNull(position)
    }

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

    // region 多选

    fun enterSelection(bookUrl: String) {
        collapseSwipe()
        selectionMode = true
        selectedUrls.clear()
        selectedUrls.add(bookUrl)
        notifyDataSetChanged()
    }

    fun exitSelection() {
        selectionMode = false
        selectedUrls.clear()
        notifyDataSetChanged()
    }

    fun toggleSelection(bookUrl: String) {
        if (!selectedUrls.remove(bookUrl)) {
            selectedUrls.add(bookUrl)
        }
        val index = indexOfBook(bookUrl)
        if (index >= 0) {
            notifyItemChanged(index)
        }
    }

    fun selectAll(books: List<Book>, select: Boolean) {
        if (select) {
            books.forEach { selectedUrls.add(it.bookUrl) }
        } else {
            selectedUrls.clear()
        }
        notifyDataSetChanged()
    }

    fun revertSelection(books: List<Book>) {
        books.forEach {
            if (!selectedUrls.remove(it.bookUrl)) {
                selectedUrls.add(it.bookUrl)
            }
        }
        notifyDataSetChanged()
    }

    fun getSelectedUrls(): Set<String> = selectedUrls

    fun pruneSelection(books: List<Book>) {
        if (!selectionMode) return
        val urls = books.mapTo(HashSet()) { it.bookUrl }
        if (selectedUrls.removeAll { it !in urls }) {
            notifyDataSetChanged()
        }
    }

    private fun indexOfBook(bookUrl: String): Int {
        for (i in 0 until itemCount) {
            val item = getItem(i)
            if (item is Book && item.bookUrl == bookUrl) return i
        }
        return -1
    }

    // endregion

    // region 左滑删除

    fun dragSwipe(bookUrl: String, delta: Int) {
        if (swipeExpandedUrl != null && swipeExpandedUrl != bookUrl) {
            collapseSwipe()
        }
        val holder = findListHolder(bookUrl) ?: return
        val base = if (swipeExpandedUrl == bookUrl) swipeMax else 0
        val content = holder.binding.cvContent
        content.animate().cancel()
        content.translationX = -(base + delta).coerceIn(0, swipeMax).toFloat()
    }

    fun finishSwipe(bookUrl: String, delta: Int, canceled: Boolean) {
        val wasExpanded = swipeExpandedUrl == bookUrl
        val base = if (wasExpanded) swipeMax else 0
        val offset = (base + delta).coerceIn(0, swipeMax)
        // 手势被取消（ACTION_CANCEL）时回到拖动前状态：原展开则保持展开，否则收起
        val expand = if (canceled) wasExpanded else offset >= swipeThreshold
        swipeExpandedUrl = if (expand) bookUrl else null
        findListHolder(bookUrl)?.let {
            animateSwipe(it.binding.cvContent, if (expand) -swipeMax.toFloat() else 0f)
        }
    }

    fun collapseSwipe() {
        val url = swipeExpandedUrl ?: return
        swipeExpandedUrl = null
        findListHolder(url)?.let { animateSwipe(it.binding.cvContent, 0f) }
    }

    private fun findListHolder(bookUrl: String): ListBookViewHolder? {
        val position = indexOfBook(bookUrl)
        if (position < 0) return null
        return recyclerView?.findViewHolderForAdapterPosition(position) as? ListBookViewHolder
    }

    private fun animateSwipe(view: View, target: Float) {
        view.animate()
            .translationX(target)
            .setDuration(SWIPE_ANIM_MS)
            .setInterpolator(PathInterpolator(0.2f, 0.8f, 0.2f, 1f))
            .start()
    }

    // endregion

    // region 手动排序拖拽

    fun beginSortMode() {
        collapseSwipe()
        sortMode = true
        sortItems = differ.currentList.toMutableList()
        notifyDataSetChanged()
    }

    fun endSortMode() {
        sortMode = false
        notifyDataSetChanged()
    }

    fun moveItem(from: Int, to: Int): Boolean {
        val list = sortItems ?: return false
        if (from !in list.indices || to !in list.indices) return false
        if (list[from] !is Book || list[to] !is Book) return false
        val item = list.removeAt(from)
        list.add(to, item)
        notifyItemMoved(from, to)
        return true
    }

    fun getSortBooks(): List<Book> {
        return sortItems?.filterIsInstance<Book>().orEmpty()
    }

    // endregion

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

    private fun isSelected(bookUrl: String): Boolean {
        return selectionMode && bookUrl in selectedUrls
    }

    inner class CollectionListViewHolder(val binding: ItemBookshelfListCollectionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        init {
            Preference.applyCardBackground(binding.root.context, binding.root)
        }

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
                if (!selectionMode && !sortMode) {
                    callBack.onCollectionClick(item.collection)
                }
            }
            root.setOnLongClickListener {
                if (selectionMode || sortMode) {
                    false
                } else {
                    callBack.onCollectionLongClick(item.collection)
                    true
                }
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
                if (!selectionMode && !sortMode) {
                    callBack.onCollectionClick(item.collection)
                }
            }
            root.setOnLongClickListener {
                if (selectionMode || sortMode) {
                    false
                } else {
                    callBack.onCollectionLongClick(item.collection)
                    true
                }
            }
        }
    }

    inner class ListBookViewHolder(val binding: ItemBookshelfListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        init {
            Preference.applyCardBackground(binding.root.context, binding.cvContent)
            binding.llSwipeDelete.clipToOutline = true
        }

        fun onBind(item: Book) = binding.run {
            tvName.text = item.name
            tvAuthor.text = item.author
            tvRead.text = item.durChapterTitle
            tvLast.text = item.latestChapterTitle
            ivCover.load(item, false)
            if (item.top) ivTop.visible() else ivTop.gone()
            if (isSelected(item.bookUrl)) ivSelected.visible() else ivSelected.gone()
            flHasNew.visible()
            ivAuthor.visible()
            ivLast.visible()
            ivRead.visible()
            cvContent.animate().cancel()
            cvContent.translationX =
                if (item.bookUrl == swipeExpandedUrl) -swipeMax.toFloat() else 0f
            llSwipeDelete.setOnClickListener { callBack.onBookSwipeDelete(item) }
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.cvContent.setOnClickListener {
                if (sortMode) return@setOnClickListener
                // 有展开的左滑删除时，点任意书都先复位，不触发打开
                if (swipeExpandedUrl != null) {
                    collapseSwipe()
                    return@setOnClickListener
                }
                callBack.onBookClick(item)
            }
            binding.cvContent.setOnLongClickListener {
                if (sortMode) return@setOnLongClickListener false
                collapseSwipe()
                binding.cvContent.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                callBack.onBookLongClick(item)
                true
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
            if (item.top) ivTop.visible() else ivTop.gone()
            if (isSelected(item.bookUrl)) ivSelected.visible() else ivSelected.gone()
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.root.setOnClickListener {
                if (!sortMode) callBack.onBookClick(item)
            }
            binding.root.setOnLongClickListener {
                if (sortMode) return@setOnLongClickListener false
                binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                callBack.onBookLongClick(item)
                true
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
            if (item.top) ivTop.visible() else ivTop.gone()
            if (isSelected(item.bookUrl)) ivSelected.visible() else ivSelected.gone()
            upRefresh(this, item)
        }

        fun registerListener(item: Book) {
            binding.root.setOnClickListener {
                if (!sortMode) callBack.onBookClick(item)
            }
            binding.root.setOnLongClickListener {
                if (sortMode) return@setOnLongClickListener false
                binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                callBack.onBookLongClick(item)
                true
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
        fun onBookSwipeDelete(book: Book)
        fun onCollectionClick(collection: BookCollection)
        fun onCollectionLongClick(collection: BookCollection)
        fun isUpdate(bookUrl: String): Boolean
    }

    private companion object {
        const val TYPE_BOOK = 0
        const val TYPE_COLLECTION = 1
        const val SWIPE_ANIM_MS = 180L
    }
}
