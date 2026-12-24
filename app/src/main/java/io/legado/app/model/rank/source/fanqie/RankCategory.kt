package io.legado.app.model.rank.source.fanqie

import io.legado.app.model.rank.RankCategoryDef

/** 番茄男频 19 个榜单分类（照 FQXS CategoryCatalog 男频块；只作抓取目标） */
enum class RankCategory(
    override val gender: Int,
    val subcategoryId: Int,
    override val displayName: String
) : RankCategoryDef {
    M_WESTERN_FANTASY(1, 1141, "西方奇幻"),
    M_EASTERN_XIANXIA(1, 1140, "东方仙侠"),
    M_SCI_FI(1, 8, "科幻末世"),
    M_URBAN_DAILY(1, 261, "都市日常"),
    M_URBAN_CULTIVATION(1, 124, "都市修真"),
    M_URBAN_HIGH_WU(1, 1014, "都市高武"),
    M_HISTORY_ANCIENT(1, 273, "历史古代"),
    M_WAR_GOD(1, 27, "战神赘婿"),
    M_URBAN_FARMING(1, 263, "都市种田"),
    M_TRADITIONAL_XUANHUAN(1, 258, "传统玄幻"),
    M_HISTORY_BRAIN(1, 272, "历史脑洞"),
    M_SUSPENSE_BRAIN(1, 539, "悬疑脑洞"),
    M_URBAN_BRAIN(1, 262, "都市脑洞"),
    M_XUANHUAN_BRAIN(1, 257, "玄幻脑洞"),
    M_SUSPENSE_SUPERNATURAL(1, 751, "悬疑灵异"),
    M_WAR_SPY(1, 504, "抗战谍战"),
    M_GAME_SPORTS(1, 746, "游戏体育"),
    M_ANIME_DERIVED(1, 718, "动漫衍生"),
    M_MALE_DERIVED(1, 1016, "男频衍生"),
    ;

    override val id: String get() = name
    val code: String get() = id   // 兼容既有测试与解析
}
