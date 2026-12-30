package io.legado.app.ui.replace

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.databinding.ActivityReplaceRuleBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.SourceSharePassphrase
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.ReplacePreviewConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.sourceSharePassphraseButton
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.cardBackgroundColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.ui.association.ImportReplaceRuleDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.qrcode.QrCodeResult
import io.legado.app.ui.replace.edit.ReplaceEditActivity
import io.legado.app.ui.widget.SelectActionBar
import io.legado.app.ui.widget.recycler.DragSelectTouchHelper
import io.legado.app.ui.widget.recycler.ItemTouchCallback
import io.legado.app.utils.ACache
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.applyNavigationBarMargin
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.launch
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.share
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.splitNotBlank
import io.legado.app.utils.stackTraceStr
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.File

class ReplaceRuleActivity : VMBaseActivity<ActivityReplaceRuleBinding, ReplaceRuleViewModel>(),
    SearchView.OnQueryTextListener,
    PopupMenu.OnMenuItemClickListener,
    SelectActionBar.CallBack,
    ReplaceRuleAdapter.CallBack {

    companion object {
        private const val EXTRA_BOOK_NAME = "bookName"
        private const val EXTRA_BOOK_URL = "bookUrl"

        /** 从阅读界面打开时带上当前书籍：新建规则默认只对本书生效 */
        fun startIntent(
            context: Context,
            bookName: String? = null,
            bookUrl: String? = null
        ): Intent {
            return Intent(context, ReplaceRuleActivity::class.java).apply {
                putExtra(EXTRA_BOOK_NAME, bookName)
                putExtra(EXTRA_BOOK_URL, bookUrl)
            }
        }
    }

    override val binding by viewBinding(ActivityReplaceRuleBinding::inflate)
    override val viewModel by viewModels<ReplaceRuleViewModel>()
    private val importRecordKey = "replaceRuleRecordKey"
    private val adapter by lazy { ReplaceRuleAdapter(this, this) }
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }
    private var groups = arrayListOf<String>()
    private val chipFilters = arrayListOf<Pair<RuleFilter, TextView>>()
    private var currentFilter: RuleFilter = RuleFilter.All
    private var searchQuery = ""
    private var allRules: List<ReplaceRule> = emptyList()
    private var replaceRuleFlowJob: Job? = null
    private var dataInit = false

    /** 从阅读界面打开时带上的当前书名，null 表示从「我的」进入的全局管理 */
    private var bookName: String? = null

    /** 从阅读界面打开时带上的当前书籍标识，用于「只对本书生效」精确匹配 */
    private var bookUrl: String? = null
    private val qrCodeResult = registerForActivityResult(QrCodeResult()) {
        it ?: return@registerForActivityResult
        showDialogFragment(ImportReplaceRuleDialog(it))
    }
    private val editActivity =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                setResult(RESULT_OK)
            }
        }
    private val importDoc = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            showDialogFragment(ImportReplaceRuleDialog(uri.toString()))
        }
    }
    private val exportResult = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            val url = uri.toString()
            alert(R.string.export_success) {
                if (url.isAbsUrl()) {
                    setMessage(DirectLinkUpload.getSummary())
                    sourceSharePassphraseButton(
                        layoutInflater,
                        url,
                        SourceSharePassphrase.Type.REPLACE_RULE,
                    )
                }
                val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                    editView.hint = getString(R.string.path)
                    editView.setText(url)
                }
                customView { alertBinding.root }
                okButton {
                    sendToClip(url)
                }
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        bookName = intent.getStringExtra(EXTRA_BOOK_NAME)?.takeIf { it.isNotBlank() }
        bookUrl = intent.getStringExtra(EXTRA_BOOK_URL)?.takeIf { it.isNotBlank() }
        initRecyclerView()
        initSearchView()
        initSelectActionView()
        initFilterChips()
        initEmptyView()
        initFab()
        observeReplaceRuleData()
        observeGroupData()
    }

    private fun initEmptyView() {
        binding.btnEmptyAdd.background = GradientDrawable().apply {
            cornerRadius = 24 * resources.displayMetrics.density
            setColor(accentColor)
        }
        binding.btnEmptyAdd.setTextColor(ColorUtils.ensureContrast(Color.WHITE, accentColor))
        binding.btnEmptyAdd.setOnClickListener { addReplaceRule() }
    }

    private fun initFilterChips() {
        upFilterChips()
    }

    private fun upFilterChips() {
        val scrollX = binding.scrollFilter.scrollX
        chipFilters.clear()
        binding.llFilter.removeAllViews()
        val filterReset = if (currentFilter is RuleFilter.Group &&
            groups.none { it == (currentFilter as RuleFilter.Group).name }
        ) {
            currentFilter = RuleFilter.All
            true
        } else false
        val filters = arrayListOf<RuleFilter>(
            RuleFilter.All,
            RuleFilter.Enabled,
            RuleFilter.Disabled,
            RuleFilter.NoGroup
        )
        groups.forEach { filters.add(RuleFilter.Group(it)) }
        filters.forEach { filter ->
            val pill = createFilterChip(filter)
            chipFilters.add(filter to pill)
            binding.llFilter.addView(pill.parent as FrameLayout)
        }
        updateFilterChipStyles()
        binding.scrollFilter.post { binding.scrollFilter.scrollTo(scrollX, 0) }
        // 选中的分组已不存在被重置为「全部」：立即重过滤，否则列表停在旧分组的空态且点「全部」无响应
        if (filterReset) applyFilter()
    }

    private fun createFilterChip(filter: RuleFilter): TextView {
        val label = filterLabel(filter)
        val container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                48.dpToPx()
            )
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { selectFilter(filter) }
            val outValue = TypedValue()
            if (theme.resolveAttribute(
                    android.R.attr.selectableItemBackgroundBorderless,
                    outValue,
                    true
                ) && outValue.resourceId != 0
            ) {
                foreground = ContextCompat.getDrawable(this@ReplaceRuleActivity, outValue.resourceId)
            }
        }
        val pill = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                36.dpToPx(),
                Gravity.CENTER
            )
            gravity = Gravity.CENTER
            text = label
            textSize = 13f
            includeFontPadding = false
            setPadding(12.dpToPx(), 0, 12.dpToPx(), 0)
            isSingleLine = true
        }
        container.addView(pill)
        return pill
    }

    private fun updateFilterChipStyles() {
        val selectedText = ColorUtils.ensureContrast(Color.WHITE, accentColor)
        val normalBg = cardBackgroundColor()
        val normalText = ThemeStore.textColorPrimary(this)
        chipFilters.forEach { (filter, pill) ->
            val selected = filter == currentFilter
            pill.background = GradientDrawable().apply {
                cornerRadius = 18 * resources.displayMetrics.density
                setColor(if (selected) accentColor else normalBg)
            }
            pill.setTextColor(if (selected) selectedText else normalText)
        }
    }

    private fun filterLabel(filter: RuleFilter): String = when (filter) {
        RuleFilter.All -> getString(R.string.all)
        RuleFilter.Enabled -> getString(R.string.enabled)
        RuleFilter.Disabled -> getString(R.string.disabled)
        RuleFilter.NoGroup -> getString(R.string.no_group)
        is RuleFilter.Group -> filter.name
    }

    private fun selectFilter(filter: RuleFilter) {
        if (currentFilter == filter) return
        currentFilter = filter
        adapter.clearSelection()
        updateFilterChipStyles()
        applyFilter()
        scrollToTop()
    }

    private fun scrollToTop() {
        binding.recyclerView.post { binding.recyclerView.scrollToPosition(0) }
    }

    private fun initFab() {
        binding.fabAdd.applyNavigationBarMargin(true)
        binding.fabAdd.backgroundTintList = ColorStateList.valueOf(accentColor)
        binding.fabAdd.imageTintList = ColorStateList.valueOf(
            ColorUtils.ensureContrast(Color.WHITE, accentColor)
        )
        binding.fabAdd.setOnClickListener { addReplaceRule() }
    }

    private fun addReplaceRule() {
        editActivity.launch(
            ReplaceEditActivity.startIntent(
                this,
                scope = bookName,
                bookName = bookName,
                bookUrl = bookUrl
            )
        )
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.replace_rule, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    private fun initRecyclerView() {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding(withInitialPadding = true)
        val itemTouchCallback = ItemTouchCallback(adapter)
        itemTouchCallback.isCanDrag = true
        itemTouchCallback.isCanSwipe = true
        val dragSelectTouchHelper: DragSelectTouchHelper =
            DragSelectTouchHelper(adapter.dragSelectCallback).setSlideArea(16, 50)
        dragSelectTouchHelper.attachToRecyclerView(binding.recyclerView)
        // When this page is opened, it is in selection mode
        dragSelectTouchHelper.activeSlideSelect()

        // Note: need judge selection first, so add ItemTouchHelper after it.
        ItemTouchHelper(itemTouchCallback).attachToRecyclerView(binding.recyclerView)
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.queryHint = getString(R.string.search)
        searchView.setOnQueryTextListener(this)
    }

    override fun selectAll(selectAll: Boolean) {
        if (selectAll) {
            adapter.selectAll()
        } else {
            adapter.revertSelection()
        }
    }

    override fun revertSelection() {
        adapter.revertSelection()
    }

    override fun onClickSelectBarMainAction() {
        alert(titleResource = R.string.draw, messageResource = R.string.sure_del) {
            yesButton { viewModel.delSelection(adapter.selection) }
            noButton()
        }
    }

    private fun initSelectActionView() {
        binding.selectActionBar.setMainActionText(R.string.delete)
        binding.selectActionBar.inflateMenu(R.menu.replace_rule_sel)
        binding.selectActionBar.setOnMenuItemClickListener(this)
        binding.selectActionBar.setCallBack(this)
    }

    private fun observeReplaceRuleData() {
        dataInit = false
        replaceRuleFlowJob?.cancel()
        replaceRuleFlowJob = lifecycleScope.launch {
            appDb.replaceRuleDao.flowAll()
                .catch {
                    AppLog.put("替换规则管理界面更新数据出错", it)
                }.flowOn(IO).conflate().collect {
                    if (dataInit) {
                        setResult(RESULT_OK)
                    }
                    allRules = it
                    applyFilter()
                    dataInit = true
                    upCountView()
                    delay(100)
                }
        }
    }

    private fun applyFilter() {
        val query = searchQuery.trim()
        val filtered = allRules.filter { rule ->
            val matchFilter = when (val filter = currentFilter) {
                RuleFilter.All -> true
                RuleFilter.Enabled -> rule.isEnabled
                RuleFilter.Disabled -> !rule.isEnabled
                RuleFilter.NoGroup -> rule.group.isNullOrBlank()
                is RuleFilter.Group -> rule.group
                    ?.splitNotBlank(AppPattern.splitGroupRegex)
                    ?.contains(filter.name) == true
            }
            if (!matchFilter) return@filter false
            if (query.isEmpty()) return@filter true
            rule.name.contains(query, true) ||
                rule.group?.contains(query, true) == true ||
                rule.pattern.contains(query, true) ||
                rule.replacement.contains(query, true)
        }
        adapter.setItems(filtered, adapter.diffItemCallBack)
    }

    override fun onResume() {
        super.onResume()
        adapter.upResumed(true)
    }

    override fun onPause() {
        adapter.upResumed(false)
        super.onPause()
    }

    private fun observeGroupData() {
        lifecycleScope.launch {
            appDb.replaceRuleDao.flowGroups().collect {
                if (groups == it) return@collect
                groups.clear()
                groups.addAll(it)
                upFilterChips()
            }
        }
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_group -> showDialogFragment<GroupManageDialog>()
            R.id.menu_del_selection -> viewModel.delSelection(adapter.selection)
            R.id.menu_import_onLine -> showImportDialog()
            R.id.menu_import_local -> importDoc.launch {
                mode = HandleFileContract.FILE
                allowExtensions = arrayOf("txt", "json")
            }

            R.id.menu_import_qr -> qrCodeResult.launch()
            R.id.menu_help -> showHelp("replaceRuleHelp")
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_enable_selection -> viewModel.enableSelection(adapter.selection)
            R.id.menu_disable_selection -> viewModel.disableSelection(adapter.selection)
            R.id.menu_add_group -> selectionAddToGroups()
            R.id.menu_remove_group -> selectionRemoveFromGroups()
            R.id.menu_top_sel -> viewModel.topSelect(adapter.selection)
            R.id.menu_bottom_sel -> viewModel.bottomSelect(adapter.selection)
            R.id.menu_share_source -> shareSelection()
            R.id.menu_export_selection -> exportResult.launch {
                mode = HandleFileContract.EXPORT
                fileData = HandleFileContract.FileData(
                    "exportReplaceRule.json",
                    GSON.toJson(ReplacePreviewConfig.withSamples(adapter.selection)).toByteArray(),
                    "application/json"
                )
            }
        }
        return false
    }

    private fun shareSelection() {
        val rules = adapter.selection.toList()
        if (rules.isEmpty()) return
        viewModel.execute(scope = lifecycleScope) {
            File.createTempFile("replaceRule_", ".json", cacheDir).apply {
                writeText(GSON.toJson(ReplacePreviewConfig.withSamples(rules)))
            }
        }.onSuccess {
            share(it)
        }.onError {
            toastOnUi(it.stackTraceStr)
        }
    }

    @SuppressLint("InflateParams")
    private fun selectionAddToGroups() {
        alert(titleResource = R.string.add_group) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.setHint(R.string.group_name)
                editView.setFilterValues(groups.toList())
                editView.dropDownHeight = 180.dpToPx()
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    if (it.isNotEmpty()) {
                        viewModel.selectionAddToGroups(adapter.selection, it)
                    }
                }
            }
            cancelButton()
        }
    }

    @SuppressLint("InflateParams")
    private fun selectionRemoveFromGroups() {
        alert(titleResource = R.string.remove_group) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.setHint(R.string.group_name)
                editView.setFilterValues(groups.toList())
                editView.dropDownHeight = 180.dpToPx()
            }
            customView { alertBinding.root }
            okButton {
                alertBinding.editView.text?.toString()?.let {
                    if (it.isNotEmpty()) {
                        viewModel.selectionRemoveFromGroups(adapter.selection, it)
                    }
                }
            }
            cancelButton()
        }
    }

    @SuppressLint("InflateParams")
    private fun showImportDialog() {
        val aCache = ACache.get(cacheDir = false)
        val cacheUrls: MutableList<String> = aCache
            .getAsString(importRecordKey)
            ?.splitNotBlank(",")
            ?.toMutableList() ?: mutableListOf()
        alert(titleResource = R.string.import_on_line) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "url"
                editView.setFilterValues(cacheUrls)
                editView.delCallBack = {
                    cacheUrls.remove(it)
                    aCache.put(importRecordKey, cacheUrls.joinToString(","))
                }
            }
            customView { alertBinding.root }
            okButton {
                val text = alertBinding.editView.text?.toString()
                text?.let {
                    if (it.isAbsUrl() && !cacheUrls.contains(it)) {
                        cacheUrls.add(0, it)
                        aCache.put(importRecordKey, cacheUrls.joinToString(","))
                    }
                    showDialogFragment(
                        ImportReplaceRuleDialog(it)
                    )
                }
            }
            cancelButton()
        }
    }

    override fun onQueryTextChange(newText: String?): Boolean {
        val query = newText.orEmpty()
        if (searchQuery == query) return false
        searchQuery = query
        adapter.clearSelection()
        applyFilter()
        scrollToTop()
        return false
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        return false
    }

    override fun onDestroy() {
        super.onDestroy()
        Coroutine.async { ContentProcessor.upReplaceRules() }
    }

    override fun upCountView() {
        val selection = adapter.selection
        val selectionEmpty = selection.isEmpty()
        val showBar = !selectionEmpty
        if (showBar && !binding.selectActionBar.isVisible) {
            binding.selectActionBar.isVisible = true
            binding.selectActionBar.requestApplyInsets()
        } else if (!showBar) {
            binding.selectActionBar.isVisible = false
        }
        binding.fabAdd.isVisible = selectionEmpty && adapter.itemCount > 0
        val empty = dataInit && adapter.itemCount == 0
        binding.llEmpty.isVisible = empty
        binding.tvEmpty.setText(
            if (allRules.isEmpty()) R.string.replace_rule_empty
            else R.string.replace_rule_no_match
        )
        binding.btnEmptyAdd.isVisible = allRules.isEmpty()
        binding.selectActionBar.upCountView(selection.size, adapter.itemCount)
    }

    override fun canDrag(): Boolean = true

    override fun enable(enable: Boolean, rule: ReplaceRule) {
        setResult(RESULT_OK)
        viewModel.enable(rule.id, enable)
    }

    override fun delete(rule: ReplaceRule) {
        alert(R.string.draw) {
            setMessage(getString(R.string.sure_del) + "\n" + rule.name)
            noButton()
            yesButton {
                setResult(RESULT_OK)
                viewModel.delete(rule)
            }
        }
    }

    override fun edit(rule: ReplaceRule) {
        setResult(RESULT_OK)
        editActivity.launch(
            ReplaceEditActivity.startIntent(
                this,
                rule.id,
                bookName = bookName,
                bookUrl = bookUrl
            )
        )
    }

    override fun toTop(rule: ReplaceRule) {
        setResult(RESULT_OK)
        viewModel.toTop(rule)
    }

    override fun toBottom(rule: ReplaceRule) {
        setResult(RESULT_OK)
        viewModel.toBottom(rule)
    }

    override fun move(ruleId: Long, targetId: Long, after: Boolean, onFinally: () -> Unit) {
        setResult(RESULT_OK)
        viewModel.move(ruleId, targetId, after, onFinally)
    }

    override fun reload() = observeReplaceRuleData()
}

private sealed class RuleFilter {
    object All : RuleFilter()
    object Enabled : RuleFilter()
    object Disabled : RuleFilter()
    object NoGroup : RuleFilter()
    data class Group(val name: String) : RuleFilter()
}
