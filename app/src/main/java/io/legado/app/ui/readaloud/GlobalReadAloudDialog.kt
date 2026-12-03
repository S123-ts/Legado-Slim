package io.legado.app.ui.readaloud

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.ReadAloudConfigDialog
import io.legado.app.ui.book.read.config.SpeakEngineDialog
import io.legado.app.ui.widget.dialog.SleepTimerDialog
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.observeEvent
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 脱离阅读页的朗读控制面板，所有操作都作用于朗读服务本身，
 * 不依赖 ReadBookActivity，便于在书架、搜索等任意界面控制后台朗读。
 */
class GlobalReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud),
    SpeakEngineDialog.CallBack,
    SleepTimerDialog.CallBack {

    private val binding by viewBinding(DialogReadAloudBinding::bind)

    override fun onStart() {
        super.onStart()
        setLayout(0.9f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        // 阅读页专属入口在全局面板中隐藏，避免跳转到不存在的宿主回调
        binding.llMainMenu.isVisible = false
        binding.llCatalog.isVisible = false
        binding.llToBackstage.isVisible = false
        // 全局面板独有的出口：关掉悬浮球（下次开始朗读自动恢复）
        binding.llCloseBall.isVisible = true

        val bg = requireContext().bottomBackground
        val textColor = requireContext().getPrimaryTextColor(ColorUtils.isColorLight(bg))
        binding.run {
            rootView.setBackgroundColor(bg)
            tvPre.setTextColor(textColor)
            tvNext.setTextColor(textColor)
            ivPlayPrev.setColorFilter(textColor)
            ivPlayPause.setColorFilter(textColor)
            ivPlayNext.setColorFilter(textColor)
            ivStop.setColorFilter(textColor)
            ivTimer.setColorFilter(textColor)
            tvTimer.setTextColor(textColor)
            ivTtsSpeechReduce.setColorFilter(textColor)
            tvTtsSpeed.setTextColor(textColor)
            tvTtsSpeedValue.setTextColor(textColor)
            ivTtsSpeechAdd.setColorFilter(textColor)
            ivEngine.setColorFilter(textColor)
            tvEngineName.setTextColor(textColor)
            ivEngineArrow.setColorFilter(textColor)
            ivSetting.setColorFilter(textColor)
            tvSetting.setTextColor(textColor)
            ivCloseBall.setColorFilter(textColor)
            tvCloseBall.setTextColor(textColor)
            cbTtsFollowSys.setTextColor(textColor)
        }

        initData()
        initEvent()
    }

    private fun initData() = binding.run {
        upPlayState()
        upEngineName()
        upStopText()
        seekTtsSpeechRate.progress = AppConfig.ttsSpeechRate
        cbTtsFollowSys.isChecked = requireContext().getPrefBoolean("ttsFollowSys", true)
        upTtsSpeechRateEnabled(!cbTtsFollowSys.isChecked)
        upSeekTimer()
    }

    private fun initEvent() = binding.run {
        llSetting.setOnClickListener {
            ReadAloudConfigDialog().show(childFragmentManager, "readAloudConfigDialog")
        }
        llCloseBall.setOnClickListener {
            (requireActivity() as? AppCompatActivity)?.let { GlobalReadAloudBar.hide(it) }
            dismissAllowingStateLoss()
        }
        llEngine.setOnClickListener {
            SpeakEngineDialog().show(childFragmentManager, "speakEngineDialog")
        }
        ivStop.setOnClickListener {
            ReadAloud.stop(requireContext())
            dismissAllowingStateLoss()
        }
        ivPlayPause.setOnClickListener {
            if (!BaseReadAloudService.isRun) {
                // 服务已停止：没有章节上下文可续读，给出明确提示而不是静默无反应
                toastOnUi(getString(R.string.read_aloud_stopped_hint))
                return@setOnClickListener
            }
            if (BaseReadAloudService.pause) {
                ReadAloud.resume(requireContext())
            } else {
                ReadAloud.pause(requireContext())
            }
            upPlayState()
        }
        ivPlayPrev.setOnClickListener { ReadAloud.prevParagraph(requireContext()) }
        ivPlayNext.setOnClickListener { ReadAloud.nextParagraph(requireContext()) }
        tvPre.setOnClickListener { ReadAloud.prevChapter(requireContext()) }
        tvNext.setOnClickListener { ReadAloud.nextChapter(requireContext()) }
        cbTtsFollowSys.setOnCheckedChangeListener { _, isChecked ->
            AppConfig.ttsFlowSys = isChecked
            upTtsSpeechRateEnabled(!isChecked)
            upTtsSpeechRate()
        }
        ivTtsSpeechReduce.setOnClickListener {
            seekTtsSpeechRate.progress = AppConfig.ttsSpeechRate - 1
            AppConfig.ttsSpeechRate -= 1
            upTtsSpeechRate()
        }
        ivTtsSpeechAdd.setOnClickListener {
            seekTtsSpeechRate.progress = AppConfig.ttsSpeechRate + 1
            AppConfig.ttsSpeechRate += 1
            upTtsSpeechRate()
        }
        ivTimer.setOnClickListener {
            AppConfig.ttsTimer = seekTimer.progress
            toastOnUi("保存设定时间成功！")
        }
        tvTimer.setOnClickListener {
            showDialogFragment(
                SleepTimerDialog.newInstance(
                    BaseReadAloudService.timeMinute,
                    BaseReadAloudService.chapterToStop,
                )
            )
        }
        seekTtsSpeechRate.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                upTtsSpeechRateText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                AppConfig.ttsSpeechRate = seekBar.progress
                upTtsSpeechRate()
            }
        })
        seekTimer.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) upTimerText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                ReadAloud.setTimer(requireContext(), seekBar.progress)
            }
        })
    }

    private fun upPlayState() {
        val playing = !BaseReadAloudService.pause
        binding.ivPlayPause.setImageResource(
            if (playing) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp,
        )
        binding.ivPlayPause.contentDescription = getString(
            if (playing) R.string.pause else R.string.audio_play,
        )
    }

    private fun upEngineName() {
        binding.tvEngineName.text = ReadAloud.getEngineName(requireContext())
    }

    private fun upStopText() {
        binding.tvTimer.text = when {
            BaseReadAloudService.chapterToStop > 0 -> getString(
                R.string.sleep_timer_chapters,
                BaseReadAloudService.chapterToStop,
            )

            BaseReadAloudService.timeMinute > 0 -> getString(
                R.string.timer_m,
                BaseReadAloudService.timeMinute,
            )

            else -> getString(R.string.set_timer)
        }
    }

    private fun upSeekTimer() {
        binding.seekTimer.post {
            binding.seekTimer.progress = when {
                BaseReadAloudService.timeMinute > 0 -> BaseReadAloudService.timeMinute
                BaseReadAloudService.chapterToStop > 0 -> 0
                else -> AppConfig.ttsTimer
            }
        }
    }

    private fun upTtsSpeechRateEnabled(enabled: Boolean) {
        upTtsSpeechRateText(AppConfig.ttsSpeechRate)
        binding.tvTtsSpeedValue.isVisible = enabled
        binding.seekTtsSpeechRate.isEnabled = enabled
        binding.ivTtsSpeechReduce.isEnabled = enabled
        binding.ivTtsSpeechAdd.isEnabled = enabled
    }

    @SuppressLint("SetTextI18n")
    private fun upTtsSpeechRateText(value: Int) {
        binding.tvTtsSpeedValue.text = ((value + 5) / 10f).toString()
    }

    private fun upTimerText(timeMinute: Int) {
        binding.tvTimer.text = getString(R.string.timer_m, timeMinute.coerceAtLeast(0))
    }

    private fun upTtsSpeechRate() {
        ReadAloud.upTtsSpeechRate(requireContext())
        if (!BaseReadAloudService.pause) {
            ReadAloud.pause(requireContext())
            ReadAloud.resume(requireContext())
        }
    }

    override fun upSpeakEngineSummary() = upEngineName()

    override fun onSleepTimerMinute(minute: Int) = ReadAloud.setTimer(requireContext(), minute)

    override fun onSleepTimerChapter(count: Int) = ReadAloud.setChapterStop(requireContext(), count)

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { upPlayState() }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) {
            binding.seekTimer.progress = it
            upStopText()
        }
        observeEvent<Int>(EventBus.READ_ALOUD_CHAPTER_STOP) {
            if (it > 0) binding.seekTimer.progress = 0
            upStopText()
        }
    }
}
