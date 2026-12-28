package io.legado.app.ui.main.bookshelf.shelf

import android.graphics.Rect
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewConfiguration
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.FragmentBookshelf2Binding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.main.bookshelf.BaseBookshelfFragment
import io.legado.app.ui.widget.TitleBar
import io.legado.app.utils.MenuExtensions
import io.legado.app.utils.applyTint
import io.legado.app.utils.flowWithLifecycleAndDatabaseChangeFirst
import io.legado.app.utils.getCompatDrawable
import io.legado.app.utils.installMd3OverflowMenu
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.setTintMutate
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

/**
 * 书架（统一视图）：
 * - 排列方式仅列表与网格三列；
 * - 根层先显示未入组书籍，末尾显示书组条目（占一行/一格，封面堆叠 + 组名 + 数量，列表模式右侧横排成员封面）；
 * - 点击书组进入组内独立视图，顶栏可重命名 / 解散；
 * - 书籍加入/移出书组在书架管理页操作。
 */
class BookshelfFragment() : BaseBookshelfFragment(R.layout.fragment_bookshelf2),
    SearchView.OnQueryTextListener,
    ShelfAdapter.CallBack {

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
    )

    private val binding by viewBinding(FragmentBookshelf2Binding::bind)
    private val bookshelfLayout by lazy { AppConfig.bookshelfLayout }
    private val booksAdapter by lazy { ShelfAdapter(requireContext(), this) }
    private var currentCollectionId: Long? = null
    private var collections: List<BookCollection> = emptyList()
    private var booksFlowJob: Job? = null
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
                itemCount = items.size
                val spanCount = 3
                totalRows = if (itemCount % spanCount == 0) {
                    itemCount / spanCount
                } else {
                    itemCount / spanCount + 1
                }
                updateTitle()
                booksAdapter.submitList(items)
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
            navigationIcon = if (currentCollectionId == null) {
                null
            } else {
                getCompatDrawable(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            }
            navigationContentDescription = getString(R.string.back)
            navigationIcon?.setTintMutate(
                MenuExtensions.getMenuColor(
                    requireContext(),
                    transparentBar = binding.titleBar.usesTransparentForeground,
                )
            )
            setNavigationOnClickListener {
                back()
            }
        }
    }

    private fun refreshToolbarMenu() {
        val toolbar = supportToolbar ?: return
        toolbar.menu.clear()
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
            R.id.menu_collection_rename -> {
                renameCollection()
                return
            }

            R.id.menu_collection_dissolve -> {
                dissolveCollection()
                return
            }
        }
        super.onCompatOptionsItemSelected(item)
    }

    private fun renameCollection() {
        val collectionId = currentCollectionId ?: return
        val current = collections.firstOrNull { it.id == collectionId } ?: return
        alert(titleResource = R.string.collection_rename) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = getString(R.string.collection_name)
                editView.setText(current.name)
                editView.setSelection(current.name.length)
            }
            customView { alertBinding.root }
            okButton {
                val name = alertBinding.editView.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    toastOnUi(R.string.collection_name_empty)
                    return@okButton
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        appDb.bookCollectionDao.rename(collectionId, name)
                    }
                }
            }
            cancelButton()
        }
    }

    private fun dissolveCollection() {
        val collectionId = currentCollectionId ?: return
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
        startActivityForBook(book)
    }

    override fun onBookLongClick(book: Book) {
        startActivity<BookInfoActivity> {
            putExtra("name", book.name)
            putExtra("author", book.author)
        }
    }

    override fun onCollectionClick(collection: BookCollection) {
        currentCollectionId = collection.id
        updateViewMode()
        initBooksData()
        binding.rvBookshelf.scrollToPosition(0)
    }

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

    override fun onDestroyView() {
        binding.fastScroller.detachRecyclerView()
        super.onDestroyView()
    }
}
