package io.legado.app.ui.book.read.config

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.prefs.SwitchPreference
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.readaloud.GlobalReadAloudBar
import io.legado.app.utils.postEvent
import io.legado.app.utils.setEdgeEffectColor

/**
 * 听书高级设置：焦点/通话暂停、唤醒锁、媒体键与按页朗读。
 */
class AloudAdvancedConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_aloud_advanced)
        findPreference<SwitchPreference>(PreferKey.pauseReadAloudWhilePhoneCalls)?.let {
            it.isEnabled = AppConfig.ignoreAudioFocus
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (activity is ConfigActivity) {
            activity?.setTitle(R.string.aloud_advanced_settings)
        }
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(
        sharedPreferences: SharedPreferences?,
        key: String?
    ) {
        when (key) {
            PreferKey.readAloudByPage, PreferKey.streamReadAloudAudio -> {
                if (BaseReadAloudService.isRun) {
                    postEvent(EventBus.MEDIA_BUTTON, false)
                }
            }

            PreferKey.ignoreAudioFocus -> {
                findPreference<SwitchPreference>(PreferKey.pauseReadAloudWhilePhoneCalls)?.let {
                    it.isEnabled = AppConfig.ignoreAudioFocus
                }
            }

            // 显示/隐藏全局朗读悬浮球：当前设置页即时刷新
            PreferKey.globalReadAloudBallShow -> {
                (activity as? AppCompatActivity)?.let { GlobalReadAloudBar.refresh(it) }
            }
        }
    }

}
