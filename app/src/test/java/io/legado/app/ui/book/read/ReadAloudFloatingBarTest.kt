package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudFloatingBarTest {

    @Test
    fun `bar shows only while reading aloud with the reader menu open`() {
        assertTrue(ReadAloudBarVisibility.shouldShow(true, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(true, false))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, false))
    }

    @Test
    fun `floating bar exposes cover pause settings close and listen launcher`() {
        val layout = projectFile("src/main/res/layout/view_read_aloud_float_bar.xml").readText()
        val host = projectFile("src/main/res/layout/activity_book_read.xml").readText()
        val activity = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt"
        ).readText()

        // 封面 + 暂停 + 设置 + 关闭
        assertTrue(layout.contains("@+id/iv_aloud_cover"))
        assertTrue(layout.contains("@+id/iv_pause_aloud"))
        assertTrue(layout.contains("@+id/iv_aloud_settings"))
        assertTrue(layout.contains("@+id/iv_aloud_close"))
        assertTrue(layout.contains("@string/stop"))
        // 拖动热区；「听」入口复用与全局朗读球同款的封面圆球
        assertTrue(layout.contains("@+id/v_aloud_drag_handle"))
        assertFalse(layout.contains("@+id/iv_aloud_launcher"))
        assertTrue(layout.contains("@+id/iv_aloud_ball"))
        assertTrue(layout.contains("@+id/ll_aloud_ball_group"))
        assertFalse(layout.contains("@+id/iv_aloud_ball_close"))
        assertFalse(layout.contains("@+id/iv_aloud_ball_badge"))
        // 「听」球与全局朗读球共用同一份圆形底与水波纹
        assertTrue(layout.contains("@drawable/bg_read_aloud_ball"))
        assertTrue(layout.contains("?android:attr/selectableItemBackgroundBorderless"))
        assertFalse(layout.contains("@+id/iv_aloud_catalog"))
        // 不再有长按菜单与浮条上的文字定位动作
        assertFalse(layout.contains("@+id/ll_back_to_speech"))
        assertFalse(layout.contains("@+id/ll_read_from_here"))
        assertTrue(host.contains("@layout/view_read_aloud_float_bar"))
        // 菜单收起时的底部控制条
        assertTrue(host.contains("@+id/ll_aloud_mini"))
        assertTrue(host.contains("@+id/ll_aloud_bottom_row"))
        assertTrue(activity.contains("updateAloudMiniFooter"))
        assertTrue(activity.contains("llDetachedBack.setOnClickListener"))
        assertTrue(activity.contains("llAloudMini.setOnClickListener"))
        assertTrue(activity.contains("ivAloudClose.setOnClickListener"))
        assertTrue(activity.contains("aloudControls.showLauncher()"))
        assertTrue(activity.contains("showReadAloudSettings()"))
        assertTrue(activity.contains("showReadAloudDialog()"))
        val controls = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadAloudControls.kt"
        ).readText()
        assertTrue(controls.contains("binding.ivAloudBall.setOnClickListener"))
        // 脱离朗读位置也显示同一条胶囊，不再有独立的两球组合
        assertFalse(controls.contains("ivAloudBallClose"))
        assertFalse(controls.contains("fun updateBall()"))
        // 球底不再按阅读主题动态改写，直接用与全局球相同的 drawable
        assertFalse(controls.contains("ivAloudBall.background ="))
        assertTrue(controls.contains("BUTTON_SIZE_DP"))
        assertFalse(controls.contains("setOnLongClickListener"))
    }

    @Test
    fun `screen tap toggles the reader chrome and the bar rides with it`() {
        val controls = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadAloudControls.kt"
        ).readText()
        val activity = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt"
        ).readText()

        // 点屏幕走普通阅读菜单，浮条随菜单显示/隐藏
        assertFalse(activity.contains("BaseReadAloudService.isRun -> aloudControls.toggle()"))
        assertTrue(activity.contains("else -> binding.readMenu.runMenuIn()"))
        assertTrue(activity.contains("binding.readMenu.isVisible && bottomDialog == 0"))
        // 浮条按菜单底部高度上移，并等布局完成后再校正一次
        assertTrue(controls.contains("bottomInset()"))
        assertTrue(controls.contains("bar.doOnLayout { if (bar.isVisible) position() }"))
        // 封面打开控制面板，关闭键始终可用
        assertTrue(controls.contains("binding.ivAloudCover.setOnClickListener { onOpenPanel() }"))
        assertTrue(controls.contains("binding.ivAloudClose.isVisible = true"))
        // 浮条空隙也吃掉触摸，不穿透到正文触发翻页/菜单
        assertTrue(controls.contains("view === binding.vAloudDragHandle"))
        // 「听」按钮从当前页重新开始
        assertTrue(controls.contains("binding.ivAloudBall.setOnClickListener { onStartReadAloud() }"))
        // 旧的定时自动隐藏与封面圆已移除
        assertFalse(controls.contains("BALL_AUTO_HIDE_MS"))
        assertFalse(controls.contains("ObjectAnimator.ofFloat"))
    }

    @Test
    fun `fangqie click columns are the default and migrate once`() {
        val appConfig = projectFile("src/main/java/io/legado/app/help/config/AppConfig.kt").readText()
        val localConfig = projectFile("src/main/java/io/legado/app/help/config/LocalConfig.kt").readText()
        val defaultData = projectFile("src/main/java/io/legado/app/help/DefaultData.kt").readText()

        // 默认值：中列（上/中/下）是菜单，左右列分别上一页/下一页
        assertTrue(appConfig.contains("getPrefInt(PreferKey.clickActionTC, 0)"))
        assertTrue(appConfig.contains("getPrefInt(PreferKey.clickActionBC, 0)"))
        // 老用户升级覆盖一次
        assertTrue(localConfig.contains("needFanqieClickArea"))
        assertTrue(localConfig.contains("\"fanqieClickAreaVersion\""))
        val migrate = defaultData.substringAfter("fun applyFanqieClickArea", "")
            .substringBefore("}")
        listOf(
            "PreferKey.clickActionTL, 2", "PreferKey.clickActionTC, 0", "PreferKey.clickActionTR, 1",
            "PreferKey.clickActionML, 2", "PreferKey.clickActionMC, 0", "PreferKey.clickActionMR, 1",
            "PreferKey.clickActionBL, 2", "PreferKey.clickActionBC, 0", "PreferKey.clickActionBR, 1",
        ).forEach { assertTrue("missing $it", migrate.contains(it)) }
    }

    @Test
    fun `listening settings sheet opens secondary panels`() {
        val layout = projectFile("src/main/res/layout/dialog_read_aloud_settings.xml").readText()
        assertTrue(layout.contains("@+id/ll_timer"))
        assertTrue(layout.contains("@+id/ll_speed"))
        assertTrue(layout.contains("@+id/ll_engine"))
        assertTrue(layout.contains("@+id/iv_close"))
        assertFalse(layout.contains("@+id/seek_speed"))
        val speedLayout = projectFile("src/main/res/layout/dialog_read_aloud_speed.xml").readText()
        assertTrue(speedLayout.contains("@+id/seek_speed"))
        assertTrue(speedLayout.contains("@+id/tv_reset"))
        val dialog = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudSettingsDialog.kt"
        ).readText()
        assertTrue(dialog.contains("ReadAloudSpeedDialog()"))
        assertTrue(dialog.contains("SleepTimerDialog.newInstance"))
        assertTrue(dialog.contains("SpeakEngineDialog().show"))
        val speedDialog = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudSpeedDialog.kt"
        ).readText()
        assertTrue(speedDialog.contains("ReadAloud.upTtsSpeechRate"))
    }

    @Test
    fun `global ball cover returns to the book`() {
        val global = projectFile(
            "src/main/java/io/legado/app/ui/readaloud/GlobalReadAloudBar.kt"
        ).readText()
        assertTrue(global.contains("setOnClickListener { openBook(activity) }"))
        assertTrue(global.contains("currentSpeechBookUrl"))
        assertTrue(global.contains("MENU_PLAY_PAUSE"))
        assertTrue(global.contains("MENU_SETTINGS"))
        assertFalse(global.contains("setExpanded"))
    }

    @Test
    fun `follow changes publish a dedicated refresh event`() {
        val eventBus = projectFile(
            "src/main/java/io/legado/app/constant/EventBus.kt"
        ).readText()
        val service = projectFile(
            "src/main/java/io/legado/app/service/BaseReadAloudService.kt"
        ).readText()

        assertTrue(eventBus.contains("READ_ALOUD_FOLLOW"))
        assertTrue(service.section("fun detachReadAloudFollow", "fun restoreReadAloudFollow")
            .contains("postEvent(EventBus.READ_ALOUD_FOLLOW"))
        assertTrue(service.section("fun restoreReadAloudFollow", "fun shouldSyncSpeechNavigation")
            .contains("postEvent(EventBus.READ_ALOUD_FOLLOW"))
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }

    private fun String.section(start: String, end: String): String =
        substringAfter(start).substringBefore(end)
}
