package io.legado.app.ui.main.bookshelf.shelf

import android.os.Bundle
import android.view.View
import io.legado.app.R
import io.legado.app.databinding.DialogBookshelfBookActionBinding
import io.legado.app.lib.theme.errorTextColor
import io.legado.app.ui.widget.dialog.AppBottomSheetDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 书架书籍长按操作面板：置顶/取消置顶、加入书组、移出书组、换源、缓存、多选、书架管理、删除、书籍信息。
 * 走 App 底部滑出统一壳；通过 parentFragment 回调宿主 Fragment 执行具体操作。
 */
class BookshelfBookActionSheet() :
    AppBottomSheetDialogFragment(R.layout.dialog_bookshelf_book_action) {

    enum class Action {
        TOGGLE_TOP,
        ADD_TO_COLLECTION,
        REMOVE_FROM_COLLECTION,
        CHANGE_SOURCE,
        CACHE,
        SORT,
        MULTI_SELECT,
        MANAGE,
        DELETE,
        BOOK_INFO,
    }

    interface CallBack {
        fun onBookAction(action: Action, bookUrl: String)
    }

    private val binding by viewBinding(DialogBookshelfBookActionBinding::bind)

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val host = parentFragment as? CallBack
        val args = arguments
        if (host == null || args == null) {
            dismissAllowingStateLoss()
            return
        }
        val bookUrl = args.getString(ARG_BOOK_URL).orEmpty()
        val isTop = args.getBoolean(ARG_BOOK_TOP, false)
        val isAudio = args.getBoolean(ARG_BOOK_AUDIO, false)
        val canSort = args.getBoolean(ARG_CAN_SORT, false)
        binding.tvBookName.text = args.getString(ARG_BOOK_NAME).orEmpty()
        binding.tvDelete.setTextColor(requireContext().errorTextColor)
        binding.tvTop.text = getString(if (isTop) R.string.cancel_top else R.string.to_top)
        if (isAudio) binding.tvCache.visibility = View.GONE
        if (!canSort) binding.tvSort.visibility = View.GONE
        binding.tvTop.setOnClickListener { dispatch(host, Action.TOGGLE_TOP, bookUrl) }
        binding.tvAddToCollection.setOnClickListener {
            dispatch(host, Action.ADD_TO_COLLECTION, bookUrl)
        }
        binding.tvRemoveFromCollection.setOnClickListener {
            dispatch(host, Action.REMOVE_FROM_COLLECTION, bookUrl)
        }
        binding.tvChangeSource.setOnClickListener {
            dispatch(host, Action.CHANGE_SOURCE, bookUrl)
        }
        binding.tvCache.setOnClickListener { dispatch(host, Action.CACHE, bookUrl) }
        binding.tvSort.setOnClickListener { dispatch(host, Action.SORT, bookUrl) }
        binding.tvMultiSelect.setOnClickListener {
            dispatch(host, Action.MULTI_SELECT, bookUrl)
        }
        binding.tvManage.setOnClickListener { dispatch(host, Action.MANAGE, bookUrl) }
        binding.tvDelete.setOnClickListener { dispatch(host, Action.DELETE, bookUrl) }
        binding.tvBookInfo.setOnClickListener { dispatch(host, Action.BOOK_INFO, bookUrl) }
    }

    private fun dispatch(host: CallBack, action: Action, bookUrl: String) {
        dismiss()
        host.onBookAction(action, bookUrl)
    }

    companion object {
        const val ARG_BOOK_URL = "bookUrl"
        const val ARG_BOOK_NAME = "bookName"
        const val ARG_BOOK_TOP = "bookTop"
        const val ARG_BOOK_AUDIO = "bookAudio"
        const val ARG_CAN_SORT = "canSort"
    }
}
