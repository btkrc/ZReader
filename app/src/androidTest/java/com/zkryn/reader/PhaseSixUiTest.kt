/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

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
import com.zkryn.reader.data.ShelfRepository
import com.zkryn.reader.backup.shelfWriteLock
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveReadingPreferences
import com.zkryn.reader.ui.theme.ThemeMode
import com.zkryn.reader.ui.theme.saveThemeMode
import com.zkryn.reader.ui.theme.themeModes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class PhaseSixUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun foregroundShelfCheckKeepsExistingShelfInteractiveWhileWriterHoldsLock() {
        val file = File.createTempFile("shelf-resume-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val title = "书架前台测试 ${file.name}"
        val renamed = "$title 已重命名"
        try {
            db.books().add(Book(uri, title, System.currentTimeMillis()))
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                val grid = ui.onNodeWithTag("shelf-grid")
                fun waitForTitle(value: String) = ui.waitUntil(15_000) {
                    ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
                }
                ui.waitUntil(15_000) {
                    ui.onAllNodesWithTag("shelf-grid").fetchSemanticsNodes().isNotEmpty() &&
                        ui.onAllNodesWithTag("shelf-loading").fetchSemanticsNodes().isEmpty()
                }
                grid.performScrollToNode(hasText(title))
                scene.moveToState(Lifecycle.State.CREATED)
                runBlocking { shelfWriteLock.lock() }
                try {
                    db.books().rename(uri, renamed)
                    scene.moveToState(Lifecycle.State.RESUMED)
                    ui.onNodeWithTag("shelf-loading").assertDoesNotExist()
                    ui.onNodeWithText(title).assertExists()
                    ui.onNode(hasText(app.getString(R.string.shelf_import)) and hasClickAction()).assertIsEnabled()
                } finally {
                    shelfWriteLock.unlock()
                }
                waitForTitle(renamed)
                ui.onNodeWithText(title).assertDoesNotExist()
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun readOnlySourceKeepsFileAndShelfEntry() {
        val arguments = InstrumentationRegistry.getArguments()
        val input = arguments.getString("safFixtureUri")
        assumeTrue("需要通过系统选择器导入专用测试副本", input != null)
        val uri = Uri.parse(checkNotNull(input))
        val id = android.provider.DocumentsContract.getDocumentId(uri)
        require(id.substringBeforeLast('/').endsWith("/ZReaderSafTrial") &&
            id.substringAfterLast('/').startsWith("ZReaderSafTrial"))
        val resolver = app.contentResolver
        val db = ShelfDatabase.open(app)
        val repository = ShelfRepository(app)
        try {
            val saved = checkNotNull(db.books().find(uri.toString()))
            val prepare = arguments.getString("safPrepareReadOnly") == "true"
            if (prepare) resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val grant = checkNotNull(resolver.persistedUriPermissions.find { it.uri == uri })
            assertTrue(grant.isReadPermission)
            assertFalse(grant.isWritePermission)
            if (prepare) return
            val error = assertThrows(java.io.IOException::class.java) { repository.remove(saved, true) }
            assertTrue(error is com.zkryn.reader.data.SourceWriteRequired)
            assertEquals(saved, db.books().find(uri.toString()))
            assertTrue(resolver.openInputStream(uri)?.use { it.read() >= 0 } == true)
            val other = android.provider.DocumentsContract.buildDocumentUri(checkNotNull(uri.authority), "${id}.other")
            assertThrows(java.io.IOException::class.java) { repository.deleteAuthorizedSource(saved.uri, other, true) }
            assertEquals(saved, db.books().find(uri.toString()))
        } finally {
            repository.close()
            db.close()
        }
    }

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
                ui.onAllNodesWithTag("settings-item-separator").assertCountEquals(6)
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
        fun openSettings() {
            val button = (hasText("设置") or hasContentDescription("设置")) and hasClickAction()
            ui.waitUntil(15_000) { ui.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(button).performClick()
        }
        var original = false
        ActivityScenario.launch(MainActivity::class.java).use {
            openSettings()
            original = setting.fetchSemanticsNode().config[
                androidx.compose.ui.semantics.SemanticsProperties.ToggleableState
            ] == androidx.compose.ui.state.ToggleableState.On
            setting.performClick()
            val expected = if (original) isOff() else isOn()
            ui.waitUntil(10000) { ui.onAllNodes(hasContentDescription("启动时继续阅读") and expected).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("global-settings-content").performScrollToNode(hasText("清理缓存"))
            ui.onNodeWithText("清理缓存").assertIsDisplayed()
            ui.onNodeWithText("缓存大小", substring = true).assertIsDisplayed()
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
                fun openManagement() = ui.onNode(entry).performSemanticsAction(
                    androidx.compose.ui.semantics.SemanticsActions.OnLongClick) { it() }
                openManagement()
                ui.onNodeWithText("重新授权源文件").assertDoesNotExist()
                ui.onNodeWithText("重新关联文件").assertDoesNotExist()
                ui.onNodeWithText("开始阅读").assertIsDisplayed()
                ui.onNodeWithText("从书架移除").performClick()
                val deleteSource = ui.onNodeWithText("同时删除本地源文件")
                deleteSource.assertIsOff().performClick()
                ui.onNodeWithText("源文件将被永久删除，此操作无法撤销。").assertIsDisplayed()
                ui.onNodeWithText("取消").performClick()
                assertNotNull(db.books().find(uri))
                ui.onNodeWithText("从书架移除").performClick()
                deleteSource.assertIsOff().performClick()
                ui.onNodeWithText("永久删除").performClick()
                ui.waitUntil(15000) {
                    ui.onAllNodesWithText("源文件不是可由 SAF 删除的文档", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                assertNotNull(db.books().find(uri))
                ui.onNode(entry).performClick()
                ui.onNodeWithText("重新关联文件").assertIsDisplayed()
                ui.onNodeWithText("关联文件").assertIsDisplayed()
                ui.onNodeWithText("关联目录").assertIsDisplayed()
                ui.onNodeWithText("取消").performClick()
                openManagement()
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
        val oldTheme = runBlocking { app.themeModes().first() }
        val source = (1..40).joinToString("\n") { "第${it}章 小径\n" + "山间小径，微风拂过。\n".repeat(30) }
        val current = "第28章 小径"
        val next = "第29章 小径"
        try {
            file.writeText(source)
            runBlocking {
                app.saveThemeMode(ThemeMode.DAY)
                app.saveReadingPreferences(ReadingPreferences())
            }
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
                    ui.onNodeWithText("退出目录").performClick()
                    val body = ui.onNodeWithTag("paged-body")
                    val chapterStart = source.indexOf(next).toLong()
                    val chapterEnd = source.indexOf("第30章 小径").toLong()
                    ui.waitUntil(15000) { db.books().find(uri)?.position == chapterStart }
                    val chapterBounds = body.fetchSemanticsNode().boundsInRoot
                    ui.readerMenu()
                    ui.onNodeWithText("跳转进度").assertDoesNotExist()
                    val slider = ui.onNodeWithTag("chapter-progress")
                    val menu = ui.onNodeWithTag("reader-menu-bottom")
                    val menuChapter = ui.onNodeWithTag("menu-current-chapter")
                    fun sliderPosition() = slider.fetchSemanticsNode().config[
                        androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current
                    menuChapter.assertTextEquals(next)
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
                    menu.assertIsDisplayed()
                    menuChapter.assertTextEquals(next)
                    ui.waitUntil(15000) {
                        val start = body.fetchSemanticsNode().config[ReadingRangeKey].first
                        kotlin.math.abs(sliderPosition() - (start - chapterStart).toFloat() / (chapterEnd - chapterStart)) < .001f
                    }
                    slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1f) }
                    ui.awaitReader()
                    val lastPage = body.fetchSemanticsNode().config[ReadingRangeKey]
                    assertEquals(chapterEnd - 1, lastPage.last)
                    assertTrue(lastPage.first >= chapterStart)
                    menu.assertIsDisplayed()
                    menuChapter.assertTextEquals(next)
                    ui.onNodeWithText("下一章").performClick()
                    ui.waitUntil(15000) { db.books().find(uri)?.position == chapterEnd }
                    menu.assertIsDisplayed()
                    menuChapter.assertTextEquals("第30章 小径")
                    assertEquals(0f, sliderPosition(), .001f)
                    ui.onNodeWithText("上一章").performClick()
                    ui.waitUntil(15000) { db.books().find(uri)?.position == chapterStart }
                    menu.assertIsDisplayed()
                    menuChapter.assertTextEquals(next)
                    assertEquals(0f, sliderPosition(), .001f)
                    assertEquals(chapterBounds, body.fetchSemanticsNode().boundsInRoot)
                    val before = body.fetchSemanticsNode()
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
            runBlocking {
                app.saveReadingPreferences(old)
                app.saveThemeMode(oldTheme)
            }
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
