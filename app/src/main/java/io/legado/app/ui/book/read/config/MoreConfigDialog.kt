package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import io.legado.app.R
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.widget.dialog.ReaderBottomSheetDialogFragment

/**
 * 阅读页「更多设置」底部面板：通用 BottomSheet 壳（可拖关、最高 85%）内嵌常用 [ReadConfigFragment]，
 * 完整分组经面板内「全部阅读设置」进入 [ReadAdvancedConfigFragment]。
 */
class MoreConfigDialog : ReaderBottomSheetDialogFragment(R.layout.dialog_pref_sheet) {
    private val readPreferTag = "readPreferenceFragment"

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        var preferenceFragment = childFragmentManager.findFragmentByTag(readPreferTag)
        if (preferenceFragment == null) preferenceFragment = ReadConfigFragment()
        childFragmentManager.beginTransaction()
            .replace(R.id.pref_container, preferenceFragment, readPreferTag)
            .commit()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? BaseReadBookActivity)?.closeReaderPanel(this)
    }

}
