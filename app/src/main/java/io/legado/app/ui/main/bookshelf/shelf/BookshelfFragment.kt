package io.legado.app.ui.main.bookshelf.shelf

import android.graphics.Rect
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.BookCollectionBook
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.FragmentBookshelf2Binding
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.cache.CacheActivity
import io.legado.app.ui.book.changesource.ChangeBookSourceDialog
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.book.manage.BookshelfManageActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.widget.SelectActionBar
import io.legado.app.ui.widget.TitleBar
import io.legado.app.ui.widget.dialog.BottomInputDialog
import io.legado.app.ui.widget.dialog.BottomListDialog
import io.legado.app.ui.widget.dialog.showBottomInput
import io.legado.app.ui.widget.dialog.showBottomList
import io.legado.app.utils.MenuExtensions
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.flowWithLifecycleAndDatabaseChangeFirst
import io.legado.app.utils.getCompatDrawable
import io.legado.app.utils.installMd3OverflowMenu
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.setTintMutate
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ACTION_RENAME_COLLECTION = "bookshelf_rename_collection"
private const val ACTION_ADD_TO_COLLECTION = "bookshelf_add_to_collection"
private const val ACTION_REMOVE_FROM_COLLECTION = "bookshelf_remove_from_collection"
private const val ACTION_CREATE_COLLECTION = "bookshelf_create_collection"
private const val ACTION_COLLECTION_ACTIONS = "bookshelf_collection_actions"
private const val ARG_COLLECTION_ID = "collectionId"
private const val ARG_COLLECTION_NAME = "collectionName"
private const val ARG_BOOK_URLS = "bookUrls"
private const val ARG_COLLECTION_IDS = "collectionIds"

/**
 * 书架（统一视图）：
 * - 排列方式仅列表与网格三列；
 * - 根层先显示未入组书籍，末尾显示书组条目（占一行/一格，封面堆叠 + 组名 + 数量，列表模式右侧横排成员封面）；
 * - 点击书籍进入阅读，长按弹出操作面板（置顶/取消置顶、加入书组、移出书组、换源、缓存、拖拽排序、多选、书架管理、删除、书籍信息）；
 * - 多选态底部操作栏支持置顶/取消置顶、加入书组、移出书组、删除；列表模式支持左滑删除；
 * - 手动排序（根层）支持拖拽调整顺序；
 * - 点击书组进入组内独立视图，顶栏可重命名 / 解散，长按书组条目可重命名 / 解散。
 */
class BookshelfFragment() : BaseBookshelfFragment(R.layout.fragment_bookshelf2),
    SearchView.OnQueryTextListener,
    ShelfAdapter.CallBack,
    BookshelfBookActionSheet.CallBack,
    ChangeBookSourceDialog.CallBack,
    SelectActionBar.CallBack {

    constructor(position: Int) : this() {
        val bundle = Bundle()
        bundle.putInt("position", position)
        arguments = bundle
    }

    private data class ShelfData(
        val rootItems: List<Any>,
        val allBooks: List<Book>,
        val collectionBooks: List<Book>?,
        val collections: List<BookCollection>,
        val links: List<BookCollectionBook>,
    )

    private val binding by viewBinding(FragmentBookshelf2Binding::bind)
    private val bookshelfLayout by lazy { AppConfig.bookshelfLayout }
    private val booksAdapter by lazy { ShelfAdapter(requireContext(), this) }
    private var currentCollectionId: Long? = null
    private var collections: List<BookCollection> = emptyList()
    private var collectionLinks: List<BookCollectionBook> = emptyList()
    private var displayedBooks: List<Book> = emptyList()
    private var booksFlowJob: Job? = null
    private var itemTouchHelper: ItemTouchHelper? = null
    private var selectionMode = false
    private var sortMode = false
    private var actionBook: Book? = null
    private var itemCount = 0
    private var totalRows = 0
    override val groupId: Long = BookGroup.IdAll
    override var books: List<Book> = emptyList()
    override var onlyUpdateRead = false
    private val bookshelfMargin by lazy { AppConfig.bookshelfMargin }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        setSupportToolbar(binding.titleBar.toolbar)
        bindShelfHeader(binding.shelfHeader)
        initRecyclerView()
        updateViewMode()
        initBooksData()
    }

    private fun initRecyclerView() {
        binding.rvBookshelf.setEdgeEffectColor(primaryColor)
        binding.fastScroller.attachRecyclerView(binding.rvBookshelf)
        upFastScrollerBar()
        binding.refreshLayout.setColorSchemeColors(accentColor)
        binding.refreshLayout.setOnRefreshListener {
            binding.refreshLayout.isRefreshing = false
            activityViewModel.upToc(books, onlyUpdateRead)
        }
        if (bookshelfLayout >= 2) {
            binding.rvBookshelf.layoutManager = GridLayoutManager(context, 3)
        } else {
            binding.rvBookshelf.layoutManager = LinearLayoutManager(context)
        }
        binding.rvBookshelf.adapter = booksAdapter
        binding.rvBookshelf.itemAnimator = null
        initSelectionBar()
        initItemTouchHelper()
        binding.rvBookshelf.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    booksAdapter.collapseSwipe()
                }
            }
        })
        binding.btnSortDone.setOnClickListener { exitSortMode() }
        binding.rvBookshelf.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                val position = parent.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) {
                    outRect.set(0, 0, 0, 0)
                    return
                }
                if (bookshelfLayout >= 2) {
                    val spanCount = 3
                    val rowIndex = position / spanCount
                    when (rowIndex) {
                        0 -> {
                            outRect.set(
                                bookshelfMargin,
                                bookshelfMargin + 24,
                                bookshelfMargin,
                                bookshelfMargin
                            )
                        }

                        totalRows - 1 -> {
                            outRect.set(
                                bookshelfMargin,
                                bookshelfMargin,
                                bookshelfMargin,
                                bookshelfMargin + 24
                            )
                        }

                        else -> {
                            outRect.set(
                                bookshelfMargin,
                                bookshelfMargin,
                                bookshelfMargin,
                                bookshelfMargin
                            )
                        }
                    }
                } else {
                    when (position) {
                        0 -> {
                            outRect.set(0, bookshelfMargin + 24, 0, bookshelfMargin)
                        }

                        itemCount - 1 -> {
                            outRect.set(0, bookshelfMargin, 0, bookshelfMargin + 24)
                        }

                        else -> {
                            outRect.set(0, bookshelfMargin, 0, bookshelfMargin)
                        }
                    }
                }
            }
        })
    }

    private fun initSelectionBar() {
        binding.selectActionBar.setMainActionText(R.string.add_to_collection)
        binding.selectActionBar.inflateMenu(R.menu.bookshelf_shelf_sel)
        binding.selectActionBar.setOnMenuItemClickListener { item ->
            handleSelectionMenu(item)
            true
        }
        binding.selectActionBar.setCallBack(this)
    }

    private var swipeStartBook: Book? = null

    private fun initItemTouchHelper() {
        val callback = object : ItemTouchHelper.SimpleCallback(0, 0) {
            override fun isLongPressDragEnabled(): Boolean = sortMode

            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                val position = viewHolder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return 0
                val item = booksAdapter.getItem(position)
                if (sortMode) {
                    return if (item is Book) {
                        makeMovementFlags(
                            ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                                ItemTouchHelper.START or ItemTouchHelper.END,
                            0
                        )
                    } else {
                        0
                    }
                }
                return 0
            }

            override fun canDropOver(
                recyclerView: RecyclerView,
                current: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val position = target.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return false
                return booksAdapter.getItem(position) is Book
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                if (!sortMode) return false
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                return booksAdapter.moveItem(from, to)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // 左滑删除由 RecyclerViewAtPager2 的横向滑动回调处理，这里不产生 swipe 方向
            }
        }
        itemTouchHelper = ItemTouchHelper(callback).also {
            it.attachToRecyclerView(binding.rvBookshelf)
        }
        // 列表左滑删除走 RecyclerViewAtPager2 的横向滑动回调：
        // 它在横向位移超阈值时先问 canHandleHorizontalSwipe，未接管才放行给 ViewPager 切页
        binding.rvBookshelf.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    val child = rv.findChildViewUnder(e.x, e.y)
                    val position = child?.let { rv.getChildAdapterPosition(it) }
                        ?: RecyclerView.NO_POSITION
                    swipeStartBook = if (position != RecyclerView.NO_POSITION) {
                        booksAdapter.getItem(position) as? Book
                    } else {
                        null
                    }
                    // 点空白处：收起已展开的左滑删除
                    if (booksAdapter.swipeExpandedUrl != null && child == null) {
                        booksAdapter.collapseSwipe()
                    }
                }
                return false
            }
        })
        binding.rvBookshelf.canHandleHorizontalSwipe = { direction ->
            canSwipeDelete() && swipeStartBook != null &&
                (direction == 1 || booksAdapter.swipeExpandedUrl != null)
        }
        binding.rvBookshelf.onHorizontalSwipeMove = { offset ->
            if (canSwipeDelete()) {
                swipeStartBook?.let { booksAdapter.dragSwipe(it.bookUrl, offset) }
            }
        }
        binding.rvBookshelf.onHorizontalSwipeEnd = { offset, canceled ->
            val book = swipeStartBook
            swipeStartBook = null
            if (book != null) {
                if (canSwipeDelete()) {
                    booksAdapter.finishSwipe(book.bookUrl, offset, canceled)
                } else {
                    booksAdapter.collapseSwipe()
                }
            }
        }
    }

    private fun canSwipeDelete(): Boolean {
        return !sortMode && !selectionMode && bookshelfLayout < 2
    }

    private fun upFastScrollerBar() {
        val show = AppConfig.showBookshelfFastScroller
        binding.fastScroller.isEnabled = show
        binding.rvBookshelf.scrollBarSize = if (show) {
            0
        } else {
            ViewConfiguration.get(requireContext()).scaledScrollBarSize
        }
    }

    override fun upGroup(data: List<BookGroup>) = Unit

    override fun upSort() {
        initBooksData()
    }

    private fun initBooksData() {
        booksFlowJob?.cancel()
        val targetCollectionId = currentCollectionId
        booksFlowJob = viewLifecycleOwner.lifecycleScope.launch {
            val sort = AppConfig.bookshelfSort
            val dataFlow = combine(
                appDb.bookDao.flowByGroup(BookGroup.IdAll),
                appDb.bookCollectionDao.flowAll(),
                appDb.bookCollectionDao.flowAllLinks(),
            ) { shelfBooks, collectionList, links ->
                ShelfData(
                    rootItems = if (targetCollectionId == null) {
                        buildShelfRootItems(collectionList, shelfBooks, links, sort)
                    } else {
                        emptyList()
                    },
                    allBooks = shelfBooks,
                    collectionBooks = targetCollectionId?.let {
                        buildCollectionBooks(it, shelfBooks, links, sort)
                    },
                    collections = collectionList,
                    links = links,
                )
            }.flowWithLifecycleAndDatabaseChangeFirst(
                viewLifecycleOwner.lifecycle,
                Lifecycle.State.RESUMED,
                AppDatabase.BOOK_TABLE_NAME,
                AppDatabase.BOOK_COLLECTION_TABLE_NAME,
                AppDatabase.BOOK_COLLECTION_BOOK_TABLE_NAME,
            )
            dataFlow.catch {
                AppLog.put("书架更新出错", it)
            }.conflate().flowOn(Dispatchers.Default).collect { data ->
                if (currentCollectionId != targetCollectionId) return@collect
                if (targetCollectionId != null && data.collections.none { it.id == targetCollectionId }) {
                    currentCollectionId = null
                    updateViewMode()
                    initBooksData()
                    return@collect
                }
                collections = data.collections
                collectionLinks = data.links
                val items = if (targetCollectionId == null) {
                    data.rootItems
                } else {
                    data.collectionBooks.orEmpty()
                }
                books = if (targetCollectionId == null) {
                    data.allBooks
                } else {
                    data.collectionBooks.orEmpty()
                }
                displayedBooks = items.filterIsInstance<Book>()
                itemCount = items.size
                val spanCount = 3
                totalRows = if (itemCount % spanCount == 0) {
                    itemCount / spanCount
                } else {
                    itemCount / spanCount + 1
                }
                updateTitle()
                booksAdapter.submitList(items)
                if (selectionMode) {
                    booksAdapter.pruneSelection(displayedBooks)
                    if (displayedBooks.isEmpty()) {
                        exitSelectionMode()
                    } else {
                        updateSelectionUi()
                    }
                }
                binding.tvEmptyMsg.isGone = items.isNotEmpty()
                binding.refreshLayout.isEnabled = items.isNotEmpty()
            }
        }
    }

    private fun updateViewMode() {
        updateTitle()
        updateNavigationIcon()
        refreshToolbarMenu()
    }

    private fun updateTitle() {
        val collectionId = currentCollectionId
        binding.titleBar.title = if (collectionId == null) {
            getString(R.string.bookshelf)
        } else {
            collections.firstOrNull { it.id == collectionId }?.name
                ?: getString(R.string.bookshelf)
        }
    }

    private fun updateNavigationIcon() {
        binding.titleBar.toolbar.apply {
            navigationIcon = if (selectionMode || sortMode || currentCollectionId != null) {
                getCompatDrawable(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            } else {
                null
            }
            navigationContentDescription = getString(R.string.back)
            navigationIcon?.setTintMutate(
                MenuExtensions.getMenuColor(
                    requireContext(),
                    transparentBar = binding.titleBar.usesTransparentForeground,
                )
            )
            setNavigationOnClickListener {
                when {
                    selectionMode -> exitSelectionMode()
                    sortMode -> exitSortMode()
                    else -> back()
                }
            }
        }
    }

    private fun refreshToolbarMenu() {
        val toolbar = supportToolbar ?: return
        toolbar.menu.clear()
        if (selectionMode || sortMode) return
        onCompatCreateOptionsMenu(toolbar.menu)
        val titleBar = toolbar.parent as? TitleBar
        toolbar.menu.applyTint(
            requireContext(),
            transparentBar = titleBar?.usesTransparentForeground == true
        )
        toolbar.installMd3OverflowMenu()
    }

    override fun onCompatCreateOptionsMenu(menu: Menu) {
        if (currentCollectionId != null) {
            menuInflater.inflate(R.menu.bookshelf_collection, menu)
        } else {
            menuInflater.inflate(R.menu.main_bookshelf, menu)
        }
    }

    override fun onCompatOptionsItemSelected(item: MenuItem) {
        when (item.itemId) {
            R.id.menu_collection_manage -> {
                openBookshelfManage()
                return
            }

            R.id.menu_collection_rename -> {
                currentCollection()?.let { showRenameCollectionDialog(it.id, it.name) }
                return
            }

            R.id.menu_collection_dissolve -> {
                currentCollection()?.let { dissolveCollection(it.id) }
                return
            }
        }
        super.onCompatOptionsItemSelected(item)
    }

    private fun currentCollection(): BookCollection? {
        val collectionId = currentCollectionId ?: return null
        return collections.firstOrNull { it.id == collectionId }
    }

    private fun showRenameCollectionDialog(collectionId: Long, name: String) {
        val payload = Bundle().apply { putLong(ARG_COLLECTION_ID, collectionId) }
        showBottomInput(
            action = ACTION_RENAME_COLLECTION,
            title = getString(R.string.collection_rename),
            hint = getString(R.string.collection_name),
            initialText = name,
            allowEmpty = false,
            emptyErrorRes = R.string.collection_name_empty,
            payload = payload,
        )
    }

    private fun dissolveCollection(collectionId: Long) {
        alert(
            titleResource = R.string.collection_dissolve,
            messageResource = R.string.collection_dissolve_confirm,
        ) {
            okButton {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        appDb.bookCollectionDao.deleteCollection(collectionId)
                    }
                    if (currentCollectionId == collectionId) {
                        currentCollectionId = null
                        updateViewMode()
                        initBooksData()
                    }
                }
            }
            noButton()
        }
    }

    fun back(): Boolean {
        if (booksAdapter.swipeExpandedUrl != null) {
            booksAdapter.collapseSwipe()
            return true
        }
        if (selectionMode) {
            exitSelectionMode()
            return true
        }
        if (sortMode) {
            exitSortMode()
            return true
        }
        if (currentCollectionId != null) {
            currentCollectionId = null
            updateViewMode()
            initBooksData()
            binding.rvBookshelf.scrollToPosition(0)
            return true
        }
        return false
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        SearchActivity.start(requireContext(), query)
        return false
    }

    override fun onQueryTextChange(newText: String?): Boolean {
        return false
    }

    override fun gotoTop() {
        if (AppConfig.isEInkMode) {
            binding.rvBookshelf.scrollToPosition(0)
        } else {
            binding.rvBookshelf.smoothScrollToPosition(0)
        }
    }

    override fun onBookClick(book: Book) {
        if (selectionMode) {
            booksAdapter.toggleSelection(book.bookUrl)
            updateSelectionUi()
            return
        }
        startActivityForBook(book)
    }

    override fun onBookSwipeDelete(book: Book) {
        booksAdapter.collapseSwipe()
        // 左滑删除只移出书架，本地书保留原文件（不按 deleteBookOriginal 删原文件）
        viewModel.deleteBooks(listOf(book), deleteOriginal = false)
        toastOnUi(R.string.delete_success)
    }

    override fun onBookLongClick(book: Book) {
        if (selectionMode) {
            booksAdapter.toggleSelection(book.bookUrl)
            updateSelectionUi()
            return
        }
        if (sortMode) return
        showDialogFragment<BookshelfBookActionSheet> {
            putString(BookshelfBookActionSheet.ARG_BOOK_URL, book.bookUrl)
            putString(BookshelfBookActionSheet.ARG_BOOK_NAME, book.name)
            putBoolean(BookshelfBookActionSheet.ARG_BOOK_TOP, book.top)
            putBoolean(BookshelfBookActionSheet.ARG_BOOK_AUDIO, book.isAudio)
            putBoolean(
                BookshelfBookActionSheet.ARG_CAN_SORT,
                AppConfig.bookshelfSort == 3 && currentCollectionId == null
            )
        }
    }

    override fun onBookAction(action: BookshelfBookActionSheet.Action, bookUrl: String) {
        val book = findShelfBook(bookUrl) ?: return
        when (action) {
            BookshelfBookActionSheet.Action.TOGGLE_TOP -> viewModel.toggleTop(book)
            BookshelfBookActionSheet.Action.ADD_TO_COLLECTION -> {
                showAddToCollectionPicker(listOf(book))
            }

            BookshelfBookActionSheet.Action.REMOVE_FROM_COLLECTION -> {
                showRemoveFromCollectionPicker(listOf(book))
            }

            BookshelfBookActionSheet.Action.CHANGE_SOURCE -> {
                actionBook = book
                showDialogFragment(ChangeBookSourceDialog(book.name, book.author))
            }

            BookshelfBookActionSheet.Action.CACHE -> {
                startActivity<CacheActivity> {
                    putExtra("bookUrl", book.bookUrl)
                }
            }

            BookshelfBookActionSheet.Action.SORT -> enterSortMode()
            BookshelfBookActionSheet.Action.MULTI_SELECT -> enterSelectionMode(book.bookUrl)
            BookshelfBookActionSheet.Action.MANAGE -> openBookshelfManage()
            BookshelfBookActionSheet.Action.DELETE -> showDeleteConfirm(listOf(book))
            BookshelfBookActionSheet.Action.BOOK_INFO -> openBookInfo(book)
        }
    }

    private fun openBookInfo(book: Book) {
        startActivity<BookInfoActivity> {
            putExtra("name", book.name)
            putExtra("author", book.author)
        }
    }

    private fun openBookshelfManage() {
        startActivity<BookshelfManageActivity> {
            putExtra("groupId", BookGroup.IdAll)
            putExtra("collectionId", currentCollectionId ?: -1L)
        }
    }

    private fun showAddToCollectionPicker(targets: List<Book>) {
        if (targets.isEmpty()) return
        val urls = targets.map { it.bookUrl }
        val candidates = collections.filter { collection ->
            val joined = collectionLinks
                .filter { it.collectionId == collection.id }
                .mapTo(HashSet()) { it.bookUrl }
            urls.any { it !in joined }
        }
        val options = candidates.map { it.name } + getString(R.string.create_collection)
        val payload = Bundle().apply {
            putStringArrayList(ARG_BOOK_URLS, ArrayList(urls))
            putLongArray(ARG_COLLECTION_IDS, candidates.map { it.id }.toLongArray())
        }
        showBottomList(ACTION_ADD_TO_COLLECTION, getString(R.string.add_to_collection), options, payload)
    }

    private fun showRemoveFromCollectionPicker(targets: List<Book>) {
        if (targets.isEmpty()) return
        if (collections.isEmpty()) {
            toastOnUi(R.string.collection_empty_list)
            return
        }
        val urls = targets.map { it.bookUrl }
        val urlSet = urls.toHashSet()
        val candidates = collections.filter { collection ->
            collectionLinks.any { it.collectionId == collection.id && it.bookUrl in urlSet }
        }
        if (candidates.isEmpty()) {
            toastOnUi(R.string.collection_not_in_any)
            return
        }
        val payload = Bundle().apply {
            putStringArrayList(ARG_BOOK_URLS, ArrayList(urls))
            putLongArray(ARG_COLLECTION_IDS, candidates.map { it.id }.toLongArray())
        }
        showBottomList(
            ACTION_REMOVE_FROM_COLLECTION,
            getString(R.string.remove_from_collection),
            candidates.map { it.name },
            payload
        )
    }

    private fun showDeleteConfirm(targets: List<Book>) {
        if (targets.isEmpty()) return
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            var checkBox: CheckBox? = null
            if (targets.any { it.isLocal }) {
                checkBox = CheckBox(requireContext()).apply {
                    setText(R.string.delete_book_file)
                    isChecked = LocalConfig.deleteBookOriginal
                }
                val view = LinearLayout(requireContext()).apply {
                    setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                    addView(checkBox)
                }
                customView { view }
            }
            okButton {
                if (checkBox != null) {
                    LocalConfig.deleteBookOriginal = checkBox.isChecked
                }
                viewModel.deleteBooks(targets, LocalConfig.deleteBookOriginal)
                exitSelectionMode()
            }
            noButton()
        }
    }

    private fun showCreateCollectionDialog(bookUrls: List<String>) {
        val payload = Bundle().apply {
            putStringArrayList(ARG_BOOK_URLS, ArrayList(bookUrls))
        }
        showBottomInput(
            action = ACTION_CREATE_COLLECTION,
            title = getString(R.string.create_collection),
            hint = getString(R.string.collection_name),
            allowEmpty = false,
            emptyErrorRes = R.string.collection_name_empty,
            payload = payload,
        )
    }

    private fun showCollectionActionsDialog(collectionId: Long, name: String) {
        val options = arrayListOf(
            getString(R.string.collection_rename),
            getString(R.string.collection_dissolve),
        )
        val payload = Bundle().apply {
            putLong(ARG_COLLECTION_ID, collectionId)
            putString(ARG_COLLECTION_NAME, name)
        }
        showBottomList(ACTION_COLLECTION_ACTIONS, name, options, payload)
    }

    override fun onBottomDialogResult(action: String, payload: Bundle, result: Bundle) {
        when (action) {
            ACTION_RENAME_COLLECTION -> {
                val collectionId = payload.getLong(ARG_COLLECTION_ID)
                val name = result.getString(BottomInputDialog.ARG_RESULT_TEXT).orEmpty()
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        appDb.bookCollectionDao.rename(collectionId, name)
                    }
                }
            }

            ACTION_ADD_TO_COLLECTION -> {
                val urls = payload.getStringArrayList(ARG_BOOK_URLS).orEmpty()
                val ids = payload.getLongArray(ARG_COLLECTION_IDS) ?: longArrayOf()
                val index = result.getInt(BottomListDialog.ARG_INDEX)
                if (index == ids.size) {
                    showCreateCollectionDialog(urls)
                } else {
                    val collectionId = ids.getOrNull(index) ?: return
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            appDb.bookCollectionDao.addBooks(collectionId, urls)
                        }
                        toastOnUi(R.string.success)
                        exitSelectionMode()
                    }
                }
            }

            ACTION_REMOVE_FROM_COLLECTION -> {
                val urls = payload.getStringArrayList(ARG_BOOK_URLS).orEmpty()
                val ids = payload.getLongArray(ARG_COLLECTION_IDS) ?: longArrayOf()
                val index = result.getInt(BottomListDialog.ARG_INDEX)
                val collectionId = ids.getOrNull(index) ?: return
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        appDb.bookCollectionDao.removeBooks(collectionId, urls)
                    }
                    toastOnUi(R.string.success)
                    exitSelectionMode()
                }
            }

            ACTION_CREATE_COLLECTION -> {
                val urls = payload.getStringArrayList(ARG_BOOK_URLS).orEmpty()
                val name = result.getString(BottomInputDialog.ARG_RESULT_TEXT).orEmpty()
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val collectionId = appDb.bookCollectionDao.insert(
                            BookCollection(
                                name = name,
                                order = appDb.bookCollectionDao.maxOrder() + 1,
                            )
                        )
                        appDb.bookCollectionDao.addBooks(collectionId, urls)
                    }
                    toastOnUi(R.string.success)
                    exitSelectionMode()
                }
            }

            ACTION_COLLECTION_ACTIONS -> {
                val collectionId = payload.getLong(ARG_COLLECTION_ID)
                val name = payload.getString(ARG_COLLECTION_NAME).orEmpty()
                when (result.getInt(BottomListDialog.ARG_INDEX)) {
                    0 -> showRenameCollectionDialog(collectionId, name)
                    1 -> dissolveCollection(collectionId)
                }
            }

            else -> super.onBottomDialogResult(action, payload, result)
        }
    }

    private fun findShelfBook(bookUrl: String): Book? {
        return books.firstOrNull { it.bookUrl == bookUrl }
            ?: displayedBooks.firstOrNull { it.bookUrl == bookUrl }
    }

    override fun onCollectionClick(collection: BookCollection) {
        if (selectionMode || sortMode) return
        if (booksAdapter.swipeExpandedUrl != null) {
            booksAdapter.collapseSwipe()
            return
        }
        booksAdapter.collapseSwipe()
        currentCollectionId = collection.id
        updateViewMode()
        initBooksData()
        binding.rvBookshelf.scrollToPosition(0)
    }

    override fun onCollectionLongClick(collection: BookCollection) {
        if (selectionMode || sortMode) return
        booksAdapter.collapseSwipe()
        showCollectionActionsDialog(collection.id, collection.name)
    }

    // region 换源

    override val oldBook: Book?
        get() = actionBook

    override fun changeTo(
        source: BookSource,
        book: Book,
        toc: List<BookChapter>,
        onSuccess: () -> Unit,
    ) {
        val old = actionBook
        if (old == null) {
            onSuccess()
            return
        }
        viewModel.changeTo(old, source, book, toc) {
            actionBook = book
            onSuccess()
        }
    }

    // endregion

    // region 多选

    private fun enterSelectionMode(bookUrl: String) {
        if (selectionMode || sortMode) return
        selectionMode = true
        booksAdapter.enterSelection(bookUrl)
        updateSelectionUi()
        updateNavigationIcon()
        refreshToolbarMenu()
    }

    private fun exitSelectionMode() {
        if (!selectionMode) return
        selectionMode = false
        booksAdapter.exitSelection()
        binding.selectActionBar.isVisible = false
        updateNavigationIcon()
        refreshToolbarMenu()
    }

    private fun updateSelectionUi() {
        if (!selectionMode) {
            binding.selectActionBar.isVisible = false
            return
        }
        binding.selectActionBar.isVisible = true
        binding.selectActionBar.upCountView(
            booksAdapter.getSelectedUrls().size,
            displayedBooks.size
        )
    }

    private fun selectedBooks(): List<Book> {
        val urls = booksAdapter.getSelectedUrls()
        return displayedBooks.filter { it.bookUrl in urls }
    }

    private fun handleSelectionMenu(item: MenuItem?) {
        when (item?.itemId) {
            R.id.menu_shelf_top -> applyTopToSelection(true)
            R.id.menu_shelf_untop -> applyTopToSelection(false)
            R.id.menu_shelf_remove_collection -> {
                showRemoveFromCollectionPicker(selectedBooks())
            }

            R.id.menu_del_selection -> showDeleteConfirm(selectedBooks())
        }
    }

    private fun applyTopToSelection(top: Boolean) {
        val targets = selectedBooks()
        if (targets.isEmpty()) return
        viewModel.setTop(targets, top)
        exitSelectionMode()
    }

    override fun selectAll(selectAll: Boolean) {
        booksAdapter.selectAll(displayedBooks, selectAll)
        updateSelectionUi()
    }

    override fun revertSelection() {
        booksAdapter.revertSelection(displayedBooks)
        updateSelectionUi()
    }

    override fun onClickSelectBarMainAction() {
        val targets = selectedBooks()
        if (targets.isNotEmpty()) {
            showAddToCollectionPicker(targets)
        }
    }

    // endregion

    // region 拖拽排序

    private fun enterSortMode() {
        if (sortMode || selectionMode) return
        if (AppConfig.bookshelfSort != 3 || currentCollectionId != null) return
        sortMode = true
        booksAdapter.beginSortMode()
        binding.sortBar.isVisible = true
        updateNavigationIcon()
        refreshToolbarMenu()
    }

    private fun exitSortMode() {
        if (!sortMode) return
        persistSortOrder()
        sortMode = false
        booksAdapter.endSortMode()
        binding.sortBar.isVisible = false
        updateNavigationIcon()
        refreshToolbarMenu()
    }

    private fun persistSortOrder() {
        val ordered = booksAdapter.getSortBooks()
        if (ordered.isEmpty()) return
        val updates = ordered.mapIndexed { index, book ->
            book.copy(order = index + 1)
        }
        viewModel.updateOrder(updates)
    }

    // endregion

    override fun isUpdate(bookUrl: String): Boolean {
        return activityViewModel.isUpdate(bookUrl)
    }

    override fun observeLiveBus() {
        super.observeLiveBus()
        observeEvent<String>(EventBus.UP_BOOKSHELF) {
            booksAdapter.notification(it)
        }
        observeEvent<String>(EventBus.BOOKSHELF_REFRESH) {
            initBooksData()
            booksAdapter.notifyAllChanged()
            upFastScrollerBar()
        }
    }

    override fun onPause() {
        super.onPause()
        booksAdapter.collapseSwipe()
    }

    override fun onDestroyView() {
        itemTouchHelper?.attachToRecyclerView(null)
        itemTouchHelper = null
        binding.fastScroller.detachRecyclerView()
        super.onDestroyView()
    }
}
