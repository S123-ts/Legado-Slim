package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.dialog.ReaderBottomSheetDialogFragment

class ReadAloudControlsDialog : ReaderBottomSheetDialogFragment(R.layout.dialog_pref_sheet) {
    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        if (childFragmentManager.findFragmentByTag("controls") == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.pref_container, ControlsPreferenceFragment(), "controls").commit()
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? BaseReadBookActivity)?.closeReaderPanel(this)
    }

    class ControlsPreferenceFragment : PreferenceFragment() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_config_aloud_controls, rootKey)
        }

        override fun onPreferenceTreeClick(preference: Preference): Boolean {
            when (preference.key) {
                PreferKey.readAloudControlsRealtime -> {
                    (activity as? ReadBookActivity)?.showReadAloudControls()
                }
                "readAloudControlsReset" -> {
                    (activity as? ReadBookActivity)?.resetReadAloudControlsPosition()
                    // 对话框开着时浮条被让位，关掉它回到菜单才能看到位置已复位
                    (parentFragment as? DialogFragment)?.dismiss()
                    return true
                }
            }
            return super.onPreferenceTreeClick(preference)
        }
    }
}
