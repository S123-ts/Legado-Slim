package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.SeekBar
import androidx.core.view.get
import com.github.liuyueyi.quick.transfer.constants.TransType
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.DialogReadBookStyleBinding
import io.legado.app.databinding.ItemReadStyleBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.followSystemBrightness
import io.legado.app.ui.font.FontSelectDialog
import io.legado.app.ui.widget.dialog.ReaderBottomSheetDialogFragment
import io.legado.app.utils.ChineseUtils
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.getIndexById
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import splitties.views.onLongClick

class ReadStyleDialog : ReaderBottomSheetDialogFragment(R.layout.dialog_read_book_style),
    FontSelectDialog.CallBack {

    private val binding by viewBinding(DialogReadBookStyleBinding::bind)
    private val callBack get() = activity as? ReadBookActivity
    private lateinit var styleAdapter: StyleAdapter
    private var updatingPageAnim = false
    private var updatingTextSize = false

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        initView()
        initData()
        initViewEvent()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        ReadBookConfig.save()
        (activity as? BaseReadBookActivity)?.closeReaderPanel(this)
    }

    private fun initView() = binding.run {
        val bg = requireContext().bottomBackground
        val isLight = ColorUtils.isColorLight(bg)
        val textColor = requireContext().getPrimaryTextColor(isLight)
        tvPageAnim.setTextColor(textColor)
        tvBgTs.setTextColor(textColor)
        tvShareLayout.setTextColor(textColor)
        tvFollowSystem.setTextColor(textColor)
        tvFontDecrease.setTextColor(textColor)
        tvFontIncrease.setTextColor(textColor)
        tvFontSizeValue.setTextColor(textColor)
        tvAutoRead.setTextColor(textColor)
        tvMoreSetting.setTextColor(textColor)
        tvAdvancedToggle.setTextColor(textColor)
        sbBrightness.progress = AppConfig.readBrightness
        upFollowSystemUi()
        dsbTextSize.valueFormat = {
            (it + 5).toString()
        }
        dsbTextLetterSpacing.valueFormat = {
            ((it - 50) / 100f).toString()
        }
        dsbLineSize.valueFormat = { lineSpacingDisplayValue(it) }
        dsbParagraphSpacing.valueFormat = { (it / 10f).toString() }
        styleAdapter = StyleAdapter()
        rvStyle.adapter = styleAdapter
        styleAdapter.addFooterView {
            ItemReadStyleBinding.inflate(layoutInflater, it, false).apply {
                ivStyle.setPadding(6.dpToPx(), 6.dpToPx(), 6.dpToPx(), 6.dpToPx())
                ivStyle.setText(null)
                ivStyle.setColorFilter(textColor)
                ivStyle.borderColor = textColor
                ivStyle.setImageResource(R.drawable.ic_add)
                root.setOnClickListener {
                    ReadBookConfig.configList.add(ReadBookConfig.Config())
                    showBgTextConfig(ReadBookConfig.configList.lastIndex)
                }
            }
        }
    }

    private fun initData() {
        binding.cbShareLayout.isChecked = ReadBookConfig.shareLayout
        upView()
        styleAdapter.setItems(ReadBookConfig.configList)
    }

    private fun initViewEvent() = binding.run {
        chineseConverter.onChanged {
            ChineseUtils.unLoad(*TransType.entries.toTypedArray())
            postEvent(EventBus.UP_CONFIG, arrayListOf(5))
        }
        textFontWeightConverter.onChanged {
            postEvent(EventBus.UP_CONFIG, arrayListOf(8, 9, 6))
        }
        tvTextFont.setOnClickListener {
            showDialogFragment<FontSelectDialog>()
        }
        tvTextIndent.setOnClickListener {
            context?.selector(
                title = getString(R.string.text_indent),
                items = resources.getStringArray(R.array.indent).toList()
            ) { _, index ->
                ReadBookConfig.paragraphIndent = "　".repeat(index)
                postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
            }
        }
        tvPadding.setOnClickListener {
            (activity as? BaseReadBookActivity)?.openReaderPanel(PaddingConfigDialog())
        }
        tvTip.setOnClickListener {
            TipConfigDialog().show(childFragmentManager, "tipConfigDialog")
        }
        // 亮度：拖动写入窗口亮度并关闭随系统；「随系统」按钮在跟随/自定义间切换
        sbBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (followSystemBrightness(requireContext())) {
                    context?.putPrefBoolean(PreferKey.followSystemBrightness, false)
                    upFollowSystemUi()
                }
                applyBrightness(progress)
                AppConfig.readBrightness = progress
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        tvFollowSystem.setOnClickListener {
            val follow = !followSystemBrightness(requireContext())
            context?.putPrefBoolean(PreferKey.followSystemBrightness, follow)
            if (follow) {
                activity?.window?.let { window ->
                    val params = window.attributes
                    params.screenBrightness = BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = params
                }
            } else {
                applyBrightness(sbBrightness.progress)
            }
            upFollowSystemUi()
        }
        // 字号步进：单击 ±1、长按连调（同步 dsb_text_size，textSize = progress + 5，范围 5–100）
        bindStepRepeat(tvFontDecrease) { changeTextSize(-1) }
        bindStepRepeat(tvFontIncrease) { changeTextSize(1) }
        // 自动阅读 / 更多设置
        tvAutoRead.setOnClickListener {
            (activity as? BaseReadBookActivity)?.openReaderPanel(AutoReadDialog())
        }
        tvMoreSetting.setOnClickListener {
            (activity as? BaseReadBookActivity)?.openReaderPanel(MoreConfigDialog())
        }
        tvAdvancedToggle.setOnClickListener { toggleAdvanced() }
        rgPageAnim.setOnCheckedChangeListener { _, checkedId ->
            if (updatingPageAnim) return@setOnCheckedChangeListener
            ReadBook.book?.setPageAnim(-1)
            ReadBookConfig.pageAnim = binding.rgPageAnim.getIndexById(checkedId)
            callBack?.upPageAnim()
            ReadBook.loadContent(false)
        }
        cbShareLayout.onCheckedChangeListener = { _, isChecked ->
            val oldPageAnim = ReadBook.pageAnim()
            ReadBookConfig.shareLayout = isChecked
            if (ReadBook.pageAnim() != oldPageAnim) callBack?.upPageAnim()
            upView()
            postEvent(EventBus.UP_CONFIG, arrayListOf(1, 2, 5))
        }
        dsbTextSize.onChanged = {
            if (!updatingTextSize) {
                ReadBookConfig.textSize = it + 5
                tvFontSizeValue.text = ReadBookConfig.textSize.toString()
                postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
            }
        }
        dsbTextLetterSpacing.onChanged = {
            ReadBookConfig.letterSpacing = (it - 50) / 100f
            postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
        }
        dsbLineSize.onChanged = {
            ReadBookConfig.lineSpacingExtra = lineSpacingFromProgress(it)
            postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
        }
        dsbParagraphSpacing.onChanged = {
            ReadBookConfig.paragraphSpacing = it
            postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
        }
    }

    private fun applyBrightness(progress: Int) {
        val window = activity?.window ?: return
        val params = window.attributes
        params.screenBrightness = if (progress <= 0) 0.004f else progress / 255f
        window.attributes = params
    }

    private fun upFollowSystemUi() = binding.run {
        val follow = followSystemBrightness(requireContext())
        tvFollowSystem.isSelected = follow
        tvFollowSystem.alpha = if (follow) 1f else 0.6f
        sbBrightness.isEnabled = !follow
    }

    private fun changeTextSize(delta: Int) {
        val newSize = (ReadBookConfig.textSize + delta).coerceIn(5, 100)
        if (newSize == ReadBookConfig.textSize) return
        updatingTextSize = true
        ReadBookConfig.textSize = newSize
        binding.dsbTextSize.progress = newSize - 5
        updatingTextSize = false
        binding.tvFontSizeValue.text = newSize.toString()
        postEvent(EventBus.UP_CONFIG, arrayListOf(8, 5))
    }

    private fun bindStepRepeat(view: View, step: () -> Unit) {
        view.setOnClickListener { step() }
        view.setOnLongClickListener {
            view.post(object : Runnable {
                override fun run() {
                    if (!view.isPressed) return
                    step()
                    view.postDelayed(this, 120L)
                }
            })
            true
        }
    }

    private fun toggleAdvanced() = binding.run {
        val show = llAdvanced.visibility != View.VISIBLE
        llAdvanced.visibility = if (show) View.VISIBLE else View.GONE
        tvAdvancedToggle.setText(
            if (show) R.string.reader_style_less else R.string.reader_style_more
        )
    }

    private fun changeBgTextConfig(index: Int) {
        val oldIndex = ReadBookConfig.styleSelect
        if (index != oldIndex) {
            val oldPageAnim = ReadBook.pageAnim()
            ReadBookConfig.styleSelect = index
            if (ReadBook.pageAnim() != oldPageAnim) callBack?.upPageAnim()
            upView()
            styleAdapter.notifyItemChanged(oldIndex)
            styleAdapter.notifyItemChanged(index)
            postEvent(EventBus.UP_CONFIG, arrayListOf(1, 2, 5))
            if (AppConfig.readBarStyleFollowPage) {
                postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
            }
        }
    }

    private fun showBgTextConfig(index: Int): Boolean {
        dismissAllowingStateLoss()
        changeBgTextConfig(index)
        callBack?.showBgTextConfig()
        return true
    }

    private fun upView() = binding.run {
        textFontWeightConverter.upUi(ReadBookConfig.textBold)
        // 只回显选中预设，不重放单选回调；回调会在旧滚动页仍绑定时套用新内边距。
        updatingPageAnim = true
        try {
            ReadBook.pageAnim().let {
                if (it >= 0 && it < rgPageAnim.childCount) {
                    rgPageAnim.check(rgPageAnim[it].id)
                }
            }
        } finally {
            updatingPageAnim = false
        }
        ReadBookConfig.let {
            updatingTextSize = true
            dsbTextSize.progress = it.textSize - 5
            updatingTextSize = false
            tvFontSizeValue.text = it.textSize.toString()
            dsbTextLetterSpacing.progress = (it.letterSpacing * 100).toInt() + 50
            dsbLineSize.progress = lineSpacingToProgress(it.lineSpacingExtra)
            dsbParagraphSpacing.progress = it.paragraphSpacing
        }
    }

    override val curFontPath: String
        get() = ReadBookConfig.textFont

    override fun selectFont(path: String) {
        if (path != ReadBookConfig.textFont || path.isEmpty()) {
            ReadBookConfig.textFont = path
            postEvent(EventBus.UP_CONFIG, arrayListOf(2, 5))
        }
    }

    inner class StyleAdapter :
        RecyclerAdapter<ReadBookConfig.Config, ItemReadStyleBinding>(requireContext()) {

        override fun getViewBinding(parent: ViewGroup): ItemReadStyleBinding {
            return ItemReadStyleBinding.inflate(inflater, parent, false)
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemReadStyleBinding,
            item: ReadBookConfig.Config,
            payloads: MutableList<Any>
        ) {
            binding.apply {
                ivStyle.setText(item.name.ifBlank { "文字" })
                ivStyle.setTextColor(item.curTextColor())
                ivStyle.setImageDrawable(item.curBgDrawable(100, 150))
                if (ReadBookConfig.styleSelect == holder.layoutPosition) {
                    ivStyle.borderColor = accentColor
                    ivStyle.setTextBold(true)
                } else {
                    ivStyle.borderColor = item.curTextColor()
                    ivStyle.setTextBold(false)
                }
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemReadStyleBinding) {
            binding.apply {
                ivStyle.setOnClickListener {
                    if (ivStyle.isInView) {
                        changeBgTextConfig(holder.layoutPosition)
                    }
                }
                ivStyle.onLongClick(ivStyle.isInView) {
                    if (ivStyle.isInView) {
                        showBgTextConfig(holder.layoutPosition)
                    }
                }
            }
        }

    }
}

private const val LINE_SPACING_CONFIG_MIN = -10
private const val LINE_SPACING_CONFIG_MAX = 40
private const val LINE_SPACING_PROGRESS_OFFSET = 10

internal fun lineSpacingToProgress(value: Int): Int {
    return (value + LINE_SPACING_PROGRESS_OFFSET)
        .coerceIn(0, LINE_SPACING_CONFIG_MAX - LINE_SPACING_CONFIG_MIN)
}

internal fun lineSpacingFromProgress(progress: Int): Int {
    return (progress - LINE_SPACING_PROGRESS_OFFSET)
        .coerceIn(LINE_SPACING_CONFIG_MIN, LINE_SPACING_CONFIG_MAX)
}

internal fun lineSpacingDisplayValue(progress: Int): String {
    return ((lineSpacingFromProgress(progress) - 10) / 10f).toString()
}
