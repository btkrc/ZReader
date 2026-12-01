/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.bookshelf.ShelfModel
import com.zkryn.reader.ui.bookshelf.ShelfSort
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReaderModel
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveReadingPreferences
import com.zkryn.reader.ui.theme.ThemeMode
import com.zkryn.reader.ui.theme.saveThemeMode
import com.zkryn.reader.ui.theme.themeModes
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AppearanceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun themesRestoreIndependentReaderColorsWithoutReflow() {
        val oldMode = runBlocking { app.themeModes().first() }
        val oldPreferences = runBlocking { app.readingPreferences().first() }
        val file = File.createTempFile("theme-reader-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        try {
            file.writeText("山路经过树林和河岸。\n".repeat(150))
            db.books().add(Book(uri, "主题测试", 0))
            runBlocking {
                app.saveThemeMode(ThemeMode.DAY)
                app.saveReadingPreferences(oldPreferences.copy(continuous = false,
                    backgroundRgb = 0xddc090, textRgb = 0x3e3422,
                    nightBackgroundRgb = 0x202124, nightTextRgb = 0xe4e2df))
            }
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                ui.awaitReader()
                val body = ui.onNodeWithTag("paged-body")
                val page = body.fetchSemanticsNode().config[ReadingRangeKey]
                var revision = -1
                lateinit var model: ReaderModel
                scene.onActivity {
                    model = ViewModelProvider(it)[ReaderModel::class.java]
                    revision = model.settingsLayoutRevision
                }
                fun checkMode(mode: ThemeMode, preset: String) {
                    runBlocking { app.saveThemeMode(mode) }
                    ui.waitUntil(10_000) {
                        var light = false
                        scene.onActivity { light = WindowCompat.getInsetsController(it.window, it.window.decorView).isAppearanceLightStatusBars }
                        light == (mode == ThemeMode.DAY)
                    }
                    ui.readerMenu()
                    ui.onNodeWithText("配色").performClick()
                    ui.onNodeWithText(preset).assertIsSelected()
                    ui.onNodeWithText("关闭").performClick()
                    assertEquals(page, body.fetchSemanticsNode().config[ReadingRangeKey])
                    scene.onActivity { assertEquals(revision, model.settingsLayoutRevision) }
                }
                checkMode(ThemeMode.NIGHT, "深灰")
                ui.readerMenu()
                ui.onNodeWithText("配色").performClick()
                ui.onNodeWithText("跟随主题").performClick()
                ui.waitUntil(10_000) { runBlocking { app.readingPreferences().first() }.nightBackgroundRgb == null }
                ui.onNodeWithText("关闭").performClick()
                checkMode(ThemeMode.DAY, "浅纸")
                val saved = runBlocking { app.readingPreferences().first() }
                assertEquals(0xddc090, saved.backgroundRgb)
                assertNull(saved.nightTextRgb)
                assertEquals(oldPreferences.copy(continuous = false).forLayout(), saved.forLayout())
            }
        } finally {
            runBlocking {
                app.saveReadingPreferences(oldPreferences)
                app.saveThemeMode(oldMode)
            }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun shelfBackgroundReusesPrivateCopyAndCleansReplacement() {
        val directory = File(app.filesDir, "shelf-background")
        assumeTrue("使用没有自定义书架背景的模拟器", directory.listFiles().isNullOrEmpty())
        val oldTheme = runBlocking { app.themeModes().first() }
        val file = File.createTempFile("shelf-background-", ".png", app.cacheDir)
        val broken = File.createTempFile("shelf-invalid-", ".png", app.cacheDir)
        val db = ShelfDatabase.open(app)
        val withAuthor = Book("pending:${file.name}-author", "卡片对齐一", 0, progress = 37, author = "示例作者")
        val noAuthor = Book("pending:${file.name}-no-author", "卡片对齐二", 0)
        fun assertTileHeights() {
            fun tile(title: String) = hasTestTag("shelf-book-tile") and hasText(title)
            val first = ui.onNode(tile(withAuthor.title)).getUnclippedBoundsInRoot()
            val second = ui.onNode(tile(noAuthor.title)).getUnclippedBoundsInRoot()
            assertEquals(first.bottom.value - first.top.value, second.bottom.value - second.top.value, 0.01f)
            assertEquals(first.right.value - first.left.value, second.right.value - second.left.value, 0.01f)
            val inCover = hasAnyAncestor(hasTestTag("shelf-book-cover"))
            ui.onNode(hasText(withAuthor.author) and inCover, useUnmergedTree = true).assertIsDisplayed()
            ui.onNode(hasText(app.getString(R.string.percent, 37)) and inCover, useUnmergedTree = true).assertIsDisplayed()
            val title = ui.onNode(hasText(withAuthor.title) and hasTestTag("shelf-book-title"), useUnmergedTree = true)
            title.assertIsDisplayed()
            val cover = ui.onNode(hasTestTag("shelf-book-cover") and hasAnyDescendant(hasText(withAuthor.author)),
                useUnmergedTree = true).getUnclippedBoundsInRoot()
            val titleBounds = title.getUnclippedBoundsInRoot()
            assertEquals(2f, titleBounds.top.value - cover.bottom.value, 0.5f)
            assertEquals(cover.left.value + cover.right.value, titleBounds.left.value + titleBounds.right.value, 1f)
        }
        fun assertWholePanel() {
            val panel = ui.onNodeWithTag("shelf-panel").getUnclippedBoundsInRoot()
            val grid = ui.onNodeWithTag("shelf-grid").getUnclippedBoundsInRoot()
            ui.onNode(hasText("书架") and hasAnyAncestor(hasTestTag("shelf-panel"))).assertIsDisplayed()
            assertEquals(panel.bottom.value, grid.bottom.value, 1f)
            assertTileHeights()
        }
        try {
            db.books().addImported(withAuthor)
            db.books().addImported(noAuthor)
            Bitmap.createBitmap(220, 340, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(android.graphics.Color.CYAN)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                lateinit var model: ShelfModel
                scene.onActivity { model = ViewModelProvider(it)[ShelfModel::class.java] }
                ui.waitUntil(10_000) { model.entries.any { it.book.uri == noAuthor.uri } }
                val oldSort = model.sort
                scene.onActivity { model.chooseSort(ShelfSort.RECENT) }
                ui.waitUntil(10_000) { ui.onAllNodes(hasTestTag("shelf-book-tile") and hasText(withAuthor.title))
                    .fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("shelf-panel").assertDoesNotExist()
                assertTileHeights()
                ui.onNodeWithText("设置").performClick()
                ui.onNodeWithText("夜间模式").performClick()
                ui.onNodeWithText("夜间模式").assertIsSelected()
                ui.onNodeWithText("关闭").performClick()
                val oldMask = model.backgroundMask
                try {
                    scene.onActivity { model.changeBackground(Uri.fromFile(file)) }
                    ui.waitUntil(10_000) { model.backgroundFile != null && !model.changingBackground }
                    ui.onNodeWithTag("shelf-background").assertIsDisplayed()
                    assertWholePanel()
                    val first = checkNotNull(model.backgroundFile)
                    scene.onActivity { model.changeBackground(Uri.fromFile(broken)) }
                    ui.waitUntil(10_000) { !model.changingBackground }
                    assertEquals(first, model.backgroundFile)
                    assertNotNull(model.appearanceError)
                    scene.onActivity { model.changeBackground(Uri.fromFile(file)) }
                    ui.waitUntil(10_000) { model.backgroundFile != first && !model.changingBackground }
                    assertFalse(File(directory, first).exists())
                    assertTrue(file.delete())
                    scene.onActivity { model.setBackgroundMask(37) }
                    ui.waitUntil(10_000) { model.backgroundMask == 37 }
                    scene.recreate()
                    ui.onNodeWithTag("shelf-background").assertIsDisplayed()
                    assertEquals(37, model.backgroundMask)
                    scene.onActivity { model.setBackgroundMask(100) }
                    ui.waitUntil(10_000) { model.backgroundMask == 100 }
                    assertWholePanel()
                    runBlocking { app.saveThemeMode(ThemeMode.DAY) }
                    ui.waitForIdle()
                    assertWholePanel()
                } finally {
                    scene.onActivity {
                        model.changeBackground(null)
                        model.setBackgroundMask(oldMask)
                        model.chooseSort(oldSort)
                    }
                    ui.waitUntil(10_000) { model.backgroundFile == null && !model.changingBackground }
                    assertTrue(directory.listFiles().isNullOrEmpty())
                }
            }
        } finally {
            runBlocking { app.saveThemeMode(oldTheme) }
            db.books().remove(withAuthor.uri)
            db.books().remove(noAuthor.uri)
            db.close()
            file.delete()
            broken.delete()
        }
    }
}
