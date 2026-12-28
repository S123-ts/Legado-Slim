package io.legado.app.ui.config

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.IntentAction
import io.legado.app.databinding.DialogReaderWebBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readerweb.ReaderWebState
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.service.ReaderWebService
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.startService
import io.legado.app.utils.stopService
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.views.onClick
import java.util.Locale

class ReaderWebDialog : BaseDialogFragment(R.layout.dialog_reader_web) {

    private val binding by viewBinding(DialogReaderWebBinding::bind)
    private var currentLink: String? = null
    private var currentPassword: String? = null
    private var lastRenderKey: String? = null
    private var lastDotRunning: Boolean? = null

    override fun onStart() {
        super.onStart()
        dialog?.window?.setBackgroundDrawableResource(R.color.transparent)
        setLayout(0.92f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        // 每次打开弹窗都刷新访问密码，旧密码立即失效
        ReaderWebState.refreshPassword()
        // 圆角卡片由 ll_card 自己绘制，根容器保持透明，避免直角底色盖住卡片圆角；墨水屏保留边框
        if (!AppConfig.isEInkMode) {
            binding.root.setBackgroundColor(Color.TRANSPARENT)
        }
        applyThemeColors()
        binding.ivClose.onClick { dismiss() }
        binding.tvClose.onClick { dismiss() }
        binding.tvCopy.onClick {
            val link = currentLink ?: return@onClick
            requireContext().sendToClip(link)
            toastOnUi(R.string.reader_web_link_copied)
        }
        binding.tvCopyPassword.onClick {
            val password = currentPassword ?: return@onClick
            requireContext().sendToClip(password)
            toastOnUi(R.string.reader_web_password_copied)
        }
        binding.tvRefreshPassword.onClick {
            ReaderWebState.refreshPassword()
            refresh()
        }
        binding.cbOnlyLoggedIn.setOnUserCheckedChangeListener { checked ->
            ReaderWebState.setOnlyLoggedIn(checked)
        }
        binding.tvUnban.onClick {
            ReaderWebState.clearAllAuthFailures()
            refresh()
        }
        binding.tvToggle.onClick {
            val context = requireContext()
            val status = ReaderWebState.status
            if (status == ReaderWebState.Status.RUNNING || status == ReaderWebState.Status.STARTING) {
                context.stopService<ReaderWebService>()
                ReaderWebState.markStopped()
                lastRenderKey = null
                refresh()
            } else {
                runCatching {
                    context.startService<ReaderWebService> { action = IntentAction.start }
                }.onFailure {
                    toastOnUi(it.localizedMessage ?: "启动失败")
                }
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(500)
            }
        }
    }

    /** 卡片、值框与文字跟随当前主题底色，避免自定义主题下与背景割裂。 */
    private fun applyThemeColors() {
        val context = requireContext()
        val bg = context.backgroundColor
        val primary = context.getPrimaryTextColor(ColorUtils.isColorLight(bg))
        val secondary = ColorUtils.withAlpha(primary, .72f)
        val valueBg = ColorUtils.withAlpha(primary, .06f)
        tintShape(binding.llCard, bg)
        tintShape(binding.llLinkValue, valueBg)
        tintShape(binding.llPasswordValue, valueBg)
        tintShape(binding.tvClose, ColorUtils.withAlpha(primary, .08f))
        binding.tvTitle.setTextColor(primary)
        binding.ivClose.setColorFilter(primary)
        binding.tvStatus.setTextColor(secondary)
        binding.tvLinkLabel.setTextColor(secondary)
        binding.tvPasswordLabel.setTextColor(secondary)
        binding.tvPasswordExpire.setTextColor(secondary)
        binding.tvBanned.setTextColor(secondary)
        binding.tvLink.setTextColor(primary)
        binding.tvPassword.setTextColor(primary)
        binding.cbOnlyLoggedIn.setTextColor(primary)
    }

    /** 圆角 shape 背景着色；mutate 后写回，避免共享 constant state 时只改了副本。 */
    private fun tintShape(view: View, color: Int) {
        val background = view.background?.mutate() as? GradientDrawable ?: return
        background.setColor(color)
        view.background = background
    }

    private fun refresh() {
        if (!isAdded) return
        val status = ReaderWebState.status
        val link = if (status == ReaderWebState.Status.RUNNING) {
            ReaderWebState.urls().firstOrNull()
        } else {
            null
        }
        val password = ReaderWebState.currentPassword()
        val hasLink = link != null
        val renderKey = "$status|${ReaderWebState.lastError}|$link|$password"
        if (renderKey != lastRenderKey) {
            lastRenderKey = renderKey
            currentLink = link
            currentPassword = password
            binding.tvStatus.text = when (status) {
                ReaderWebState.Status.RUNNING -> {
                    if (!hasLink) getString(R.string.reader_web_no_network)
                    else getString(R.string.reader_web_running)
                }

                ReaderWebState.Status.STARTING -> getString(R.string.reader_web_starting)
                ReaderWebState.Status.FAILED -> {
                    getString(R.string.reader_web_failed, ReaderWebState.lastError.orEmpty())
                }

                ReaderWebState.Status.STOPPED -> getString(R.string.reader_web_stopped)
            }
            binding.tvLinkLabel.isVisible = hasLink
            binding.llLinkValue.isVisible = hasLink
            binding.tvLink.isVisible = hasLink
            binding.tvLink.text = link.orEmpty()
            binding.tvCopy.isVisible = hasLink
            binding.tvToggle.setText(
                if (status == ReaderWebState.Status.RUNNING || status == ReaderWebState.Status.STARTING) {
                    R.string.stop
                } else {
                    R.string.reader_web_start
                }
            )
        }
        val running = status == ReaderWebState.Status.RUNNING && hasLink
        if (lastDotRunning != running) {
            lastDotRunning = running
            binding.dotStatus.backgroundTintList = ColorStateList.valueOf(
                if (running) accentColor else secondaryTextColor,
            )
        }
        val showPassword = hasLink
        binding.tvPasswordLabel.isVisible = showPassword
        binding.llPasswordValue.isVisible = showPassword
        binding.tvPassword.isVisible = showPassword
        binding.tvPasswordExpire.isVisible = showPassword
        binding.tvCopyPassword.isVisible = showPassword
        binding.tvRefreshPassword.isVisible = showPassword
        if (showPassword) {
            val passwordText = password.orEmpty()
            if (binding.tvPassword.text.toString() != passwordText) {
                binding.tvPassword.text = passwordText
            }
            val expireText = getString(
                R.string.reader_web_expires_in,
                formatRemaining(ReaderWebState.passwordRemainingMs()),
            )
            if (binding.tvPasswordExpire.text.toString() != expireText) {
                binding.tvPasswordExpire.text = expireText
            }
        }
        val onlyLoggedIn = ReaderWebState.isOnlyLoggedIn()
        if (binding.cbOnlyLoggedIn.isChecked != onlyLoggedIn) {
            binding.cbOnlyLoggedIn.isChecked = onlyLoggedIn
        }
        val bannedCount = ReaderWebState.bannedIpCount()
        binding.rowBanned.isVisible = bannedCount > 0
        if (bannedCount > 0) {
            binding.tvBanned.text = getString(R.string.reader_web_banned_ips, bannedCount)
        }
    }

    private fun formatRemaining(ms: Long): String {
        val totalSeconds = ((ms + 999) / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }
}
