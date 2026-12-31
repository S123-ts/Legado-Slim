package io.legado.app.help.config

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.legado.app.utils.getBoolean
import io.legado.app.utils.putBoolean
import io.legado.app.utils.putLong
import io.legado.app.utils.putString
import io.legado.app.utils.remove
import splitties.init.appCtx

@Suppress("ConstPropertyName")
object LocalConfig : SharedPreferences
by appCtx.getSharedPreferences("local", Context.MODE_PRIVATE) {

    private const val versionCodeKey = "appVersionCode"

    /**
     * 本地密码,用来对需要备份的敏感信息加密
     */
    var password: String?
        get() = getString("password", null)
        set(value) {
            if (value != null) {
                putString("password", value)
            } else {
                remove("password")
            }
        }

    var lastBackup: Long
        get() = getLong("lastBackup", 0)
        set(value) {
            putLong("lastBackup", value)
        }

    var privacyPolicyOk: Boolean
        get() = getBoolean("privacyPolicyOk")
        set(value) {
            putBoolean("privacyPolicyOk", value)
        }

    val readHelpVersionIsLast: Boolean
        get() = isLastVersion(1, "readHelpVersion", "firstRead")

    val backupHelpVersionIsLast: Boolean
        get() = isLastVersion(1, "backupHelpVersion", "firstBackup")

    val readMenuHelpVersionIsLast: Boolean
        get() = isLastVersion(1, "readMenuHelpVersion", "firstReadMenu")

    val bookSourcesHelpVersionIsLast: Boolean
        get() = isLastVersion(1, "bookSourceHelpVersion", "firstOpenBookSources")

    val ruleHelpVersionIsLast: Boolean
        get() = isLastVersion(1, "ruleHelpVersion")

    val needUpHttpTTS: Boolean
        get() = !isLastVersion(8, "httpTtsVersion")

    val needAddMyReadConfig: Boolean
        // 2026-12-05 新增内置「我的」阅读预设，老用户升级时补写一次
        get() = !isLastVersion(1, "myReadConfigVersion")

    val needFanqieClickArea: Boolean
        // 2026-12-05 点击分区改为番茄式（左上一页/中菜单/右下一页），老用户升级时覆盖一次
        get() = !isLastVersion(1, "fanqieClickAreaVersion")

    val needResetAloudOpacity: Boolean
        // 2026-12-06 浮条透明度旧默认 90% 改为 100%，只迁移一次
        // （不能只判断值是否为 90，否则用户手动设回 90% 后每次进阅读页都会被改掉）
        get() = !isLastVersion(1, "aloudOpacityResetVersion")

    val needUpTxtTocRule: Boolean
        get() = !isLastVersion(3, "txtTocRuleVersion")

    val needUpRssSources: Boolean
        // 2026-11-25 提到 8：内置 RSS 两条全部删除，不提版本老设备不会触发清理
        get() = !isLastVersion(8, "rssSourceVersion")

    val needUpBookSources: Boolean
        // 2026-11-23 提到 9：内置书源 43→1（按用户要求只保留 https://sudugu520.com），不提版本老设备不会触发导入与剔除
        // 2026-12-22 提到 10：新增内置「番茄小说（优+）」（https://fq-book.netsite.cc），不提版本老设备不会触发补导入
        get() = !isLastVersion(10, "bookSourceVersion")

    val needUpThemeConfigs: Boolean
        // 2026-12-28 重做内置「典雅蓝 / 黑白 / A屏黑」配色，老用户升级时按主题名覆盖一次
        get() = !isLastVersion(1, "themeConfigVersion")

    val needUpReadConfigColors: Boolean
        // 2026-12-29 内置阅读预设正文/强调文字色提到 4.5:1 以上（预设3/4 正文、夜间强调 #FF8A80 等），
        // 老用户升级时按预设名覆盖一次
        get() = !isLastVersion(1, "readConfigColorVersion")

    val needUpReplaceRules: Boolean
        // 2026-12-29 提到 2：内置「删除广告行」「删除网址行」两条替换规则，首次补入置顶；之后用户可改可删，不再覆盖
        // 2026-12-29 提到 3：网址行/裸域名行/孤立符号行拆成三条独立规则（1000002~1000004），旧合并版 1000002 未被改过时升级
        // 2026-12-29 提到 4：「删除孤立符号行」扩展引号/括号（整行仅符号与空白），旧版 1000004 未被改过时升级
        // 2026-12-29 提到 5：新增「删除乱码噪声行」（1000005，整行仅标点/数字且含问号的短行），补入置顶
        // 2026-12-30 提到 6：网址行/裸域名行改为「行内任意位置含网址/裸域名即删整行」，上一版 1000002/1000003 未被改过时升级
        // 2026-12-30 提到 7：新增「删除问号噪声行」(1000006)，行内含连续 2 个以上「?」即删整行
        get() = !isLastVersion(7, "replaceRuleVersion")

    val needUpBookManualReplaceRule: Boolean
        // 2026-12-29 手动替换由全局开关下沉为每本书配置：旧开关打开时把手动选过规则的书迁成书级手动，
        // 没选过规则的书回到全局启用规则（旧开关误开曾导致整本书静默不替换）
        // 2026-12-30 提到 2：手动模式补齐书级总开关（useReplaceRule=true），修复 EPUB/图片书手动规则被拦
        get() = !isLastVersion(2, "bookManualReplaceRuleVersion")

    /**
     * 用户主动删除的内置替换规则 id（JSON 数组）。
     * 升级/版本戳提升补导内置规则时跳过，避免删掉后又被自动导回来。
     */
    var removedBuiltinReplaceRuleIds: String
        get() = getString("removedBuiltinReplaceRuleIds", "[]") ?: "[]"
        set(value) {
            edit { putString("removedBuiltinReplaceRuleIds", value) }
        }

    /**
     * 在线书源包已应用的版本。未设置时回退到内置版本戳，
     * 这样新装用户不会因为在线清单版本等于内置版本而被误提示更新。
     */
    var onlineBookSourceVersion: Int
        get() = getInt("onlineBookSourceVersion", getInt("bookSourceVersion", 0))
        set(value) {
            edit { putInt("onlineBookSourceVersion", value) }
        }

    /**
     * 内置书源编号 -> URL 的基线（JSON 对象）。
     * 同步时按编号识别内置源：只更新/新增/下架基线内有编号的源，
     * 用户自己导入的源不在此映射中，不会被改动。
     * 空字符串表示尚无基线（老用户首次升级），此时只建立基线不删除。
     */
    var builtinSourceIds: String
        get() = getString("builtinSourceIds", "") ?: ""
        set(value) {
            edit { putString("builtinSourceIds", value) }
        }

    /**
     * 用户在书源管理里主动删除的内置源 URL（JSON 数组）。
     * 升级/内置包更新时跳过这些 URL，避免删掉后又被自动导回来。
     * 只影响自动导入，不影响用户手动导入或在线包主动更新。
     */
    var removedBuiltinSourceUrls: String
        get() = getString("removedBuiltinSourceUrls", "[]") ?: "[]"
        set(value) {
            edit { putString("removedBuiltinSourceUrls", value) }
        }

    var versionCode
        get() = getLong(versionCodeKey, 0)
        set(value) {
            edit { putLong(versionCodeKey, value) }
        }

    val isFirstOpenApp: Boolean
        get() {
            val value = getBoolean("firstOpen", true)
            if (value) {
                edit { putBoolean("firstOpen", false) }
            }
            return value
        }

    @Suppress("SameParameterValue")
    private fun isLastVersion(
        lastVersion: Int,
        versionKey: String,
        firstOpenKey: String? = null
    ): Boolean {
        var version = getInt(versionKey, 0)
        if (version == 0 && firstOpenKey != null) {
            if (!getBoolean(firstOpenKey, true)) {
                version = 1
            }
        }
        if (version < lastVersion) {
            edit { putInt(versionKey, lastVersion) }
            return false
        }
        return true
    }

    var bookInfoDeleteAlert: Boolean
        get() = getBoolean("bookInfoDeleteAlert", true)
        set(value) {
            putBoolean("bookInfoDeleteAlert", value)
        }

    var deleteBookOriginal: Boolean
        get() = getBoolean("deleteBookOriginal")
        set(value) {
            putBoolean("deleteBookOriginal", value)
        }

    var appCrash: Boolean
        get() = getBoolean("appCrash")
        set(value) {
            putBoolean("appCrash", value)
        }

}
