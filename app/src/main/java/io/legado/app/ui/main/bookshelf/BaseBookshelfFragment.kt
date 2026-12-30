package io.legado.app.ui.main.bookshelf

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.core.view.indices
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.VMBaseFragment
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.databinding.DialogBookshelfConfigBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.ViewBookshelfHeaderBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.book.readProgress
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.cache.CacheActivity
import io.legado.app.ui.book.import.local.ImportBookActivity
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.book.manage.BookshelfManageActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.config.ReaderWebDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.main.MainFragmentInterface
import io.legado.app.ui.main.MainViewModel
import io.legado.app.ui.widget.dialog.BottomDialogHost
import io.legado.app.ui.widget.dialog.BottomInputDialog
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.ui.widget.dialog.restoreBottomDialogs
import io.legado.app.ui.widget.dialog.showBottomInput
import io.legado.app.utils.checkByIndex
import io.legado.app.utils.flowWithLifecycleAndDatabaseChangeFirst
import io.legado.app.utils.getCheckedIndex
import io.legado.app.utils.gone
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.postEvent
import io.legado.app.utils.readText
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val ACTION_ADD_BOOK_BY_URL = "bookshelf_add_book_by_url"
private const val ARG_GROUP_ID = "groupId"

abstract class BaseBookshelfFragment(layoutId: Int) : VMBaseFragment<BookshelfViewModel>(layoutId),
    MainFragmentInterface, BookshelfConfigDialog.CallBack, BottomDialogHost {

    override val position: Int? get() = arguments?.getInt("position")

    val activityViewModel by activityViewModels<MainViewModel>()
    override val viewModel by viewModels<BookshelfViewModel>()

    private val importBookshelf = registerForActivityResult(HandleFileContract()) {
        kotlin.runCatching {
            it.uri?.readText(requireContext())?.let { text ->
                viewModel.importBookshelf(text, groupId)
            }
        }.onFailure {
            toastOnUi(it.localizedMessage ?: "ERROR")
        }
    }
    private val exportResult = registerForActivityResult(HandleFileContract()) {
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
                    requireContext().sendToClip(uri.toString())
                }
            }
        }
    }
    abstract val groupId: Long
    abstract val books: List<Book>
    abstract var onlyUpdateRead: Boolean
    private var groupsLiveData: LiveData<List<BookGroup>>? = null
    private val waitDialog by lazy {
        WaitDialog(requireContext()).apply {
            setOnCancelListener {
                viewModel.addBookJob?.cancel()
            }
        }
    }

    private var shelfHeaderBinding: ViewBookshelfHeaderBinding? = null
    private var continueBook: Book? = null
    private var shelfHeaderFlowJob: Job? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // 界面重建后为恢复出来的底部面板重新绑定回调（P2-10）
        restoreBottomDialogs()
    }

    override fun onDestroyView() {
        shelfHeaderFlowJob?.cancel()
        shelfHeaderFlowJob = null
        shelfHeaderBinding = null
        continueBook = null
        super.onDestroyView()
    }

    fun bindShelfHeader(header: ViewBookshelfHeaderBinding) {
        shelfHeaderBinding = header
        header.continueReading.setOnClickListener {
            continueBook?.let { startActivityForBook(it) }
        }
        header.continueReading.setOnLongClickListener {
            continueBook?.let { book ->
                startActivity(
                    Intent(requireContext(), BookInfoActivity::class.java).apply {
                        putExtra("name", book.name)
                        putExtra("author", book.author)
                    }
                )
                true
            } ?: false
        }
        subscribeShelfHeaderRefresh()
    }

    private fun subscribeShelfHeaderRefresh() {
        shelfHeaderFlowJob?.cancel()
        shelfHeaderFlowJob = null
        continueBook = null
        val header = shelfHeaderBinding ?: return
        val showRecentReading = AppConfig.showBookshelfRecentReading
        val showBookshelfStats = AppConfig.showBookshelfStats
        header.tvShelfStats.visibility = if (showBookshelfStats) View.VISIBLE else View.GONE
        header.continueReading.gone()
        header.root.visibility = if (showBookshelfStats) View.VISIBLE else View.GONE
        if (!showRecentReading && !showBookshelfStats) return

        shelfHeaderFlowJob = viewLifecycleOwner.lifecycleScope.launch {
            appDb.bookDao.flowShelfBookCount()
                .flowWithLifecycleAndDatabaseChangeFirst(
                    viewLifecycleOwner.lifecycle,
                    Lifecycle.State.RESUMED,
                    AppDatabase.BOOK_TABLE_NAME
                )
                .catch { AppLog.put("书架头部刷新出错", it) }
                .conflate()
                .flowOn(Dispatchers.Default)
                .collect { bookCount ->
                    val currentHeader = shelfHeaderBinding ?: return@collect
                    val (book, readingCount) = withContext(Dispatchers.IO) {
                        val book = if (showRecentReading) {
                            appDb.bookDao.lastReadBookOnShelf
                        } else {
                            null
                        }
                        val readingCount = if (showBookshelfStats) {
                            appDb.bookDao.readingCount
                        } else {
                            0
                        }
                        book to readingCount
                    }
                    if (shelfHeaderBinding !== currentHeader) return@collect
                    continueBook = book
                    if (showBookshelfStats) {
                        currentHeader.tvShelfStats.text =
                            getString(R.string.bookshelf_stats, bookCount, readingCount)
                    }
                    currentHeader.root.visibility =
                        if (showBookshelfStats || book != null) View.VISIBLE else View.GONE
                    if (book == null) {
                        currentHeader.continueReading.gone()
                        return@collect
                    }
                    currentHeader.continueReading.visibility = View.VISIBLE
                    currentHeader.tvContinueName.text = book.name
                    currentHeader.tvContinueChapter.text = book.durChapterTitle
                        .takeIf { it?.isNotBlank() == true }
                        ?: getString(R.string.read_not_started)
                    currentHeader.tvContinuePercent.text =
                        "${((book.readProgress() ?: 0f) * 100).roundToInt().coerceIn(0, 100)}%"
                }
        }
    }

    abstract fun gotoTop()

    override fun onCompatCreateOptionsMenu(menu: Menu) {
        menuInflater.inflate(R.menu.main_bookshelf, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem) {
        super.onCompatOptionsItemSelected(item)
        when (item.itemId) {
            R.id.menu_search -> startActivity<SearchActivity>()
            R.id.menu_reader_web -> showDialogFragment<ReaderWebDialog>()
            R.id.menu_update_toc -> activityViewModel.upToc(books, onlyUpdateRead)
            R.id.menu_bookshelf_layout -> configBookshelf()
            R.id.menu_add_local -> startActivity<ImportBookActivity>()
            R.id.menu_add_url -> showAddBookByUrlAlert()
            R.id.menu_bookshelf_manage -> startActivity<BookshelfManageActivity> {
                putExtra("groupId", groupId)
                putExtra("collectionId", -1L)
            }

            R.id.menu_download -> startActivity<CacheActivity> {
                putExtra("groupId", groupId)
            }

            R.id.menu_export_bookshelf -> viewModel.exportBookshelf(books) { file ->
                exportResult.launch {
                    mode = HandleFileContract.EXPORT
                    fileData =
                        HandleFileContract.FileData("bookshelf.json", file, "application/json")
                }
            }

            R.id.menu_import_bookshelf -> importBookshelfAlert(groupId)
            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
    }

    protected fun initBookGroupData() {
        groupsLiveData?.removeObservers(viewLifecycleOwner)
        groupsLiveData = appDb.bookGroupDao.show.apply {
            observe(viewLifecycleOwner) {
                upGroup(it)
            }
        }
    }

    abstract fun upGroup(data: List<BookGroup>)

    abstract fun upSort()

    override fun observeLiveBus() {
        viewModel.addBookProgressLiveData.observe(this) { count ->
            if (count < 0) {
                waitDialog.dismiss()
            } else {
                waitDialog.setText("添加中... ($count)")
            }
        }
    }

    @SuppressLint("InflateParams")
    fun showAddBookByUrlAlert() {
        val payload = Bundle().apply { putLong(ARG_GROUP_ID, groupId) }
        showBottomInput(
            action = ACTION_ADD_BOOK_BY_URL,
            title = getString(R.string.add_book_url),
            hint = "url",
            payload = payload,
        )
    }

    override fun onBottomDialogResult(action: String, payload: Bundle, result: Bundle) {
        if (action == ACTION_ADD_BOOK_BY_URL) {
            val url = result.getString(BottomInputDialog.ARG_RESULT_TEXT).orEmpty()
            waitDialog.setText("添加中...")
            waitDialog.show()
            viewModel.addBookByUrl(url, payload.getLong(ARG_GROUP_ID))
        }
    }

    fun configBookshelf() {
        showDialogFragment(BookshelfConfigDialog())
    }

    override fun applyBookshelfConfig(
        layout: Int,
        sort: Int,
        showBookname: Int,
        readProgressMode: Int,
        margin: Int,
        showUnread: Boolean,
        showLastUpdateTime: Boolean,
        showWaitUpCount: Boolean,
        showFastScroller: Boolean,
        showRecentReading: Boolean,
        showStats: Boolean,
    ) {
        var recreate = false
        if (AppConfig.showBookname != showBookname) {
            AppConfig.showBookname = showBookname
            recreate = true
        }
        if (AppConfig.bookshelfMargin != margin) {
            AppConfig.bookshelfMargin = margin
            recreate = true
        }
        if (AppConfig.showUnread != showUnread) {
            AppConfig.showUnread = showUnread
            postEvent(EventBus.BOOKSHELF_REFRESH, "")
        }
        if (AppConfig.showLastUpdateTime != showLastUpdateTime) {
            AppConfig.showLastUpdateTime = showLastUpdateTime
            postEvent(EventBus.BOOKSHELF_REFRESH, "")
        }
        if (AppConfig.bookshelfReadProgressMode != readProgressMode) {
            AppConfig.bookshelfReadProgressMode = readProgressMode
            postEvent(EventBus.BOOKSHELF_REFRESH, "")
        }
        if (AppConfig.showWaitUpCount != showWaitUpCount) {
            AppConfig.showWaitUpCount = showWaitUpCount
            activityViewModel.postUpBooksLiveData(true)
        }
        if (AppConfig.showBookshelfFastScroller != showFastScroller) {
            AppConfig.showBookshelfFastScroller = showFastScroller
            postEvent(EventBus.BOOKSHELF_REFRESH, "")
        }
        if (AppConfig.showBookshelfRecentReading != showRecentReading) {
            AppConfig.showBookshelfRecentReading = showRecentReading
            recreate = true
        }
        if (AppConfig.showBookshelfStats != showStats) {
            AppConfig.showBookshelfStats = showStats
            recreate = true
        }
        if (AppConfig.bookshelfSort != sort) {
            AppConfig.bookshelfSort = sort
            upSort()
        }
        if (AppConfig.bookshelfLayout != layout) {
            AppConfig.bookshelfLayout = layout
            if (layout < 2) {
                activityViewModel.booksGridRecycledViewPool.clear()
            } else {
                activityViewModel.booksListRecycledViewPool.clear()
            }
            recreate = true
        }
        if (recreate) {
            postEvent(EventBus.RECREATE, "")
        }
    }


    private fun importBookshelfAlert(groupId: Long) {
        alert(titleResource = R.string.import_bookshelf) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url/json"
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    viewModel.importBookshelf(it, groupId)
                }
            }
            cancelButton()
            neutralButton(R.string.select_file) {
                importBookshelf.launch {
                    mode = HandleFileContract.FILE
                    allowExtensions = arrayOf("txt", "json")
                }
            }
        }
    }

}
