package com.zkryn.reader

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveReadingPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class PhaseSixUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun readerKeepsScreenOnOnlyInForegroundAndPersistsOptOut() {
        val file = File.createTempFile("screen-awake-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val old = runBlocking { app.readingPreferences().first() }
        val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
        fun assertFlag(scene: ActivityScenario<ReaderActivity>, expected: Boolean) {
            scene.onActivity { assertEquals(expected, it.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) }
        }
        try {
            file.writeText("阅读常亮测试。\n".repeat(100))
            db.books().add(Book(uri, "阅读常亮测试", 0))
            runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.awaitReader()
                assertFlag(scene, true)
                scene.moveToState(Lifecycle.State.CREATED)
                assertFlag(scene, false)
                scene.moveToState(Lifecycle.State.RESUMED)
                ui.awaitReader()
                assertFlag(scene, true)
                ui.readerMenu()
                ui.onNodeWithText("设置").performClick()
                val setting = ui.onNodeWithContentDescription("阅读时保持屏幕常亮")
                setting.assertIsOn().performClick()
                ui.waitUntil(10000) { !runBlocking { app.readingPreferences().first() }.keepScreenOn }
                setting.assertIsOff()
                assertFlag(scene, false)
            }
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.awaitReader()
                assertFlag(scene, false)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                scene.onActivity { assertEquals(0, it.window.attributes.flags and FLAG_KEEP_SCREEN_ON) }
            }
        } finally {
            runBlocking { app.saveReadingPreferences(old) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun startupResumePreferencePersistsAcrossShelfRecreation() {
        val setting = ui.onNodeWithContentDescription("启动时继续阅读")
        fun openSettings() = ui.onNodeWithText("设置").performClick()
        var original = false
        ActivityScenario.launch(MainActivity::class.java).use {
            openSettings()
            original = setting.fetchSemanticsNode().config[
                androidx.compose.ui.semantics.SemanticsProperties.ToggleableState
            ] == androidx.compose.ui.state.ToggleableState.On
            setting.performClick()
            val expected = if (original) isOff() else isOn()
            ui.waitUntil(10000) { ui.onAllNodes(hasContentDescription("启动时继续阅读") and expected).fetchSemanticsNodes().isNotEmpty() }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            openSettings()
            if (original) setting.assertIsOff() else setting.assertIsOn()
            setting.performClick()
            val expected = if (original) isOn() else isOff()
            ui.waitUntil(10000) { ui.onAllNodes(hasContentDescription("启动时继续阅读") and expected).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test fun cancellingBookRemovalReturnsToManagement() {
        val db = ShelfDatabase.open(app)
        val uri = "content://com.zkryn.reader.test/phase-six"
        val title = "书籍管理测试"
        val renamed = "已更新书名"
        try {
            db.books().addImported(Book(uri, title, 0))
            ActivityScenario.launch(MainActivity::class.java).use {
                val entry = hasClickAction() and hasText(title)
                ui.waitUntil(15000) { ui.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(entry).performClick()
                ui.onNodeWithText("从书架移除").performClick()
                ui.onNodeWithText("取消").performClick()
                assertNotNull(db.books().find(uri))
                ui.onNodeWithText("重命名").performClick()
                ui.onNodeWithText("书架显示名称").performTextReplacement(renamed)
                ui.onNodeWithText("保存").performClick()
                ui.waitUntil(15000) { db.books().find(uri)?.title == renamed }
            }
        } finally {
            db.books().remove(uri)
            db.close()
        }
    }

    @Test fun txtDirectoryLocatesCurrentChapterAndPalettePreservesPage() {
        val file = File.createTempFile("reader-ui-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val old = runBlocking { app.readingPreferences().first() }
        val source = (1..40).joinToString("\n") { "第${it}章 小径\n" + "山间小径，微风拂过。\n".repeat(30) }
        val current = "第28章 小径"
        val next = "第29章 小径"
        try {
            file.writeText(source)
            runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
            db.books().addImported(Book(uri, "目录定位样书", 0,
                position = source.indexOf(current).toLong() + current.length + 1,
                chapterRule = "^第[0-9]+章.+$"))
            val other = "$uri.other"
            db.books().addImported(Book(other, "较晚导入", 0))
            try {
                val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
                ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                    ui.awaitReader(30000)
                    assertEquals(uri, db.books().list().first().uri)
                    fun openDirectory(chapter: String) {
                        ui.readerMenu()
                        ui.onNodeWithText("目录").performClick()
                        ui.waitUntil(15000) { ui.onAllNodes(hasText(chapter) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
                        ui.onNode(hasText(chapter) and isSelected()).assertIsDisplayed()
                    }
                    openDirectory(current)
                    ui.onNode(hasText(next) and hasClickAction()).performClick()
                    ui.awaitReader()
                    openDirectory(next)
                    ui.onNodeWithText("关闭").performClick()
                    val body = ui.onNodeWithTag("paged-body")
                    val chapterStart = source.indexOf(next).toLong()
                    val chapterEnd = source.indexOf("第30章 小径").toLong()
                    ui.waitUntil(15000) { db.books().find(uri)?.position == chapterStart }
                    ui.readerMenu()
                    ui.onNodeWithText("跳转进度").assertDoesNotExist()
                    val slider = ui.onNodeWithTag("chapter-progress")
                    slider.performTouchInput {
                        down(Offset(width * .12f, centerY))
                        moveTo(Offset(width * .35f, centerY))
                        moveTo(Offset(width * .7f, centerY))
                    }
                    ui.waitUntil(10000) {
                        val config = slider.fetchSemanticsNode().config
                        config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current > 0f
                    }
                    assertEquals(chapterStart, db.books().find(uri)?.position)
                    ui.onNodeWithText("0%").assertDoesNotExist()
                    slider.performTouchInput { up() }
                    ui.waitUntil(15000) { (db.books().find(uri)?.position ?: -1) in (chapterStart + 1) until chapterEnd }
                    ui.readerMenu()
                    slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1f) }
                    ui.onNodeWithTag("reader-menu-bottom").assertDoesNotExist()
                    ui.awaitReader()
                    val lastPage = body.fetchSemanticsNode().config[ReadingRangeKey]
                    assertEquals(chapterEnd - 1, lastPage.last)
                    assertTrue(lastPage.first >= chapterStart)
                    ui.readerMenu()
                    ui.onNodeWithText("下一章").performClick()
                    ui.waitUntil(15000) { db.books().find(uri)?.position == chapterEnd }
                    val before = body.fetchSemanticsNode()
                    ui.readerMenu()
                    ui.onNodeWithText("配色").performClick()
                    ui.onNodeWithText("浅纸").performClick()
                    ui.waitUntil(10000) { runBlocking { app.readingPreferences().first() }.let {
                        it.backgroundRgb == 0xddc090 && it.textRgb == 0x3e3422
                    } }
                    ui.onNodeWithText("深灰").performClick()
                    ui.waitUntil(10000) { runBlocking { app.readingPreferences().first() }.backgroundRgb == 0x202124 }
                    ui.onNodeWithText("关闭").performClick()
                    val after = body.fetchSemanticsNode()
                    assertEquals(before.config[ReadingRangeKey], after.config[ReadingRangeKey])
                    assertEquals(before.boundsInRoot, after.boundsInRoot)
                    fun checkSystemIcons(onMenu: Boolean) {
                        scene.onActivity { activity ->
                            val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                            val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                                Configuration.UI_MODE_NIGHT_YES
                            assertEquals(onMenu && !dark, bars.isAppearanceLightStatusBars)
                            assertEquals(onMenu && !dark, bars.isAppearanceLightNavigationBars)
                        }
                    }
                    checkSystemIcons(onMenu = false)
                    ui.readerMenu()
                    ui.onNodeWithTag("reader-menu-top").assertIsDisplayed()
                    checkSystemIcons(onMenu = true)
                    ui.readerMenu()
                    ui.onNodeWithTag("reader-menu-top").assertDoesNotExist()
                    checkSystemIcons(onMenu = false)
                }
            } finally {
                db.books().remove(other)
            }
        } finally {
            runBlocking { app.saveReadingPreferences(old) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun shelfSortChoiceSurvivesActivityRestart() {
        fun assertSort(label: String) {
            ui.waitUntil(15000) { ui.onAllNodes(hasText(label) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        }
        fun withShelf(action: () -> Unit) {
            ActivityScenario.launch(MainActivity::class.java).use {
                ui.onNodeWithText("排序").performClick()
                action()
            }
        }
        var original: String? = null
        try {
            withShelf {
                val options = listOf("最近阅读或导入", "书名", "阅读进度")
                ui.waitUntil(10000) {
                    original = options.firstOrNull { ui.onAllNodes(hasText(it) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
                    original != null
                }
                val changed = if (original == "书名") "阅读进度" else "书名"
                ui.onNodeWithText(changed).performClick()
                ui.onNodeWithText("排序").performClick()
                assertSort(changed)
            }
            withShelf { assertSort(if (original == "书名") "阅读进度" else "书名") }
        } finally {
            original?.let { label ->
                withShelf {
                    ui.onNodeWithText(label).performClick()
                    ui.onNodeWithText("排序").performClick()
                    assertSort(label)
                }
            }
        }
    }
}
