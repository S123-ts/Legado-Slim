package io.legado.app.help

import io.legado.app.constant.AppConst
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.KeyboardAssist
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.data.entities.RssSource
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.source.BuiltinSourceRegistry
import io.legado.app.help.source.BuiltinSourceSync
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.source.clearSharedGlobalState
import io.legado.app.model.ReadBook
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.putString
import splitties.init.appCtx
import java.io.File

object DefaultData {

    /**
     * 2026-11-25 移除的内置 RSS 源。
     * 按 URL 精确删除，避免把用户自己放进 legado 分组的 RSS 源一起清掉。
     */
    private val removedDefaultRssSourceUrls = setOf(
        "https://www.yuque.com/legado",
        "https://www.lanzout.com/b0bw8jwoh",
    )

    fun upVersion() {
        if (LocalConfig.versionCode < AppConst.appInfo.versionCode) {
            Coroutine.async {
                if (LocalConfig.needUpHttpTTS) {
                    importDefaultHttpTTS()
                }
                if (LocalConfig.needUpTxtTocRule) {
                    importDefaultTocRules()
                }
                if (LocalConfig.needUpRssSources) {
                    importDefaultRssSources()
                }
                if (LocalConfig.needUpBookSources) {
                    importDefaultBookSources()
                }
                if (LocalConfig.needFanqieClickArea) {
                    applyFanqieClickArea()
                }
                if (LocalConfig.needUpThemeConfigs) {
                    importDefaultThemeConfigs()
                }
                if (LocalConfig.needUpReadConfigColors) {
                    ReadBookConfig.upBuiltinConfigTextColors(readConfigs)
                }
                if (LocalConfig.needUpReplaceRules) {
                    importDefaultReplaceRules()
                    // 内置规则是启动后异步补入的，阅读页/Web 端可能已先建好 ContentProcessor，
                    // 不刷新则本进程内替换一直用导入前的空规则列表
                    ContentProcessor.upReplaceRules()
                    ReadBook.clearTextChapter()
                    ReadBook.loadContent(resetPageOffset = false)
                }
                if (LocalConfig.needUpBookManualReplaceRule) {
                    migrateBookManualReplaceRule()
                }
            }.onError {
                it.printOnDebug()
            }
        }
    }

    /** 把内置主题合并进现有主题列表（按主题名覆盖；「默认」不动，避免覆盖用户自定义配色） */
    private fun importDefaultThemeConfigs() {
        ThemeConfig.addConfigs(themeConfigs.filter { it.themeName != "默认" })
    }

    /** 番茄式点击分区：左列上一页、中列菜单、右列下一页。 */
    private fun applyFanqieClickArea() {
        appCtx.defaultSharedPreferences.edit()
            .putInt(PreferKey.clickActionTL, 2)
            .putInt(PreferKey.clickActionTC, 0)
            .putInt(PreferKey.clickActionTR, 1)
            .putInt(PreferKey.clickActionML, 2)
            .putInt(PreferKey.clickActionMC, 0)
            .putInt(PreferKey.clickActionMR, 1)
            .putInt(PreferKey.clickActionBL, 2)
            .putInt(PreferKey.clickActionBC, 0)
            .putInt(PreferKey.clickActionBR, 1)
            .apply()
    }

    val bookSources: List<BookSource> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}bookSources.json")
                .readBytes()
        )
        GSON.fromJsonArray<BookSource>(json).getOrDefault(emptyList())
    }

    val httpTTS: List<HttpTTS> by lazy {
        val json =
            String(
                appCtx.assets.open("defaultData${File.separator}httpTTS.json")
                    .readBytes()
            )
        HttpTTS.fromJsonArray(json).getOrElse {
            emptyList()
        }
    }

    val readConfigs: List<ReadBookConfig.Config> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}${ReadBookConfig.configFileName}")
                .readBytes()
        )
        GSON.fromJsonArray<ReadBookConfig.Config>(json).getOrNull()
            ?: emptyList()
    }

    val txtTocRules: List<TxtTocRule> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}txtTocRule.json")
                .readBytes()
        )
        GSON.fromJsonArray<TxtTocRule>(json).getOrNull() ?: emptyList()
    }

    val themeConfigs: List<ThemeConfig.Config> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}${ThemeConfig.configFileName}")
                .readBytes()
        )
        GSON.fromJsonArray<ThemeConfig.Config>(json).getOrNull() ?: emptyList()
    }

    val rssSources: List<RssSource> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}rssSources.json")
                .readBytes()
        )
        GSON.fromJsonArray<RssSource>(json).getOrDefault(emptyList())
    }

    val replaceRules: List<ReplaceRule> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}replaceRule.json")
                .readBytes()
        )
        GSON.fromJsonArray<ReplaceRule>(json).getOrNull() ?: emptyList()
    }

    val keyboardAssists: List<KeyboardAssist> by lazy {
        val json = String(
            appCtx.assets.open("defaultData${File.separator}keyboardAssists.json")
                .readBytes()
        )
        GSON.fromJsonArray<KeyboardAssist>(json).getOrThrow()
    }

    // 2026-11-01 批次从内置名单剔除的源（大厂/言情/防爬乱文），升级时一并清掉
    // 2026-11-13 追加两批共 11 条：8 条站点不可达/服务端错误 + 3 条搜《凡人修仙传》无相关，删源留档见 legado-booksource/README.md
    private val removedDefaultBookSourceUrls = setOf(
        "https://h5.17k.com",
        "http://appi.kuwo.cn",
        "http://m.yuedu.163.com#yc1101",
        "http://cread.com#",
        "http://zhuishushenqi.com/",
        "http://m.zhizihuan.com/",
        "https://g.hongshu.com/",
        "https://www.00shu.info",
        "http://www.gashuw.com/",
        "https://www.huiysj.com",
        "http://www.gdbzkz.com/",
        "https://m.ajnnan.com##响海",
        "http://www.22pq.com",
        "http://www.gebiqu.com/",
        "https://m.ibiquge.info/",
        "https://www.ijjxsxzw.com",
        "http://m.suixkan.com",
        "https://sma.yueyouxs.com/",
        // 2026-11-13 第三批：搜索彻底不可用（空站 / 结果恒空 / 404 / 搜索锁定 / JS 渲染 / 站点搜索故障）
        "http://www.azycjd.com#yc1101",
        "https://www.biquge.company",
        "https://www.aqxsw123.com",
        "https://www.linovel.net#yc1101",
        "https://www.huanmengacg.com",
        "https://m.libahao.com",
        // 2026-11-13 第四批：搜《凡人修仙传》无正本、bookList 把整页导航 li 当结果（同站镜像两条）
        "http://www.biqun.cc",
        "https://biquge.site",
        // 2026-11-13 第五批：与保留源同站/同书库的重复镜像，5 组各留 1 条
        // 玄幻（5→1，全 301 到 xuanhuange.info，首页 md5 相同）
        "http://www.xuankuks.com#",
        "http://www.xuanyge.net/",
        "http://www.xuanhuange.info#yc1101",
        "http://www.xuanyge.com",
        // 阅读（2→1，均落到 yeudusk.com）
        "http://www.yeudusk.com/",
        // 武道（2→1，umiwx.com 301 到 bookwenxue.com）
        "http://www.umiwx.com",
        // 玩文学系（5→1，同一批 15 本书；冰清 searchUrl 内 ajax m.bqgcq.com）
        "http://www.baowx.com",
        "https://m.bqgcn.com/",
        "http://m.bqgcq.com",
        "http://wap.zwkan.cc",
        // 夜天系（2→1，同一批 30 本书）
        "http://www.rulianshi.cc",
        // 2026-11-15 第六批：与「恩施轻语(代)」同站（规则里写死 esjzone.one），按用户要求删除
        "https://www.esjzone.cc",
        // 2026-11-23 按用户要求内置清单只保留 https://sudugu520.com，
        // 其余 43 条旧内置源全部下架，老设备升级时由 importDefaultBookSources 清除
        "https://www.deqixss.com",
        "https://www.chamabooks.net",
        "https://www.suduguu.com",
        "http://www.xyetianlian.com",
        "http://www.92xs.info",
        "https://www.20xs.org",
        "http://www.changduge.com",
        "http://www.81shuku.info",
        "https://www.sjks88.com",
        "http://m.xxxbiquge.net",
        "https://ixdzs.tw/",
        "https://www.esjzone.one",
        "https://www.shuzhaige.com",
        "http://www.booksky.cc",
        "http://www.wensang.net",
        "http://www.yuedsk.com",
        "http://wap.ujxsw.org/##@鱼",
        "http://www.4020xs.com",
        "https://m.jhsssd.com",
        "https://www.kadokado.cn",
        "https://tybook.taoyuewenhua.net",
        "https://www.dbxsd.com",
        "https://www.tycqzw.la/",
        "http://www.biquw.info/",
        "https://www.douyinxs.com/",
        "http://www.77shuku.net/",
        "https://www.wxscs.com#",
        "http://m.2kk.la#🎃",
        "http://m.5859ycdh.com",
        "https://www.biquge5200.cc",
        "https://www.pinshuzhai.com ",
        "https://www.dcrbk.com#🎃",
        "https://m.qbiqus.com#🎃",
        "https://www.ybswa.com",
        "http://m.xinbqg.com",
        "https://www.biquluo.la",
        "http://www.bookwenxue.com",
        "http://www.xuankuge.com/",
        "http://www.biqugere.net",
        "https://www.biqusan.com/",
        "https://www.ibiquge.la",
        "https://www.wanwx.com",
        "https://www.kushuge.com",
    )

    // 旧内置朗读引擎里 id 为正数的遗留项，deleteDefault() 的 id < 0 条件覆盖不到
    private const val legacyPositiveDefaultHttpTtsId = 1768175007437L

    // 上一批内置书源的 url -> name，用来区分「内置下发的名字」和「用户自己改的名字」
    private var lastDefaultBookSourceNames: Map<String, String>
        get() = GSON.fromJsonObject<HashMap<String, String>>(
            LocalConfig.getString("defaultBookSourceNames", null) ?: "{}"
        ).getOrNull() ?: emptyMap()
        set(value) {
            LocalConfig.putString("defaultBookSourceNames", GSON.toJson(value))
        }

    fun importDefaultBookSources() {
        // 内置包带 builtinId 时走编号同步：按编号更新/新增/下架，完全用内置版覆盖，
        // 用户自己导入的源（无编号、不在基线里）不碰。
        // 老包没有编号时 entries 为空，回退到下面按 URL 的旧逻辑。
        val rawJson = String(
            appCtx.assets.open("defaultData${File.separator}bookSources.json").readBytes()
        )
        val entries = BuiltinSourceSync.parse(rawJson)
        if (entries.isNotEmpty()) {
            BuiltinSourceSync.sync(entries)
            return
        }

        val existing = appDb.bookSourceDao.all
        val existingUrls = existing.map { it.bookSourceUrl }.toSet()
        // 用户在书源管理里删掉的内置源，升级时不再自动导回
        val userRemoved = BuiltinSourceRegistry.removedUrls
        // 增量导入不会删旧源，需显式剔除上一批内置里已下架的
        // 走 SourceHelp 而不是 DAO：裸删只清 book_sources，会残留 sourceVariables 与 SourceConfig
        (existingUrls intersect removedDefaultBookSourceUrls).forEach {
            SourceHelp.deleteBookSource(it)
        }
        val defaultByUrl = bookSources.associateBy { it.bookSourceUrl }
        // 内置源改名后同步到已有书源，只改名字不动 URL
        val lastNames = lastDefaultBookSourceNames
        existing.forEach { source ->
            if (source.bookSourceUrl in userRemoved) return@forEach
            val defaultName = defaultByUrl[source.bookSourceUrl]?.bookSourceName
            if (defaultName != null && defaultName != source.bookSourceName) {
                // 只在现名仍是内置下发过的名字时覆盖，用户自改的名字保留。
                // 首次带基线升级时基线为空，此时把「去结尾括号后等于新内置名」也视作内置名，
                // 这样老设备上带 (主机名) 后缀的旧名称才能被纠正
                val stillDefaultName = source.bookSourceName == lastNames[source.bookSourceUrl] ||
                    (lastNames.isEmpty() && source.bookSourceName
                        .replace(Regex("""[（(][^）)]*[）)]\s*$"""), "")
                        .trim() == defaultName)
                if (stillDefaultName) {
                    appDb.bookSourceDao.updateSources(source.copy(bookSourceName = defaultName))
                }
            }
        }
        lastDefaultBookSourceNames =
            bookSources.associate { it.bookSourceUrl to it.bookSourceName }
        val toInsert = bookSources.filter {
            it.bookSourceUrl !in existingUrls && it.bookSourceUrl !in userRemoved
        }
        if (toInsert.isNotEmpty()) {
            appDb.bookSourceDao.insert(*toInsert.toTypedArray())
        }
    }

    fun importDefaultHttpTTS() {
        appDb.httpTTSDao.all
            .filter { it.id < 0 || it.id == legacyPositiveDefaultHttpTtsId }
            .forEach { it.clearSharedGlobalState() }
        appDb.httpTTSDao.deleteDefault()
        appDb.httpTTSDao.get(legacyPositiveDefaultHttpTtsId)?.let {
            appDb.httpTTSDao.delete(it)
        }
        appDb.httpTTSDao.insert(*httpTTS.toTypedArray())
    }

    fun importDefaultTocRules() {
        appDb.txtTocRuleDao.deleteDefault()
        appDb.txtTocRuleDao.insert(*txtTocRules.toTypedArray())
    }

    fun importDefaultRssSources() {
        // 只删历史内置的两条，避免误删用户自己放进 legado 分组的 RSS 源
        removedDefaultRssSourceUrls.forEach { appDb.rssSourceDao.delete(it) }
        appDb.rssSourceDao.insert(*rssSources.toTypedArray())
    }

    /** 当前包内置替换规则的 id 集合 */
    private val builtinReplaceRuleIds: Set<Long> by lazy {
        replaceRules.map { it.id }.toSet()
    }

    /** 用户主动删除的内置替换规则 id（只记录内置规则，自建规则不记） */
    private fun removedBuiltinReplaceRuleIds(): Set<Long> =
        runCatching {
            GSON.fromJsonArray<Long>(LocalConfig.removedBuiltinReplaceRuleIds)
                .getOrDefault(emptyList()).toSet()
        }.getOrElse { emptySet() }

    /**
     * 删除替换规则时调用：内置规则被用户删除后记入黑名单，
     * 以后升级补导内置数据时不再自动恢复。
     */
    fun markReplaceRuleRemoved(ids: Collection<Long>) {
        val removed = ids.filter { it in builtinReplaceRuleIds }.toSet()
        if (removed.isEmpty()) return
        LocalConfig.removedBuiltinReplaceRuleIds =
            GSON.toJson((removedBuiltinReplaceRuleIds() + removed).toList())
    }

    /**
     * 旧版内置「删除网址行」(id 1000002) 把网址/裸域名/孤立符号三合一；
     * 拆分为三条独立规则后，库里的 pattern 必须与旧合并版完整逐字相等才视为未被用户改过，可升级
     * （旧版按后缀判定会误覆盖「改了前段但保留尾部」的用户自定义规则，P2-15）。
     */
    private const val LEGACY_URL_RULE_ID = 1000002L
    private const val LEGACY_URL_RULE_PATTERN =
        "(?mi)(?:^[ \\t\\u3000]*(?:[>＞》»][ \\t\\u3000]*)?(?:https?://|www\\.)[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=% \\t\\u3000-]*(?:[ \\t\\u3000]*\\n(?=[ \\t\\u3000]*[^\\s\\u3000\\u4e00-\\u9fff]*[./?=&#_%-])[ \\t\\u3000]*[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)*[。，,.;；)）】]*[ \\t\\u3000]*$\\n?|^[ \\t\\u3000]*(?:[>＞》»][ \\t\\u3000]*)?(?:[A-Za-z0-9-]+\\.)+(?:com|net|org|cn|cc|tv|info|xyz|top|vip|me|io|la|co|club|site|online|wang|ink|link|live|life|shop|icu|biz|pro|us|uk|jp|tw|hk)(?::\\d+)?[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=% \\t\\u3000-]*(?:[ \\t\\u3000]*\\n(?=[ \\t\\u3000]*[^\\s\\u3000\\u4e00-\\u9fff]*[./?=&#_%-])[ \\t\\u3000]*[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)*[。，,.;；)）】]*[ \\t\\u3000]*$\\n?|^[ \\t\\u3000]*[>＞》»]+[ \\t\\u3000]*$\\n?)"

    private fun isLegacyBuiltinUrlRule(rule: ReplaceRule): Boolean =
        rule.id == LEGACY_URL_RULE_ID && rule.pattern == LEGACY_URL_RULE_PATTERN

    /**
     * 旧版内置「删除孤立符号行」(id 1000004) 只删 >＞》» 系符号；
     * 扩成含引号/括号（整行仅符号与空白）后，库里的 pattern 仍是这个旧版才视为未被用户改过，可升级。
     */
    private const val ISOLATED_SYMBOL_RULE_ID = 1000004L
    private const val LEGACY_ISOLATED_SYMBOL_PATTERN =
        "(?mi)^[ \\t\\u3000]*[>＞》»]+[ \\t\\u3000]*\$\\n?"

    /**
     * 上一版内置「删除网址行」(id 1000002) 只匹配行首网址；
     * 改为「行内任意位置含网址即删整行」后，库里的 pattern 仍是上一版才视为未被用户改过，可升级。
     */
    private const val PREVIOUS_URL_LINE_PATTERN =
        "(?mi)^[ \\t\\u3000]*(?:[>＞》»][ \\t\\u3000]*)?(?:https?://|www\\.)[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=% \\t\\u3000-]*(?:[ \\t\\u3000]*\\n(?=[ \\t\\u3000]*[^\\s\\u3000\\u4e00-\\u9fff]*[./?=&#_%-])[ \\t\\u3000]*[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)*[。，,.;；)）】]*[ \\t\\u3000]*$\\n?"

    /**
     * 上一版内置「删除裸域名行」(id 1000003) 只匹配行首裸域名；
     * 改为「行内任意位置含裸域名即删整行」后，库里的 pattern 仍是上一版才视为未被用户改过，可升级。
     */
    private const val BARE_DOMAIN_RULE_ID = 1000003L
    private const val PREVIOUS_BARE_DOMAIN_PATTERN =
        "(?mi)^[ \\t\\u3000]*(?:[>＞》»][ \\t\\u3000]*)?(?!www\\.)(?:[A-Za-z0-9-]+\\.)+(?:com|net|org|cn|cc|tv|info|xyz|top|vip|me|io|la|co|club|site|online|wang|ink|link|live|life|shop|icu|biz|pro|us|uk|jp|tw|hk)(?::\\d+)?[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=% \\t\\u3000-]*(?:[ \\t\\u3000]*\\n(?=[ \\t\\u3000]*[^\\s\\u3000\\u4e00-\\u9fff]*[./?=&#_%-])[ \\t\\u3000]*[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)*[。，,.;；)）】]*[ \\t\\u3000]*$\\n?"

    /**
     * 内置替换规则只在版本戳未达时导入一次；之后用户可自由修改、删除，不再覆盖或复活：
     * 同 id 已存在（含被用户改过的）跳过，已删除的记在 removedBuiltinReplaceRuleIds 里跳过。
     * 首次导入排到列表最前（sortOrder 最小），并保持 json 中的先后顺序。
     * 旧版合并的「删除网址行」若未被改过，升级为只删网址，新拆出的裸域名/孤立符号规则紧随其后；
     * 旧版「删除孤立符号行」若未被改过，升级为含引号/括号的版本；
     * 上一版「删除网址行」「删除裸域名行」若未被改过，升级为行内任意位置含网址/裸域名即删整行。
     */
    fun importDefaultReplaceRules() {
        val existing = appDb.replaceRuleDao.all
        val existingById = existing.associateBy { it.id }
        val existingIds = existingById.keys
        val existingPatterns = existing.map { it.pattern }.toSet()
        val removedIds = removedBuiltinReplaceRuleIds()
        val baseOrder = if (existing.isEmpty()) {
            0
        } else {
            val minOrder = appDb.replaceRuleDao.minOrder
            if (minOrder > Int.MIN_VALUE) minOrder - 1 else minOrder
        }
        // 旧合并版升级：只改 name/pattern，保留用户改过的启用状态、分组与排序
        val legacyUrlOrder = existingById[LEGACY_URL_RULE_ID]
            ?.takeIf(::isLegacyBuiltinUrlRule)
            ?.also { old ->
                replaceRules.firstOrNull { it.id == LEGACY_URL_RULE_ID }?.let { new ->
                    appDb.replaceRuleDao.update(old.copy(name = new.name, pattern = new.pattern))
                }
            }?.order
        // 旧孤立符号行升级：只改 pattern，保留启用状态、分组与排序
        existingById[ISOLATED_SYMBOL_RULE_ID]
            ?.takeIf { it.pattern == LEGACY_ISOLATED_SYMBOL_PATTERN }
            ?.also { old ->
                replaceRules.firstOrNull { it.id == ISOLATED_SYMBOL_RULE_ID }?.let { new ->
                    appDb.replaceRuleDao.update(old.copy(pattern = new.pattern))
                }
            }
        // 上一版网址行/裸域名行升级：改为行内任意位置含网址/裸域名即删整行，只改 pattern
        existingById[LEGACY_URL_RULE_ID]
            ?.takeIf { it.pattern == PREVIOUS_URL_LINE_PATTERN }
            ?.also { old ->
                replaceRules.firstOrNull { it.id == LEGACY_URL_RULE_ID }?.let { new ->
                    appDb.replaceRuleDao.update(old.copy(pattern = new.pattern))
                }
            }
        existingById[BARE_DOMAIN_RULE_ID]
            ?.takeIf { it.pattern == PREVIOUS_BARE_DOMAIN_PATTERN }
            ?.also { old ->
                replaceRules.firstOrNull { it.id == BARE_DOMAIN_RULE_ID }?.let { new ->
                    appDb.replaceRuleDao.update(old.copy(pattern = new.pattern))
                }
            }
        val pending = replaceRules
            .filter {
                it.id !in existingIds && it.id !in removedIds && it.pattern !in existingPatterns
            }
        // 保持 json 里的先后顺序：数组越靠前 sortOrder 越小；升级时新拆出的规则紧跟在 1000002 之后
        pending.forEachIndexed { index, rule ->
            val order = if (legacyUrlOrder != null && rule.id > LEGACY_URL_RULE_ID) {
                legacyUrlOrder + (rule.id - LEGACY_URL_RULE_ID).toInt()
            } else {
                baseOrder - (pending.size - 1 - index)
            }
            appDb.replaceRuleDao.insert(rule.copy(order = order))
        }
    }

    /**
     * 旧版全局「手动替换」（AppConfig.manualReplaceRule）迁移到书级 manualReplaceRuleEnabled：
     * 只有手动勾过规则的书保留手动模式；没选过规则的书回到全局启用规则，
     * 避免旧开关误开时整本书静默不替换。旧开关本身不再生效。
     * 版本 2：手动模式是显式启用净化，补齐书级总开关（EPUB/图片书默认关闭会把规则拦掉）。
     */
    private fun migrateBookManualReplaceRule() {
        val oldManualEnabled = appCtx.defaultSharedPreferences.getBoolean(PreferKey.manualReplaceRule, false)
        val converters = Book.Converters()
        appDb.bookDao.all.forEach { book ->
            val config = book.config
            if (config.manualReplaceRuleIds.isEmpty()) return@forEach
            var changed = false
            if (oldManualEnabled && !config.manualReplaceRuleEnabled) {
                config.manualReplaceRuleEnabled = true
                changed = true
            }
            if (config.manualReplaceRuleEnabled && config.useReplaceRule != true) {
                config.useReplaceRule = true
                changed = true
            }
            if (changed) {
                appDb.bookDao.updateReadConfigJson(
                    book.bookUrl,
                    converters.readConfigToString(config)
                )
            }
        }
    }

}
