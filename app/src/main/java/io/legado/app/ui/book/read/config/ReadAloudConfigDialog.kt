package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import io.legado.app.R
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.widget.dialog.ReaderBottomSheetDialogFragment

/**
 * 朗读设置底部面板：通用 BottomSheet 壳内嵌 [AloudConfigFragment]。
 */
class ReadAloudConfigDialog : ReaderBottomSheetDialogFragment(R.layout.dialog_pref_sheet) {
    private val readAloudPreferTag = "readAloudPreferTag"

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        var preferenceFragment = childFragmentManager.findFragmentByTag(readAloudPreferTag)
        if (preferenceFragment == null) preferenceFragment = AloudConfigFragment()
        childFragmentManager.beginTransaction()
            .replace(R.id.pref_container, preferenceFragment, readAloudPreferTag)
            .commit()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? BaseReadBookActivity)?.closeReaderPanel(this)
    }

}
