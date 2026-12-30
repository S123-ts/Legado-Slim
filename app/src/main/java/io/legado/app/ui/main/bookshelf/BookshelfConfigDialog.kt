package io.legado.app.ui.main.bookshelf

import android.os.Bundle
import android.view.View
import androidx.core.view.indices
import io.legado.app.R
import io.legado.app.databinding.DialogBookshelfConfigBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.ui.widget.dialog.AppBottomSheetDialogFragment
import io.legado.app.utils.checkByIndex
import io.legado.app.utils.getCheckedIndex
import io.legado.app.utils.viewbindingdelegate.viewBinding

/** 书架布局与显示项设置面板。 */
class BookshelfConfigDialog : AppBottomSheetDialogFragment(R.layout.dialog_bookshelf_config) {

    interface CallBack {
        fun applyBookshelfConfig(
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
        )
    }

    private val binding by viewBinding(DialogBookshelfConfigBinding::bind)
    private val callBack get() = (parentFragment as? CallBack) ?: (activity as? CallBack)
    override val heightRatio: Float = 0.75f
    private var bookshelfLayout = 0
    private var bookshelfSort = 0
    private var showBookname = 0
    private var readProgressMode = 0

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        bookshelfLayout = AppConfig.bookshelfLayout
        bookshelfSort = AppConfig.bookshelfSort
        showBookname = AppConfig.showBookname
        readProgressMode = AppConfig.bookshelfReadProgressMode
        binding.tvCancel.setTextColor(ThemeStore.textColorPrimary(requireContext()))
        binding.tvOk.setTextColor(requireContext().accentTextColor)
        binding.apply {
            if (bookshelfSort !in rgSort.indices) {
                bookshelfSort = 0
                AppConfig.bookshelfSort = 0
            }
            if (showBookname !in rgbLayout.indices) {
                showBookname = 0
                AppConfig.showBookname = 0
            }
            if (readProgressMode !in 0..<spReadProgress.count) {
                readProgressMode = 1
                AppConfig.bookshelfReadProgressMode = readProgressMode
            }
            spReadProgress.setSelection(readProgressMode)
            swShowUnread.isChecked = AppConfig.showUnread
            swShowLastUpdateTime.isChecked = AppConfig.showLastUpdateTime
            swShowWaitUpBooks.isChecked = AppConfig.showWaitUpCount
            swShowBookshelfFastScroller.isChecked = AppConfig.showBookshelfFastScroller
            swShowRecentReading.isChecked = AppConfig.showBookshelfRecentReading
            swShowBookshelfStats.isChecked = AppConfig.showBookshelfStats
            rgLayout.checkByIndex(if (bookshelfLayout >= 2) 1 else 0)
            rgbLayout.checkByIndex(showBookname)
            if (bookshelfLayout < 2) {
                bookNameChoice.visibility = View.GONE
            }
            rgLayout.setOnCheckedChangeListener { group, _ ->
                val index = group.getCheckedIndex()
                bookNameChoice.visibility = if (index > 0) View.VISIBLE else View.GONE
            }
            rgSort.checkByIndex(bookshelfSort)
            margin.progress = AppConfig.bookshelfMargin
        }
        binding.tvCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.tvOk.setOnClickListener {
            binding.apply {
                callBack?.applyBookshelfConfig(
                    layout = if (rgLayout.getCheckedIndex() == 0) 0 else 3,
                    sort = rgSort.getCheckedIndex(),
                    showBookname = rgbLayout.getCheckedIndex(),
                    readProgressMode = spReadProgress.selectedItemPosition,
                    margin = margin.progress,
                    showUnread = swShowUnread.isChecked,
                    showLastUpdateTime = swShowLastUpdateTime.isChecked,
                    showWaitUpCount = swShowWaitUpBooks.isChecked,
                    showFastScroller = swShowBookshelfFastScroller.isChecked,
                    showRecentReading = swShowRecentReading.isChecked,
                    showStats = swShowBookshelfStats.isChecked,
                )
            }
            dismissAllowingStateLoss()
        }
    }
}
