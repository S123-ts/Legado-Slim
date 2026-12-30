package io.legado.app.ui.book.read.config

import android.os.Bundle
import android.view.View
import androidx.preference.ListPreference
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.IntentHelp
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadAloud
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity

/**
 * 听书常用设置。朗读设置面板与设置页「阅读与听书」共用，
 * 完整分组在 [AloudAdvancedConfigFragment]。
 */
class AloudConfigFragment : PreferenceFragment(), SpeakEngineDialog.CallBack {

    private val speakEngineSummary: String
        get() = ReadAloud.getEngineName(requireContext())

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_aloud)
        upSpeakEngineSummary()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (activity is ConfigActivity) {
            activity?.setTitle(R.string.aloud_setting)
        }
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            PreferKey.ttsEngine -> showDialogFragment(SpeakEngineDialog())
            "sysTtsConfig" -> IntentHelp.openTTSSetting()
            "readAloudControls" -> {
                val readerHost = activity as? BaseReadBookActivity
                if (readerHost != null) {
                    readerHost.openReaderPanel(ReadAloudControlsDialog())
                } else {
                    showDialogFragment(ReadAloudControlsDialog())
                }
            }

            "aloudAdvanced" -> openAdvanced()
        }
        return super.onPreferenceTreeClick(preference)
    }

    private fun openAdvanced() {
        val act = activity
        if (act is ConfigActivity) {
            act.replaceFragment<AloudAdvancedConfigFragment>(ConfigTag.ALOUD_ADVANCED_CONFIG)
        } else {
            startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.ALOUD_ADVANCED_CONFIG)
            }
        }
    }

    private fun upPreferenceSummary(preference: Preference?, value: String) {
        when (preference) {
            is ListPreference -> {
                val index = preference.findIndexOfValue(value)
                preference.summary = if (index >= 0) preference.entries[index] else null
            }

            else -> {
                preference?.summary = value
            }
        }
    }

    override fun upSpeakEngineSummary() {
        upPreferenceSummary(
            findPreference(PreferKey.ttsEngine),
            speakEngineSummary
        )
    }
}
