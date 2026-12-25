package io.legado.app.ui.main.rank

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RotateDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import io.legado.app.R
import io.legado.app.base.VMBaseFragment
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.dao.RankBookWithMeta
import io.legado.app.data.entities.RankBlocked
import io.legado.app.databinding.FragmentRankBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.rank.RankCategorySelection
import io.legado.app.model.rank.RankFilter
import io.legado.app.model.rank.RankFilterState
import io.legado.app.model.rank.RankFollows
import io.legado.app.model.rank.RankRepository
import io.legado.app.model.rank.RankSource
import io.legado.app.model.rank.RankSources
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.main.MainFragmentInterface
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.getCompatDrawable
import io.legado.app.utils.MenuExtensions
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.setTintMutate
import io.legado.app.utils.startActivity
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class RankListResult(
    val sourceName: String,
    val total: Int,
    val books: List<RankBookWithMeta>,
    val scopeCount: Int,
    val noCategory: Boolean
)

private class SimpleTextWatcher(private val onChanged: () -> Unit) : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
    override fun afterTextChanged(s: Editable?) = onChanged()
}

class RankFragment() : VMBaseFragment<RankViewModel>(R.layout.fragment_rank),
    MainFragmentInterface, RankAdapter.CallBack {

    constructor(position: Int) : this() {
        val bundle = Bundle()
        bundle.putInt("position", position)
        arguments = bundle
    }

    override val position: Int? get() = arguments?.getInt("position")

    private val binding by viewBinding(FragmentRankBinding::bind)
    override val viewModel by viewModels<RankViewModel>()
    private val adapter by lazy {
        // 用 Fragment 自身 lifecycle，避免视图重建后持有旧 viewLifecycleOwner 的 lifecycle
        RankAdapter(requireContext(), this, lifecycle, this)
    }

    private val filterHandler = Handler(Looper.getMainLooper())
    private var ratingTask: Runnable? = null
    private var wordTask: Runnable? = null
    private var updatingFilterText = false

    /** 当前来源（设置页切换来源后 onResume 重读，列表随之切换） */
    private val sourceFlow = MutableStateFlow<RankSource?>(null)

    /** 已选分类 id（设置页返回后 onResume 重读） */
    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private var lastResult: RankListResult? = null
    private var refreshingState = false
    private var progressState: Pair<Int, Int> = 0 to 0
    private var refreshItem: MenuItem? = null
    private var refreshAnimator: ValueAnimator? = null

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        setSupportToolbar(binding.titleBar.toolbar)
        upBackNavigation()
        refreshSource()
        initView()
        upFilterButtons()
        observeData()
        observeRefresh()
    }

    override fun onResume() {
        super.onResume()
        refreshSource()
        selectedIds.value = RankRepository.selectedCategoryIds()
        viewModel.ensureAutoRefresh()
    }

    private fun refreshSource() {
        sourceFlow.value = RankSources.current()
    }

    /** 独立页（RankActivity）显示返回按钮；Fragment 布局的 titleBar 不挂 Activity ActionBar，需手动设置 */
    private fun upBackNavigation() {
        if (requireActivity() !is RankActivity) return
        binding.titleBar.toolbar.apply {
            navigationIcon = getCompatDrawable(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            navigationContentDescription = getString(R.string.back)
            navigationIcon?.setTintMutate(
                MenuExtensions.getMenuColor(
                    requireContext(),
                    transparentBar = binding.titleBar.usesTransparentForeground,
                )
            )
        }
        binding.titleBar.setNavigationOnClickListener { requireActivity().finish() }
    }

    override fun onPause() {
        // 离开页面/切后台时提交尚未失焦的输入，保证字数/评分筛选都落盘（状态选择即时落盘）
        if (view != null) {
            binding.etFilterWord.clearFocus()
            binding.etFilterRating.clearFocus()
        }
        super.onPause()
    }

    override fun onDestroyView() {
        filterHandler.removeCallbacksAndMessages(null)
        ratingTask = null
        wordTask = null
        refreshAnimator?.cancel()
        refreshAnimator = null
        refreshItem = null
        super.onDestroyView()
    }

    override fun onCompatCreateOptionsMenu(menu: Menu) {
        menuInflater.inflate(R.menu.main_rank, menu)
        refreshItem = menu.findItem(R.id.menu_rank_refresh)
        upRefreshIcon(refreshingState)
    }

    /** 刷新中标题栏刷新按钮旋转（菜单重建后也会恢复）；重设 icon 会丢掉菜单默认着色，需按工具栏色手动 tint */
    private fun upRefreshIcon(refreshing: Boolean) {
        val item = refreshItem ?: return
        refreshAnimator?.cancel()
        refreshAnimator = null
        val tint = MenuExtensions.getMenuColor(requireContext())
        val base = ContextCompat.getDrawable(
            requireContext(), R.drawable.ic_refresh_black_24dp
        )?.mutate()?.apply { setTintMutate(tint) } ?: return
        if (!refreshing) {
            item.icon = base
            return
        }
        val rotate = RotateDrawable().apply {
            drawable = base
            fromDegrees = 0f
            toDegrees = 360f
            pivotX = 0.5f
            pivotY = 0.5f
        }
        item.icon = rotate
        ValueAnimator.ofInt(0, 10000).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { rotate.level = it.animatedValue as Int }
            start()
        }.also { refreshAnimator = it }
    }

    override fun onCompatOptionsItemSelected(item: MenuItem) {
        when (item.itemId) {
            R.id.menu_rank_refresh -> RankRepository.refreshAll()
            R.id.menu_rank_setting -> startActivity<ConfigActivity> {
                putExtra("configTag", RankModule.SETTINGS_TAG)
            }
        }
    }

    fun gotoTop() {
        view?.let {
            binding.rvRank.stopScroll()
            binding.rvRank.scrollToPosition(0)
        }
    }

    private fun initView() = binding.run {
        rvRank.setEdgeEffectColor(primaryColor)
        rvRank.setHasFixedSize(true)
        rvRank.layoutManager = LinearLayoutManager(requireContext())
        rvRank.adapter = adapter
        // 状态弹层展开时点列表只收起弹层（拦截本次触摸，不触发跳转），再次点击才操作条目
        rvRank.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN && llStatusOptions.isVisible) {
                    llStatusOptions.isVisible = false
                    return true
                }
                return false
            }
        })
        rvRank.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                val position = parent.getChildAdapterPosition(view)
                if (position == RecyclerView.NO_POSITION) return
                val side = 12.dpToPx()
                val gap = 5.dpToPx()
                val top = if (position == 0) gap + 5.dpToPx() else gap
                val bottom = if (position == adapter.itemCount - 1) gap + 16.dpToPx() else gap
                outRect.set(side, top, side, bottom)
            }
        })
        refreshLayout.setColorSchemeColors(primaryColor)
        refreshLayout.setOnRefreshListener {
            // 刷新被早退（未选分类 / 已有任务）时主动复位下拉指示器，避免一直转圈
            if (!RankRepository.refreshAll()) {
                refreshLayout.isRefreshing = false
            }
        }
        btnEmptyReset.background = resetBtnBg()
        btnEmptyReset.setTextColor(primaryColor)
        btnEmptyReset.setOnClickListener { resetFilters() }
        initFilterInputs()
        root.doOnLayout { if (view != null) upFilterButtons() }
    }

    /** 一键清空三项筛选（不动分类选择与缓存） */
    private fun resetFilters() {
        ratingTask?.let { filterHandler.removeCallbacks(it) }
        ratingTask = null
        wordTask?.let { filterHandler.removeCallbacks(it) }
        wordTask = null
        binding.llStatusOptions.isVisible = false
        val empty = RankFilterState()
        viewModel.updateFilter(empty)
        updatingFilterText = true
        binding.etFilterWord.setText(filterWordText(empty))
        binding.etFilterRating.setText(filterRatingText(empty))
        updatingFilterText = false
        binding.etFilterWord.clearFocus()
        binding.etFilterRating.clearFocus()
        hideKeyboard()
        upFilterButtons()
    }

    private fun hideKeyboard() {
        val ctx = context ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    /** 空态「重置筛选」胶囊（主色浅底 + 主色边框） */
    private fun resetBtnBg(): GradientDrawable {
        val primary = requireContext().primaryColor
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = 999f * density
            setColor(ColorUtils.setAlphaComponent(primary, 0x1F))
            setStroke((1f * density).toInt().coerceAtLeast(1), primary)
        }
    }

    // 胶囊底色按主题色缓存 ConstantState；每次调用克隆独立实例，避免跨 view 共享同一 Drawable
    private val chipBgActiveState by lazy { buildChipPill(true).constantState }
    private val chipBgNormalState by lazy { buildChipPill(false).constantState }

    /**
     * 筛选胶囊：触控高度保持 40dp，胶囊背景上下各内缩 5dp（视觉约 30dp），
     * 外观紧凑且不缩小热区
     */
    private fun chipBg(active: Boolean): Drawable {
        val state = if (active) chipBgActiveState else chipBgNormalState
        val pill = state?.newDrawable()?.mutate() as? GradientDrawable ?: buildChipPill(active)
        val inset = (5f * resources.displayMetrics.density).toInt()
        return InsetDrawable(pill, 0, inset, 0, inset)
    }

    private fun buildChipPill(active: Boolean): GradientDrawable {
        val ctx = requireContext()
        val primary = ctx.primaryColor
        val summary = ctx.getCompatColor(R.color.tv_text_summary)
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = 10f * density
            if (active) {
                setColor(ColorUtils.setAlphaComponent(primary, 0x1F))
                setStroke((1f * density).toInt().coerceAtLeast(1), primary)
            } else {
                setColor(ColorUtils.setAlphaComponent(summary, 0x14))
            }
        }
    }

    /**
     * 字数 / 评分：行内输入框，聚焦进入编辑态（去前缀与单位，区间显示 100-300）。
     * 输入即保存：防抖 300ms 自动解析落盘；字数输入中的非法中间态静默忽略，
     * 失焦或回车时再严格校验（非法提示一次并回填上次条件）。
     */
    private fun initFilterInputs() = binding.run {
        // 编辑态保持文字居中：单行 EditText 默认横向滚动会忽略 gravity=center，改为不滚动
        etFilterWord.setHorizontallyScrolling(false)
        etFilterRating.setHorizontallyScrolling(false)
        etFilterWord.addTextChangedListener(SimpleTextWatcher {
            if (!updatingFilterText) scheduleWordApply()
        })
        etFilterWord.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                llStatusOptions.isVisible = false
                enterEditMode(etFilterWord, RankFilter.wordEditLabel(viewModel.filterState.value))
                upFilterButtons()
            } else {
                commitWordInput()
            }
        }
        etFilterWord.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                // 失焦统一走 commitWordInput：同一次输入只校验/提示一次（避免双 toast）
                if (etFilterWord.hasFocus()) etFilterWord.clearFocus() else commitWordInput()
                hideKeyboard()
                true
            } else {
                false
            }
        }

        etFilterRating.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                llStatusOptions.isVisible = false
                enterEditMode(etFilterRating, RankFilter.ratingLabel(viewModel.filterState.value))
                upFilterButtons()
            } else {
                commitRatingInput()
            }
        }
        etFilterRating.addTextChangedListener(SimpleTextWatcher {
            if (!updatingFilterText) scheduleRatingApply()
        })
        etFilterRating.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (etFilterRating.hasFocus()) etFilterRating.clearFocus() else commitRatingInput()
                hideKeyboard()
                true
            } else {
                false
            }
        }
        tvFilterStatus.setOnClickListener { openStatusFilter() }
        tvStatusAll.setOnClickListener { selectStatus("") }
        tvStatusOngoing.setOnClickListener { selectStatus("ongoing") }
        tvStatusDone.setOnClickListener { selectStatus("done") }
        upStatusOptions()
    }

    private fun selectStatus(status: String) {
        // 字数输入中直接点状态筛选时，先失焦提交字数（聚焦态不提交会被输入框回填覆盖）
        binding.etFilterWord.clearFocus()
        binding.etFilterRating.clearFocus()
        viewModel.updateFilter(viewModel.filterState.value.copy(status = status))
        binding.llStatusOptions.isVisible = false
        upFilterButtons()
    }

    /** 字数输入防抖自动保存：合法即时生效并落盘；非法中间态静默忽略，等失焦再校验 */
    private fun scheduleWordApply() {
        wordTask?.let { filterHandler.removeCallbacks(it) }
        val task = Runnable {
            wordTask = null
            applyWordInline(notifyInvalid = false, refillOnSwap = false)
        }
        wordTask = task
        filterHandler.postDelayed(task, AUTO_SAVE_DELAY_MS)
    }

    private fun scheduleRatingApply() {
        ratingTask?.let { filterHandler.removeCallbacks(it) }
        val task = Runnable {
            ratingTask = null
            applyRatingInline(notifyInvalid = false)
        }
        ratingTask = task
        filterHandler.postDelayed(task, AUTO_SAVE_DELAY_MS)
    }

    /** 失焦/回车统一提交字数：非法输入提示一次并回填上次条件的展示文案 */
    private fun commitWordInput() {
        wordTask?.let { filterHandler.removeCallbacks(it) }
        wordTask = null
        if (!applyWordInline(refillOnSwap = true)) {
            updatingFilterText = true
            binding.etFilterWord.setText(filterWordText(viewModel.filterState.value))
            updatingFilterText = false
        }
        upFilterButtons()
    }

    /** 失焦/回车统一提交评分：非法输入提示一次并回填上次条件的展示文案 */
    private fun commitRatingInput() {
        ratingTask?.let { filterHandler.removeCallbacks(it) }
        ratingTask = null
        if (!applyRatingInline()) {
            updatingFilterText = true
            binding.etFilterRating.setText(filterRatingText(viewModel.filterState.value))
            updatingFilterText = false
        }
        upFilterButtons()
    }

    private fun applyWordInline(
        notifyInvalid: Boolean = true,
        refillOnSwap: Boolean = true
    ): Boolean {
        if (view == null) return true
        val parsed = RankFilter.parseWordInput(binding.etFilterWord.text.toString())
        if (parsed == null) {
            if (notifyInvalid) context?.toastOnUi(R.string.rank_filter_word_invalid)
            upFilterButtons()
            return false
        }
        var min = parsed.first
        var max = parsed.second
        var swapped = false
        if (min.isNotEmpty() && max.isNotEmpty() && min.toDouble() > max.toDouble()) {
            val tmp = min
            min = max
            max = tmp
            swapped = true
            context?.toastOnUi(R.string.rank_filter_swapped)
        }
        val latest = viewModel.filterState.value
        if (latest.wordMin != min || latest.wordMax != max) {
            viewModel.updateFilter(latest.copy(wordMin = min, wordMax = max))
        }
        upFilterButtons()
        if (swapped && refillOnSwap && binding.etFilterWord.hasFocus()) {
            // 填反时在输入框内立即回填交换后的区间（编辑态不带前缀与单位）
            updatingFilterText = true
            binding.etFilterWord.setText(RankFilter.wordEditLabel(viewModel.filterState.value))
            updatingFilterText = false
            binding.etFilterWord.setSelection(binding.etFilterWord.text.length)
        }
        return true
    }

    private fun applyRatingInline(notifyInvalid: Boolean = true): Boolean {
        if (view == null) return true
        val parsed = RankFilter.parseRatingInput(binding.etFilterRating.text.toString())
        if (parsed == null) {
            if (notifyInvalid) context?.toastOnUi(R.string.rank_filter_rating_invalid)
            upFilterButtons()
            return false
        }
        val latest = viewModel.filterState.value
        if (latest.ratingMin != parsed) {
            viewModel.updateFilter(latest.copy(ratingMin = parsed))
        }
        upFilterButtons()
        return true
    }

    /** 聚焦编辑态：去掉「字数：/评分：」前缀；未设条件为空，已有条件只显示数字/区间并全选 */
    private fun enterEditMode(editText: EditText, editableText: String) {
        updatingFilterText = true
        editText.setText(editableText)
        updatingFilterText = false
        editText.selectAll()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeData() {
        viewLifecycleOwner.lifecycleScope.launch {
            selectedIds.value = RankRepository.selectedCategoryIds()
            combine(
                // 来源随设置切换：sourceFlow 变化时切到新来源的查询流
                sourceFlow.filterNotNull().flatMapLatest { src ->
                    appDb.rankBookDao.flowAllReadWithMeta(src.id).map { src to it }
                },
                viewModel.filterState,
                selectedIds
            ) { (src, raw), state, selected ->
                val scoped = RankCategorySelection.filterBooks(raw, selected)
                val distinct = RankFilter.distinctBooks(scoped)
                RankListResult(
                    sourceName = src.displayName,
                    total = distinct.size,
                    books = RankFilter.applyFilter(distinct, state),
                    scopeCount = selected.size,
                    noCategory = selected.isEmpty()
                )
            }.flowOn(Dispatchers.IO)
                .flowWithLifecycle(viewLifecycleOwner.lifecycle, Lifecycle.State.RESUMED)
                .catch { AppLog.put("榜单列表读取失败: ${it.message}", it) }
                .collect { result ->
                    lastResult = result
                    adapter.setItems(result.books, RankAdapter.DIFF)
                    binding.tvScopeTitle.text = result.sourceName
                    binding.tvScopeTag.background = tagBg
                    binding.tvScopeTag.setTextColor(primaryColor)
                    binding.tvScopeSub.text =
                        getString(R.string.rank_scope_merged, result.scopeCount)
                    upCountText()
                    renderEmptyState()
                }
        }
    }

    /** 说明条「全部」小胶囊（主色浅底 + 主色字） */
    private val tagBg by lazy {
        GradientDrawable().apply {
            cornerRadius = 999f * resources.displayMetrics.density
            setColor(ColorUtils.setAlphaComponent(primaryColor, 0x1F))
        }
    }

    /** 说明条右侧：共 N 本 · 更新于 MM-dd HH:mm；刷新中显示「更新中…」 */
    private fun upCountText() {
        if (view == null) return
        val count = lastResult?.books?.size ?: return
        binding.tvCount.text = when {
            refreshingState -> getString(R.string.rank_count_refreshing, count)
            else -> {
                val label = updateTimeLabel(RankRepository.lastRefreshTime())
                if (label.isEmpty()) getString(R.string.rank_count, count)
                else getString(R.string.rank_count_time, count, label)
            }
        }
    }

    /** 今天只显示 HH:mm，跨天显示 MM-dd HH:mm；0 表示尚未成功刷新 */
    private fun updateTimeLabel(time: Long): String {
        if (time <= 0L) return ""
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val sameDay = dayFormat.format(Date(time)) == dayFormat.format(Date())
        val format = SimpleDateFormat(if (sameDay) "HH:mm" else "MM-dd HH:mm", Locale.CHINA)
        return format.format(Date(time))
    }

    private fun renderEmptyState() {
        val result = lastResult ?: return
        if (view == null) return
        val empty = result.books.isEmpty()
        binding.llEmpty.isVisible = empty
        if (!empty) return
        binding.btnEmptyReset.isVisible = !result.noCategory && result.total > 0 &&
            RankFilter.hasActiveCondition(viewModel.filterState.value)
        binding.tvEmpty.text = when {
            result.noCategory -> getString(R.string.rank_categories_empty)
            result.total == 0 && refreshingState && progressState.second > 0 ->
                getString(R.string.rank_refreshing_progress, progressState.first, progressState.second)
            result.total == 0 -> getString(R.string.rank_empty)
            else -> getString(R.string.rank_filter_empty)
        }
    }

    private fun observeRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    RankRepository.refreshing.collect { refreshing ->
                        refreshingState = refreshing
                        binding.refreshLayout.isRefreshing = refreshing
                        upRefreshIcon(refreshing)
                        upCountText()
                        renderEmptyState()
                    }
                }
                launch {
                    RankRepository.progress.collect { progress ->
                        progressState = progress
                        renderEmptyState()
                    }
                }
                launch {
                    RankRepository.events.collect { message ->
                        context?.toastOnUi(message)
                    }
                }
            }
        }
    }

    private fun filterButtonText(titleRes: Int, value: String): String {
        val label = value.ifEmpty { getString(R.string.rank_filter_all) }
        return getString(R.string.rank_filter_button, getString(titleRes), label)
    }

    private fun filterWordText(state: RankFilterState): String {
        val label = RankFilter.wordLabel(state).ifEmpty { getString(R.string.rank_filter_all) }
        return getString(R.string.rank_filter_word_input, label)
    }

    private fun filterRatingText(state: RankFilterState): String {
        val label = RankFilter.ratingLabel(state).ifEmpty { getString(R.string.rank_filter_all) }
        return getString(R.string.rank_filter_rating_input, label)
    }

    private fun statusLabel(state: RankFilterState): String = when (state.status) {
        "ongoing" -> getString(R.string.rank_status_ongoing)
        "done" -> getString(R.string.rank_status_done)
        else -> getString(R.string.rank_status_all)
    }

    private fun upFilterButtons() {
        val state = viewModel.filterState.value
        val primary = requireContext().primaryColor
        val normal = requireContext().getCompatColor(R.color.secondaryText)
        binding.run {
            if (!etFilterWord.hasFocus()) {
                updatingFilterText = true
                etFilterWord.setText(filterWordText(state))
                updatingFilterText = false
            }
            val wordActive = etFilterWord.hasFocus() ||
                state.wordMin.isNotEmpty() || state.wordMax.isNotEmpty()
            etFilterWord.setTextColor(if (wordActive) primary else normal)
            etFilterWord.setTypeface(null, if (wordActive) Typeface.BOLD else Typeface.NORMAL)
            setChipBg(etFilterWord, wordActive)
            fitChipTextSize(etFilterWord)
            if (!etFilterRating.hasFocus()) {
                updatingFilterText = true
                etFilterRating.setText(filterRatingText(state))
                updatingFilterText = false
            }
            val ratingActive = etFilterRating.hasFocus() || state.ratingMin.isNotEmpty()
            etFilterRating.setTextColor(if (ratingActive) primary else normal)
            etFilterRating.setTypeface(null, if (ratingActive) Typeface.BOLD else Typeface.NORMAL)
            setChipBg(etFilterRating, ratingActive)
            fitChipTextSize(etFilterRating)
            val statusActive = state.status.isNotEmpty()
            tvFilterStatus.text = filterButtonText(R.string.rank_filter_status, statusLabel(state))
            tvFilterStatus.setTextColor(if (statusActive) primary else normal)
            tvFilterStatus.setTypeface(null, if (statusActive) Typeface.BOLD else Typeface.NORMAL)
            setChipBg(tvFilterStatus, statusActive)
            fitChipTextSize(tvFilterStatus)
            upStatusOptions()
        }
    }

    /**
     * 胶囊背景（InsetDrawable）会以其 inset 覆盖 View 的 padding，导致 XML 里的垂直补正失效；
     * 每次换背景后重设 padding：上 5dp、下 0，把文字墨迹的视觉中心下移约 2.5dp 与胶囊中心对齐。
     */
    private fun setChipBg(view: TextView, active: Boolean) {
        view.background = chipBg(active)
        val top = (5f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        view.setPadding(0, top, 0, 0)
    }

    /**
     * 胶囊内文本按可用宽度缩字号（上限 12sp、下限 8sp）：非滚动 EditText 文本超宽会折行，
     * 折行后 gravity=center 失效、文字偏上并被裁切；缩到单行内才能水平垂直居中。
     */
    private fun fitChipTextSize(view: TextView) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, spToPx(12f))
        val avail = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
        if (avail <= 0) return
        val text = view.text ?: return
        if (text.isEmpty()) return
        val limit = avail * 0.97f
        val measured = view.paint.measureText(text, 0, text.length)
        if (measured > limit) {
            val target = (view.textSize * limit / measured).coerceAtLeast(spToPx(8f))
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, target)
        }
    }

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

    /** 状态筛选就地三态胶囊（替代系统 selector 列表对话框） */
    private fun openStatusFilter() {
        binding.llStatusOptions.isVisible = !binding.llStatusOptions.isVisible
        upStatusOptions()
    }

    private fun upStatusOptions() {
        val state = viewModel.filterState.value
        val primary = requireContext().primaryColor
        val normal = requireContext().getCompatColor(R.color.secondaryText)
        binding.run {
            listOf(
                tvStatusAll to "", tvStatusOngoing to "ongoing", tvStatusDone to "done"
            ).forEach { (view, key) ->
                val active = state.status == key
                setChipBg(view, active)
                view.setTextColor(if (active) primary else normal)
                view.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }

    /** 点条目：书架已有（书名+作者匹配）直接打开阅读/音频页，否则带来源关键词跳搜索 */
    override fun showBookInfo(item: RankBookWithMeta) {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val shelfBook = withContext(Dispatchers.IO) {
                appDb.bookDao.getBook(item.book.title, item.book.author)
            }
            if (shelfBook != null) {
                ctx.startActivityForBook(shelfBook) {
                    putExtra("inBookshelf", true)
                }
            } else {
                SearchActivity.start(ctx, RankSources.current().searchKeyword(item.book))
            }
        }
    }

    override fun toggleFollow(item: RankBookWithMeta) {
        val followed = RankFollows.toggle(item.book.bookId)
        context?.toastOnUi(
            getString(
                if (followed) R.string.rank_follow_done else R.string.rank_unfollow_done,
                item.book.title
            )
        )
        adapter.notifyFollowChanged(item.book.bookId)
    }

    /** 点「拉黑」或长按直接拉黑（不弹确认框，与网页端一致），随后提供撤销 */
    override fun blockBook(item: RankBookWithMeta) {
        viewLifecycleOwner.lifecycleScope.launch {
            val blocked = RankBlocked(
                bookId = item.book.bookId,
                title = item.book.title,
                author = item.book.author,
                blockedTime = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) {
                appDb.rankBlockedDao.insert(blocked)
            }
            showBlockedUndo(blocked)
        }
    }

    /** 拉黑后提供撤销（Snackbar 动作；页面已销毁时退化为 toast） */
    private fun showBlockedUndo(blocked: RankBlocked) {
        val ctx = context ?: return
        val root = view ?: run {
            ctx.toastOnUi(R.string.rank_blocked_done)
            return
        }
        Snackbar.make(root, ctx.getString(R.string.rank_blocked_done), Snackbar.LENGTH_LONG)
            .setActionTextColor(ctx.primaryColor)
            .setAction(R.string.rank_undo) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        appDb.rankBlockedDao.delete(blocked.bookId)
                    }
                }
            }
            .show()
    }

    companion object {
        private const val AUTO_SAVE_DELAY_MS = 300L
    }
}
