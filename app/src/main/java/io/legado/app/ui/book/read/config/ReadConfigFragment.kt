package io.legado.app.ui.book.read.config

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.IntentHelp
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadAloud
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.startActivity

/**
 * 阅读常用设置。阅读页「更多」面板与设置页「阅读与听书」共用，
 * 完整分组在 [ReadAdvancedConfigFragment]。
 */
open class ReadConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener,
    SpeakEngineDialog.CallBack {

    protected open val showAloud: Boolean get() = false
    protected open val pageTitleRes: Int get() = R.string.read_setting

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_read)
        if (showAloud) {
            addPreferencesFromResource(R.xml.pref_config_aloud)
            upSpeakEngineSummary()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (activity is ConfigActivity) {
            activity?.setTitle(pageTitleRes)
        }
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager
            .sharedPreferences
            ?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        preferenceManager
            .sharedPreferences
            ?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(
        sharedPreferences: SharedPreferences?,
        key: String?
    ) {
        val reader = activity as? ReadBookActivity
        val live = reader != null
        when (key) {
            PreferKey.hideStatusBar -> {
                ReadBookConfig.hideStatusBar = getPrefBoolean(PreferKey.hideStatusBar)
                ReadConfigReplay.dispatchUpConfig(live, 0, 2)
            }

            PreferKey.hideNavigationBar -> {
                ReadBookConfig.hideNavigationBar = getPrefBoolean(PreferKey.hideNavigationBar)
                ReadConfigReplay.dispatchUpConfig(live, 0, 2)
            }

            PreferKey.keepLight -> ReadConfigReplay.dispatchEvent(live, key)
            PreferKey.textSelectAble -> ReadConfigReplay.dispatchEvent(live, key)
            PreferKey.screenOrientation -> {
                if (reader != null) reader.setOrientation() else ReadConfigReplay.queueOrientation()
            }

            PreferKey.showReadTitleAddition -> {
                ReadConfigReplay.dispatchEvent(live, EventBus.UPDATE_READ_ACTION_BAR)
            }

            PreferKey.progressBarBehavior -> {
                ReadConfigReplay.dispatchEvent(live, EventBus.UP_SEEK_BAR)
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "clickRegionalConfig" -> {
                val readerHost = activity as? BaseReadBookActivity
                if (readerHost != null) {
                    readerHost.openReaderPanel(ClickActionConfigDialog())
                } else {
                    showDialogFragment<ClickActionConfigDialog>()
                }
            }

            "readAdvanced" -> openAdvanced()
            "aloudAdvanced" -> openAloudAdvanced()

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
        }
        return super.onPreferenceTreeClick(preference)
    }

    private fun openAdvanced() {
        val act = activity
        if (act is ConfigActivity) {
            act.replaceFragment<ReadAdvancedConfigFragment>(ConfigTag.READ_ADVANCED_CONFIG)
        } else {
            startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.READ_ADVANCED_CONFIG)
            }
        }
    }

    private fun openAloudAdvanced() {
        val act = activity
        if (act is ConfigActivity) {
            act.replaceFragment<AloudAdvancedConfigFragment>(ConfigTag.ALOUD_ADVANCED_CONFIG)
        } else {
            startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.ALOUD_ADVANCED_CONFIG)
            }
        }
    }

    override fun upSpeakEngineSummary() {
        val preference = findPreference<Preference>(PreferKey.ttsEngine) ?: return
        preference.summary = ReadAloud.getEngineName(requireContext())
    }

}
