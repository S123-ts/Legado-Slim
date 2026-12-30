package io.legado.app.ui.about

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.preference.Preference
import com.jeremyliao.liveeventbus.LiveEventBus
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.AppFreezeMonitor
import io.legado.app.help.CrashHandler
import io.legado.app.help.DispatchersMonitor
import io.legado.app.help.LogUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.model.CheckSource
import io.legado.app.ui.config.CheckSourceConfig
import io.legado.app.ui.config.DirectLinkUploadConfig
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.FileDoc
import io.legado.app.utils.LogUtils
import io.legado.app.utils.compress.ZipUtils
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.createFolderIfNotExist
import io.legado.app.utils.delete
import io.legado.app.utils.externalCache
import io.legado.app.utils.externalFiles
import io.legado.app.utils.find
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.list
import io.legado.app.utils.openInputStream
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.sendMail
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.delay
import splitties.init.appCtx
import java.io.File

class AboutFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.about)
        upDebugSummary(PreferKey.checkSource, CheckSource.summary)
        upDebugSummary(PreferKey.sourceEditMaxLine, AppConfig.sourceEditMaxLine.toString())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PreferKey.recordLog -> {
                AppConfig.recordLog = appCtx.getPrefBoolean(PreferKey.recordLog)
                LogUtils.upLevel()
                LogUtils.logDeviceInfo()
                LiveEventBus.config().enableLogger(AppConfig.recordLog)
                AppFreezeMonitor.init(appCtx)
                DispatchersMonitor.init()
            }

            PreferKey.checkSource -> listView.post {
                upDebugSummary(PreferKey.checkSource, CheckSource.summary)
            }

            PreferKey.sourceEditMaxLine -> {
                upDebugSummary(key, AppConfig.sourceEditMaxLine.toString())
            }
        }
    }

    private fun upDebugSummary(preferenceKey: String, value: String?) {
        val preference = findPreference<Preference>(preferenceKey) ?: return
        when (preferenceKey) {
            PreferKey.sourceEditMaxLine -> preference.summary =
                if (AppConfig.sourceEditMaxLine == Int.MAX_VALUE) {
                    getString(R.string.no_limit)
                } else {
                    getString(R.string.source_edit_max_line_summary, value)
                }

            else -> preference.summary = value
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.overScrollMode = View.OVER_SCROLL_NEVER
        // 调试分组默认隐藏，长按顶部应用卡切换显示
        findPreference<Preference>("debugCategory")?.isVisible = false
        requireActivity().findViewById<View>(R.id.ll_about)?.setOnLongClickListener {
            val debug = findPreference<Preference>("debugCategory") ?: return@setOnLongClickListener false
            debug.isVisible = !debug.isVisible
            true
        }
    }

    override fun onResume() {
        super.onResume()
        AppUpdatePreferences.refreshSummary(this)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (AppUpdatePreferences.onPreferenceClick(this, preference.key)) {
            return true
        }
        when (preference.key) {
            "mail" -> requireContext().sendMail(getString(R.string.email))
            "license" -> showMdFile(getString(R.string.license), "LICENSE.md")
            "disclaimer" -> showMdFile(getString(R.string.disclaimer), "disclaimer.md")
            "privacyPolicy" -> showMdFile(getString(R.string.privacy_policy), "privacyPolicy.md")
            "gzGzh" -> requireContext().sendToClip(getString(R.string.legado_gzh))
            "crashLog" -> showDialogFragment<CrashLogsDialog>()
            "saveLog" -> saveLog()
            "uploadLog" -> uploadLog()
            "createHeapDump" -> createHeapDump()
            PreferKey.sourceEditMaxLine -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.source_edit_text_max_line))
                .setMaxValue(Int.MAX_VALUE)
                .setMinValue(10)
                .setValue(AppConfig.sourceEditMaxLine)
                .show {
                    AppConfig.sourceEditMaxLine = it
                }

            PreferKey.checkSource -> showDialogFragment<CheckSourceConfig>()
            PreferKey.uploadRule -> showDialogFragment<DirectLinkUploadConfig>()
        }
        return super.onPreferenceTreeClick(preference)
    }

    private fun showMdFile(title: String, fileName: String) {
        val mdText = String(requireContext().assets.open(fileName).readBytes())
        showDialogFragment(TextDialog(title, mdText, TextDialog.Mode.MD))
    }

    private fun joinQQGroup(key: String): Boolean {
        val intent = Intent()
        intent.data =
            Uri.parse("mqqopensdkapi://bizAgent/qm/qr?url=http%3A%2F%2Fqm.qq.com%2Fcgi-bin%2Fqm%2Fqr%3Ffrom%3Dapp%26p%3Dandroid%26k%3D$key")
        // 此Flag可根据具体产品需要自定义，如设置，则在加群界面按返回，返回手Q主界面，不设置，按返回会返回到呼起产品界面
        // intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        kotlin.runCatching {
            startActivity(intent)
            return true
        }.onFailure {
            toastOnUi("添加失败,请手动添加")
        }
        return false
    }

    private fun logOutputDir(): FileDoc {
        val backupPath = AppConfig.backupPath
        return if (backupPath.isNullOrBlank()) {
            FileDoc.fromFile(appCtx.externalFiles)
        } else {
            FileDoc.fromUri(Uri.parse(backupPath), true)
        }
    }

    private fun logOutputLabel(): String =
        if (AppConfig.backupPath.isNullOrBlank()) "已保存至应用外部文件目录" else "已保存至备份目录"

    private fun saveLog() {
        Coroutine.async {
            if (!AppConfig.recordLog) {
                appCtx.toastOnUi("未开启日志记录，请长按顶部应用卡展开调试设置后打开记录日志")
                delay(3000)
            }
            val doc = logOutputDir()
            copyLogs(doc)
            copyHeapDump(doc)
            appCtx.toastOnUi(logOutputLabel())
        }.onError {
            AppLog.put("保存日志出错\n${it.localizedMessage}", it, true)
        }
    }

    /**
     * 内网日志上传：把崩溃日志和其他日志打包后传到内网电脑
     */
    private fun uploadLog() {
        val urlInput = DialogEditTextBinding.inflate(layoutInflater).apply {
            editView.setText(LogUpload.currentUrl())
        }
        alert(R.string.upload_log) {
            setMessage(getString(R.string.upload_log_hint))
            customView { urlInput.root }
            okButton {
                startUploadLog(urlInput.editView.text?.toString())
            }
            cancelButton()
        }
    }

    private fun startUploadLog(rawUrl: String?) {
        val url = LogUpload.normalizeUrl(rawUrl)
        if (url == null) {
            appCtx.toastOnUi("上传地址不对（仅支持内网/本机地址）：${rawUrl ?: ""}")
            return
        }
        appCtx.toastOnUi("正在打包日志（含 logcat 与设备信息，仅可传内网可信电脑）")
        Coroutine.async {
            LogUpload.uploadBundle(url)
        }.onSuccess { result ->
            // 上传成功后才记住地址，避免把错字/失效地址持久化
            AppConfig.logUploadUrl = url
            if (!isAdded) return@onSuccess
            alert(R.string.upload_log) {
                setMessage(result)
                okButton()
                negativeButton(R.string.copy_text) { appCtx.sendToClip(result) }
            }
        }.onError {
            AppLog.put("上传日志失败\n${it.localizedMessage}", it)
            if (!isAdded) return@onError
            alert(R.string.upload_log) {
                setMessage(it.localizedMessage ?: "上传失败")
                okButton()
            }
        }
    }

    private fun createHeapDump() {
        Coroutine.async {
            if (!AppConfig.recordHeapDump) {
                appCtx.toastOnUi("未开启堆转储记录，请长按顶部应用卡展开调试设置后打开记录堆转储")
                delay(3000)
            }
            appCtx.toastOnUi("开始创建堆转储")
            System.gc()
            CrashHandler.doHeapDump(true)
            val doc = logOutputDir()
            if (!copyHeapDump(doc)) {
                appCtx.toastOnUi("未找到堆转储文件")
            } else {
                appCtx.toastOnUi(logOutputLabel())
            }
        }.onError {
            AppLog.put("保存堆转储失败\n${it.localizedMessage}", it)
        }
    }

    private fun copyLogs(doc: FileDoc) {
        val cacheDir = appCtx.externalCache
        val logFiles = File(cacheDir, "logs")
        val crashFiles = File(cacheDir, "crash")
        val logcatFile = File(cacheDir, "logcat.txt")

        dumpLogcat(logcatFile)

        val zipFile = File(cacheDir, "logs.zip")
        ZipUtils.zipFiles(arrayListOf(logFiles, crashFiles, logcatFile), zipFile)

        doc.find("logs.zip")?.delete()

        zipFile.inputStream().use { input ->
            doc.createFileIfNotExist("logs.zip").openOutputStream().getOrNull()
                ?.use {
                    input.copyTo(it)
                }
        }
        zipFile.delete()
    }

    private fun copyHeapDump(doc: FileDoc): Boolean {
        val heapFile = FileDoc.fromFile(File(appCtx.externalCache, "heapDump")).list()
            ?.firstOrNull() ?: return false
        doc.find("heapDump")?.delete()
        val heapDumpDoc = doc.createFolderIfNotExist("heapDump")
        heapFile.openInputStream().getOrNull()?.use { input ->
            heapDumpDoc.createFileIfNotExist(heapFile.name).openOutputStream().getOrNull()
                ?.use {
                    input.copyTo(it)
                }
        }
        return true
    }

    private fun dumpLogcat(file: File) {
        try {
            val process = Runtime.getRuntime().exec("logcat -d")
            file.outputStream().use {
                process.inputStream.copyTo(it)
            }
        } catch (e: Exception) {
            AppLog.put("保存Logcat失败\n$e", e)
        }
    }

}
