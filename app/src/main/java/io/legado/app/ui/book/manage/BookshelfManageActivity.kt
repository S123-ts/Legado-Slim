package io.legado.app.ui.book.manage

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.BookCollectionBook
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.ActivityArrangeBookBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.book.contains
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.AutoTask
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.main.filterBooksForTocUpdate
import io.legado.app.ui.widget.SelectActionBar
import io.legado.app.ui.widget.dialog.BottomDialogHost
import io.legado.app.ui.widget.dialog.BottomInputDialog
import io.legado.app.ui.widget.dialog.BottomListDialog
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.ui.widget.dialog.restoreBottomDialogs
import io.legado.app.ui.widget.dialog.showBottomInput
import io.legado.app.ui.widget.dialog.showBottomList
import io.legado.app.ui.widget.recycler.DragSelectTouchHelper
import io.legado.app.ui.widget.recycler.ItemTouchCallback
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.applyTint
import io.legado.app.utils.cnCompare
import io.legado.app.utils.CronSchedule
import io.legado.app.utils.dpToPx
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.postEvent
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

private const val ACTION_ADD_TO_COLLECTION = "bookshelf_manage_add_to_collection"
private const val ACTION_REMOVE_FROM_COLLECTION = "bookshelf_manage_remove_from_collection"
private const val ACTION_CREATE_COLLECTION = "bookshelf_manage_create_collection"
private const val ARG_BOOK_URLS = "bookUrls"
private const val ARG_COLLECTION_IDS = "collectionIds"

/**
 * 书架管理
 */
class BookshelfManageActivity :
    VMBaseActivity<ActivityArrangeBookBinding, BookshelfManageViewModel>(),
    PopupMenu.OnMenuItemClickListener,
    SelectActionBar.CallBack,
    BookAdapter.CallBack,
    SourcePickerDialog.Callback,
    BottomDialogHost {

    override val binding by viewBinding(ActivityArrangeBookBinding::inflate)
    override val viewModel by viewModels<BookshelfManageViewModel>()
    private var collections: List<BookCollection> = emptyList()
    private var collectionLinks: List<BookCollectionBook> = emptyList()
    private val adapter by lazy { BookAdapter(this, this) }
    private val itemTouchCallback by lazy { ItemTouchCallback(adapter) }
    private var booksFlowJob: Job? = null
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }
    private var books: List<Book>? = null
    private val waitDialog by lazy { WaitDialog(this) }
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            alert(R.string.export_success) {
                if (uri.toString().isAbsUrl()) {
                    setMessage(DirectLinkUpload.getSummary())
                }
                val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                    editView.hint = getString(R.string.path)
                    editView.setText(uri.toString())
                }
                customView { alertBinding.root }
                okButton {
                    sendToClip(uri.toString())
                }
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        restoreBottomDialogs()
        viewModel.groupId = intent.getLongExtra("groupId", BookGroup.IdAll)
        viewModel.collectionId = intent.getLongExtra("collectionId", -1L)
        lifecycleScope.launch {
            viewModel.groupName = withContext(IO) {
                val collectionId = viewModel.collectionId
                if (collectionId > 0) {
                    appDb.bookCollectionDao.getById(collectionId)?.name
                } else {
                    null
                } ?: appDb.bookGroupDao.getByID(viewModel.groupId)?.groupName
                    ?: getString(R.string.all)
            }
            upTitle()
        }
        initSearchView()
        initRecyclerView()
        initOtherView()
        initCollectionData()
        upBookDataByGroupId()
    }

    override fun observeLiveBus() {
        viewModel.batchChangeSourceState.observe(this) {
            if (it) {
                waitDialog.setText(R.string.change_source_batch)
                waitDialog.show()
            } else {
                waitDialog.dismiss()
            }
        }
        viewModel.batchChangeSourceProcessLiveData.observe(this) {
            waitDialog.setText(it)
        }
        viewModel.batchPersistCoverState.observe(this) {
            if (it) {
                waitDialog.setText(R.string.persist_network_covers)
                waitDialog.show()
            } else {
                waitDialog.dismiss()
            }
        }
        viewModel.batchPersistCoverProcess.observe(this) {
            waitDialog.setText(it)
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.bookshelf_manage, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.menu_open_book_info_by_click_title)?.isChecked =
            AppConfig.openBookInfoByClickTitle
        return super.onPrepareOptionsMenu(menu)
    }

    override fun selectAll(selectAll: Boolean) {
        adapter.selectAll(selectAll)
    }

    override fun revertSelection() {
        adapter.revertSelection()
    }

    override fun onClickSelectBarMainAction() {
        showAddToCollectionPicker(adapter.selection)
    }

    private fun upTitle() {
        searchView.queryHint = getString(R.string.screen) + " • " + viewModel.groupName
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.isSubmitButtonEnabled = true
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                return false
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                upBookData()
                return false
            }

        })
    }

    private fun initRecyclerView() {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.addItemDecoration(VerticalDivider(this))
        binding.recyclerView.adapter = adapter
        itemTouchCallback.isCanDrag =
            AppConfig.bookshelfSort == 3 && viewModel.collectionId <= 0
        val dragSelectTouchHelper: DragSelectTouchHelper =
            DragSelectTouchHelper(adapter.dragSelectCallback).setSlideArea(16, 50)
        dragSelectTouchHelper.attachToRecyclerView(binding.recyclerView)
        dragSelectTouchHelper.activeSlideSelect()
        // Note: need judge selection first, so add ItemTouchHelper after it.
        ItemTouchHelper(itemTouchCallback).attachToRecyclerView(binding.recyclerView)
    }

    private fun initOtherView() {
        binding.selectActionBar.setMainActionText(R.string.add_to_collection)
        binding.selectActionBar.inflateMenu(R.menu.bookshelf_menage_sel)
        binding.selectActionBar.setOnMenuItemClickListener(this)
        binding.selectActionBar.setCallBack(this)
        waitDialog.setOnCancelListener {
            viewModel.batchChangeSourceCoroutine?.cancel()
            viewModel.batchPersistCoverCoroutine?.cancel()
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun initCollectionData() {
        lifecycleScope.launch {
            combine(
                appDb.bookCollectionDao.flowAll(),
                appDb.bookCollectionDao.flowAllLinks(),
            ) { cols, links -> cols to links }.catch {
                AppLog.put("书架管理界面获取书组数据失败\n${it.localizedMessage}", it)
            }.flowOn(IO).conflate().collect { (cols, links) ->
                collections = cols
                collectionLinks = links
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun upBookDataByGroupId() {
        booksFlowJob?.cancel()
        booksFlowJob = lifecycleScope.launch {
            val bookSort = AppConfig.getBookSortByGroupId(viewModel.groupId)
            val collectionId = viewModel.collectionId
            val sourceFlow = if (collectionId > 0) {
                combine(
                    appDb.bookDao.flowByGroup(BookGroup.IdAll),
                    appDb.bookCollectionDao.flowAllLinks(),
                ) { list, links ->
                    val urls = links
                        .filter { it.collectionId == collectionId }
                        .mapTo(HashSet()) { it.bookUrl }
                    list.filter { it.bookUrl in urls }
                }
            } else {
                appDb.bookDao.flowByGroup(viewModel.groupId)
            }
            sourceFlow.map { list ->
                when (bookSort) {
                    1 -> list.sortedByDescending {
                        it.latestChapterTime
                    }

                    2 -> list.sortedWith { o1, o2 ->
                        o1.name.cnCompare(o2.name)
                    }

                    3 -> list.sortedBy {
                        it.order
                    }

                    4 -> list.sortedByDescending {
                        max(it.latestChapterTime, it.durChapterTime)
                    }

                    else -> list.sortedByDescending {
                        it.durChapterTime
                    }
                }
            }.catch {
                AppLog.put("书架管理界面获取书籍列表失败\n${it.localizedMessage}", it)
            }.flowOn(IO)
                .conflate().collect {
                    books = it
                    upBookData()
                    itemTouchCallback.isCanDrag = bookSort == 3 && collectionId <= 0
                }
        }
    }

    private fun upBookData() {
        books?.let { books ->
            val searchKey = searchView.query
            if (searchKey.isNullOrEmpty()) {
                adapter.setItems(books)
            } else {
                books.filter {
                    it.contains(searchKey.toString())
                }.let {
                    adapter.setItems(it)
                }
            }
        }
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_open_book_info_by_click_title -> {
                AppConfig.openBookInfoByClickTitle = !item.isChecked
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
            }

            R.id.menu_export_all_use_book_source -> viewModel.saveAllUseBookSourceToFile { file ->
                exportDir.launch {
                    mode = HandleFileContract.EXPORT
                    fileData = HandleFileContract.FileData(
                        "bookSource.json",
                        file,
                        "application/json"
                    )
                }
            }
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_del_selection -> alertDelSelection()
            R.id.menu_update_enable ->
                viewModel.upCanUpdate(adapter.selection, true)

            R.id.menu_update_disable ->
                viewModel.upCanUpdate(adapter.selection, false)

            R.id.menu_add_to_collection -> showAddToCollectionPicker(adapter.selection)
            R.id.menu_remove_from_collection -> showRemoveFromCollectionPicker(adapter.selection)
            R.id.menu_change_source -> showDialogFragment<SourcePickerDialog>()
            R.id.menu_clear_cache -> viewModel.clearCache(adapter.selection)
            R.id.menu_persist_covers -> viewModel.persistNetworkCovers(adapter.selection)
            R.id.menu_restore_network_covers -> alertRestoreNetworkCovers()
            R.id.menu_restore_source_covers -> alertRestoreSourceCovers()
            R.id.menu_check_selected_interval -> adapter.checkSelectedInterval()
            R.id.menu_update_toc -> updateBooksToc()
            R.id.menu_create_book_update_tasks -> showCreateBookUpdateTasksDialog()
        }
        return false
    }

    private fun alertRestoreNetworkCovers() {
        alert(
            titleResource = R.string.restore_network_covers,
            messageResource = R.string.restore_network_covers_confirm
        ) {
            okButton {
                viewModel.restoreNetworkCovers(adapter.selection)
            }
            noButton()
        }
    }

    private fun alertRestoreSourceCovers() {
        alert(
            titleResource = R.string.restore_source_covers,
            messageResource = R.string.restore_source_covers_confirm
        ) {
            okButton {
                viewModel.restoreSourceCovers(adapter.selection)
            }
            noButton()
        }
    }

    private fun showCreateBookUpdateTasksDialog() {
        val selectedBooks = filterBooksForTocUpdate(adapter.selection)
        if (selectedBooks.isEmpty()) {
            toastOnUi(R.string.no_book_can_update)
            return
        }
        val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
            editView.hint = getString(R.string.auto_task_cron_hint)
            editView.setText(AutoTask.DEFAULT_CRON)
        }
        val dialog = alert(titleResource = R.string.create_book_update_task) {
            customView { alertBinding.root }
            okButton()
            cancelButton()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cron = alertBinding.editView.text?.toString()?.trim().orEmpty()
            if (CronSchedule.parse(cron) == null) {
                alertBinding.editView.error = getString(R.string.auto_task_cron_invalid)
                return@setOnClickListener
            }
            lifecycleScope.launch(IO) {
                val tasks = AutoTask.buildBookUpdateTasks(
                    books = selectedBooks,
                    existingTasks = AutoTask.all(),
                    cron = cron,
                    nameOf = { getString(R.string.auto_task_book_update_name, it.name) }
                )
                AutoTask.importRules(tasks, this@BookshelfManageActivity)
                toastOnUi(R.string.success)
            }
            dialog.dismiss()
        }
    }

    private fun updateBooksToc() {
        val books = filterBooksForTocUpdate(adapter.selection)
        if (books.isEmpty()) {
            toastOnUi(R.string.no_book_can_update)
            return
        }
        postEvent(EventBus.UP_BOOKS_TOC, books)
        toastOnUi(getString(R.string.update_book_info_toc_submitted, books.size))
    }

    private fun alertDelSelection() {
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            val checkBox = CheckBox(this@BookshelfManageActivity).apply {
                setText(R.string.delete_book_file)
                isChecked = LocalConfig.deleteBookOriginal
            }
            val view = LinearLayout(this@BookshelfManageActivity).apply {
                setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                addView(checkBox)
            }
            customView { view }
            okButton {
                LocalConfig.deleteBookOriginal = checkBox.isChecked
                viewModel.deleteBook(adapter.selection, checkBox.isChecked)
            }
            noButton()
        }
    }

    override fun getCollectionNames(bookUrl: String): String {
        val ids = collectionLinks
            .filter { it.bookUrl == bookUrl }
            .mapTo(HashSet()) { it.collectionId }
        return collections.filter { it.id in ids }.joinToString(",") { it.name }
    }

    override fun selectCollection(book: Book) {
        showAddToCollectionPicker(listOf(book))
    }

    private fun showAddToCollectionPicker(books: List<Book>) {
        if (books.isEmpty()) return
        val urls = books.map { it.bookUrl }
        val options = collections.map { it.name } + getString(R.string.create_collection)
        val payload = Bundle().apply {
            putStringArrayList(ARG_BOOK_URLS, ArrayList(urls))
            putLongArray(ARG_COLLECTION_IDS, collections.map { it.id }.toLongArray())
        }
        showBottomList(ACTION_ADD_TO_COLLECTION, getString(R.string.add_to_collection), options, payload)
    }

    private fun showRemoveFromCollectionPicker(books: List<Book>) {
        if (books.isEmpty()) return
        if (collections.isEmpty()) {
            toastOnUi(R.string.collection_empty_list)
            return
        }
        val selectedUrls = books.mapTo(HashSet()) { it.bookUrl }
        val candidates = collections.filter { collection ->
            collectionLinks.any {
                it.collectionId == collection.id && it.bookUrl in selectedUrls
            }
        }
        if (candidates.isEmpty()) {
            toastOnUi(R.string.collection_not_in_any)
            return
        }
        val options = candidates.map { it.name }
        val payload = Bundle().apply {
            putStringArrayList(ARG_BOOK_URLS, ArrayList(books.map { it.bookUrl }))
            putLongArray(ARG_COLLECTION_IDS, candidates.map { it.id }.toLongArray())
        }
        showBottomList(
            ACTION_REMOVE_FROM_COLLECTION,
            getString(R.string.remove_from_collection),
            options,
            payload
        )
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

    override fun onBottomDialogResult(action: String, payload: Bundle, result: Bundle) {
        val urls = payload.getStringArrayList(ARG_BOOK_URLS).orEmpty()
        when (action) {
            ACTION_ADD_TO_COLLECTION -> {
                val index = result.getInt(BottomListDialog.ARG_INDEX)
                val ids = payload.getLongArray(ARG_COLLECTION_IDS) ?: longArrayOf()
                if (index == ids.size) {
                    showCreateCollectionDialog(urls)
                } else {
                    val collectionId = ids.getOrNull(index) ?: return
                    lifecycleScope.launch {
                        withContext(IO) {
                            appDb.bookCollectionDao.addBooks(collectionId, urls)
                        }
                        toastOnUi(R.string.success)
                    }
                }
            }

            ACTION_REMOVE_FROM_COLLECTION -> {
                val index = result.getInt(BottomListDialog.ARG_INDEX)
                val ids = payload.getLongArray(ARG_COLLECTION_IDS) ?: longArrayOf()
                val collectionId = ids.getOrNull(index) ?: return
                lifecycleScope.launch {
                    withContext(IO) {
                        appDb.bookCollectionDao.removeBooks(collectionId, urls)
                    }
                    toastOnUi(R.string.success)
                }
            }

            ACTION_CREATE_COLLECTION -> {
                val name = result.getString(BottomInputDialog.ARG_RESULT_TEXT).orEmpty()
                lifecycleScope.launch {
                    withContext(IO) {
                        val collectionId = appDb.bookCollectionDao.insert(
                            BookCollection(
                                name = name,
                                order = appDb.bookCollectionDao.maxOrder() + 1,
                            )
                        )
                        appDb.bookCollectionDao.addBooks(collectionId, urls)
                    }
                    toastOnUi(R.string.success)
                }
            }
        }
    }

    override fun upSelectCount() {
        val selection = adapter.selection
        val showBar = selection.isNotEmpty()
        if (showBar && !binding.selectActionBar.isVisible) {
            binding.selectActionBar.isVisible = true
            binding.selectActionBar.requestApplyInsets()
        } else if (!showBar) {
            binding.selectActionBar.isVisible = false
        }
        binding.selectActionBar.upCountView(selection.size, adapter.getItems().size)
    }

    override fun updateBookOrder(books: List<Book>, resetAll: Boolean) {
        viewModel.updateBookOrder(books, resetAll)
    }

    override fun deleteBook(book: Book) {
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            var checkBox: CheckBox? = null
            if (book.isLocal) {
                checkBox = CheckBox(this@BookshelfManageActivity).apply {
                    setText(R.string.delete_book_file)
                    isChecked = LocalConfig.deleteBookOriginal
                }
                val view = LinearLayout(this@BookshelfManageActivity).apply {
                    setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
                    addView(checkBox)
                }
                customView { view }
            }
            okButton {
                if (checkBox != null) {
                    LocalConfig.deleteBookOriginal = checkBox.isChecked
                }
                viewModel.deleteBook(listOf(book), LocalConfig.deleteBookOriginal)
            }
        }
    }

    override fun openBook(book: Book) {
        startActivity<BookInfoActivity> {
            putExtra("name", book.name)
            putExtra("author", book.author)
        }
    }

    override fun sourceOnClick(source: BookSource) {
        viewModel.changeSource(adapter.selection, source)
        viewModel.batchChangeSourceState.value = true
    }

}
