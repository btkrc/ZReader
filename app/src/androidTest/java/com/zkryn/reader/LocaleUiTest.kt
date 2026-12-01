/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.app.LocaleManager
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingPreferences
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

class LocaleUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withAppLanguage(block: (LocaleManager) -> Unit) {
        assumeTrue("应用语言需要 Android 13 或以上版本", Build.VERSION.SDK_INT >= 33)
        val manager = checkNotNull(app.getSystemService(LocaleManager::class.java))
        val previous = manager.applicationLocales
        try {
            block(manager)
        } finally {
            manager.applicationLocales = previous
        }
    }

    private fun assertTextFits(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        // 画布尺寸按整数像素取整，测得的段落高度仍可能带小数。
        assertTrue("标签应完整显示：$text，" + layouts.joinToString {
            "${it.size} 行数=${it.lineCount} 末行=${it.getLineEnd(it.lineCount - 1)}"
        },
            layouts.isNotEmpty() && layouts.all {
                it.lineCount > 0 && !it.multiParagraph.didExceedMaxLines &&
                    (0 until it.lineCount).all { line ->
                        !it.isLineEllipsized(line) && it.getLineRight(line) - it.getLineLeft(line) <= it.size.width + 1f &&
                            it.getLineBottom(line) <= it.size.height + 1f
                    } && it.getLineEnd(it.lineCount - 1) == it.layoutInput.text.length
            })
    }

    @Test fun backupPageUsesLocalisedSettingsEntry() = withAppLanguage { manager ->
        val previousTheme = runBlocking { app.themeModes().first() }
        try {
            for ((language, labels) in listOf(
                "en" to listOf("Settings", "Backup and restore", "What’s included", "What’s excluded",
                    "Export backup", "Restore backup", "Link books from a folder"),
                "zh-Hans" to listOf("设置", "备份与恢复", "备份内容", "不包含", "导出备份", "恢复备份", "从目录关联书籍"))) {
                manager.applicationLocales = LocaleList.forLanguageTags(language)
                runBlocking { app.saveThemeMode(if (language == "en") ThemeMode.DAY else ThemeMode.NIGHT) }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val descriptions = mutableListOf<String>()
                    scenario.onActivity { activity ->
                        for (id in listOf(R.string.backup_included, R.string.backup_excluded, R.string.backup_storage_notice)) {
                            descriptions.add(activity.getString(id))
                        }
                    }
                    val settings = (hasText(labels[0]) or hasContentDescription(labels[0])) and hasClickAction()
                    ui.waitUntil(15_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNode(settings).performClick()
                    ui.onNodeWithText(labels[1]).performScrollTo().performClick()
                    for (label in labels.drop(2) + descriptions) {
                        ui.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
                        assertTextFits(label)
                    }
                }
            }
        } finally {
            runBlocking { app.saveThemeMode(previousTheme) }
        }
    }

    @Test fun unsupportedLocaleFallsBackToEnglishAndLabelsFit() = withAppLanguage { manager ->
        manager.applicationLocales = LocaleList.forLanguageTags("fr-FR")
        ActivityScenario.launch(MainActivity::class.java).use {
            ui.waitUntil(15_000) { ui.onAllNodesWithText("Bookshelf").fetchSemanticsNodes().isNotEmpty() }
            for (label in listOf("Bookshelf", "Import")) assertTextFits(label)
            val icons = ui.onAllNodesWithContentDescription("Sort").fetchSemanticsNodes().isNotEmpty()
            InstrumentationRegistry.getArguments().getString("expectShelfIcons")?.let {
                assertEquals(it.toBooleanStrict(), icons)
            }
            fun toolbarAction(label: String): SemanticsNodeInteraction =
                if (icons) ui.onNodeWithContentDescription(label) else ui.onNodeWithText(label)
            if (icons) {
                ui.onNodeWithText("Sort").assertDoesNotExist()
                ui.onNodeWithText("Settings").assertDoesNotExist()
            } else {
                assertTextFits("Sort")
                assertTextFits("Settings")
            }
            toolbarAction("Sort").assertIsDisplayed().performClick()
            ui.onNodeWithText("Recent").assertIsDisplayed()
            ui.onNodeWithText("Bookshelf").performTouchInput { click(center) }
            toolbarAction("Settings").assertIsDisplayed().performClick()
            for (label in listOf("App settings", "Resume reading on launch", "Follow system", "Shelf background")) {
                assertTextFits(label)
            }
            ui.onNodeWithText("Close").performClick()
            val import = hasText("Import") and isEnabled() and hasClickAction()
            ui.waitUntil(15_000) { ui.onAllNodes(import).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(import).performClick()
            assertTextFits("Pick one file")
        }
    }

    @Test fun aboutAndSupportUseSystemLanguageAndCopyTheDisplayedAddress() = withAppLanguage { manager ->
        val priorTheme = runBlocking { app.themeModes().first() }
        val address = "0xB697399B5f706A542F6BCfD435F6B1c278833A18"
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName
        try {
            for (chinese in listOf(false, true)) {
                manager.applicationLocales = LocaleList.forLanguageTags(if (chinese) "zh-Hans" else "en")
                runBlocking { app.saveThemeMode(if (chinese) ThemeMode.NIGHT else ThemeMode.DAY) }
                ActivityScenario.launch(MainActivity::class.java).use {
                    val settings = if (chinese) "设置" else "Settings"
                    val about = if (chinese) "关于" else "About"
                    val support = if (chinese) "支持开发" else "Support development"
                    val licenses = if (chinese) "第三方开源许可证" else "Third-party open-source licenses"
                    ui.waitUntil(15_000) {
                        ui.onAllNodes(hasText(settings) or hasContentDescription(settings)).fetchSemanticsNodes().isNotEmpty()
                    }
                    ui.onNode((hasText(settings) or hasContentDescription(settings)) and hasClickAction()).performClick()
                    ui.onAllNodesWithTag("settings-item-separator").assertCountEquals(6)
                    ui.onNodeWithText(if (chinese) "清理缓存" else "Clear cache").performScrollTo()
                    val cacheSizePrefix = if (chinese) "缓存大小：" else "Cache size:"
                    ui.waitUntil(15_000) {
                        ui.onAllNodesWithText(cacheSizePrefix, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    ui.onNodeWithText(cacheSizePrefix, substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                    val settingLabels = if (chinese) listOf("应用主题", "清理失效书籍", "备份与恢复", about)
                        else listOf("App theme", "Remove unavailable books", "Backup and restore", about)
                    val starts = settingLabels.map { label ->
                        ui.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
                            .fetchSemanticsNode().boundsInRoot.left
                    }
                    starts.forEach { assertEquals(starts.first(), it, 1f) }
                    val settingsContent = ui.onNodeWithTag("global-settings-content")
                    val aboutEntry = ui.onNode(hasText(about) and hasClickAction()).performScrollTo()
                    val originalSettingsId = settingsContent.fetchSemanticsNode().id
                    val originalEntryBounds = aboutEntry.fetchSemanticsNode().boundsInRoot
                    fun scrollOffset() = settingsContent.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
                    val originalScroll = scrollOffset()
                    fun assertOriginalSettings() {
                        ui.onAllNodesWithTag("global-settings-content").assertCountEquals(1)
                        assertEquals(originalSettingsId, settingsContent.fetchSemanticsNode().id)
                        assertEquals(originalScroll, scrollOffset(), 0f)
                        assertEquals(originalEntryBounds, aboutEntry.fetchSemanticsNode().boundsInRoot)
                    }
                    aboutEntry.performClick()
                    assertTextFits(if (chinese) "版本 $version" else "Version $version")
                    assertTextFits(if (chinese) "开发者：Zekalryn" else "Developer: Zekalryn")
                    val introductionEnd = if (chinese) "让阅读回归纯粹。" else "bringing reading back to its essentials."
                    ui.onNodeWithText(introductionEnd, substring = true).performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("https://read.zkryn.com").performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("Copyright 2026 Zekalryn").performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("GPL-3.0-only", substring = true).performScrollTo().assertIsDisplayed()
                    val projectLicense = if (chinese) "查看 GPL-3.0 许可证原文" else "View GPL-3.0 license"
                    ui.onNodeWithText(projectLicense).performScrollTo().performClick()
                    ui.onNodeWithText("END OF TERMS AND CONDITIONS", substring = true).assertExists()
                    ui.onNodeWithText(if (chinese) "返回" else "Back").performClick()
                    ui.onNodeWithText(licenses).performScrollTo().performClick()
                    val notices = if (chinese) "第三方版权及声明" else "Third-party copyright and notices"
                    ui.onNodeWithText(notices).performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("END OF TERMS AND CONDITIONS", substring = true).assertExists()
                    val protobuf = if (chinese) "DataStore 内含的 Protobuf（BSD-3-Clause）"
                        else "Protobuf, bundled with DataStore (BSD-3-Clause)"
                    ui.onNodeWithText(protobuf).performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText("support library is itself covered by the above license.", substring = true).assertExists()
                    val re2j = if (chinese) "RE2/J（BSD-3-Clause）" else "RE2/J (BSD-3-Clause)"
                    ui.onNodeWithText(re2j).performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText(if (chinese) "返回" else "Back").performClick()
                    ui.onNodeWithText(support).performScrollTo().performClick()
                    ui.onNodeWithContentDescription(if (chinese) "ETH 收款地址二维码" else "ETH receiving address QR code")
                        .performScrollTo().assertIsDisplayed()
                    ui.onNodeWithText(address).performScrollTo()
                    assertTextFits(address)
                    val networks = if (chinese) "支持网络：Ethereum 及其他 EVM 兼容网络"
                        else "Supported networks: Ethereum and other EVM-compatible networks"
                    ui.onNodeWithText(networks).performScrollTo()
                    assertTextFits(networks)
                    val clipboard = app.getSystemService(ClipboardManager::class.java)
                    val priorClip = ui.runOnIdle { clipboard.primaryClip }
                    try {
                        ui.onNodeWithText(if (chinese) "复制地址" else "Copy address").performScrollTo().performClick()
                        ui.runOnIdle { assertEquals(address, clipboard.primaryClip?.getItemAt(0)?.text?.toString()) }
                    } finally {
                        ui.runOnIdle {
                            if (priorClip == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(priorClip)
                        }
                    }
                    val back = ui.onNodeWithText(if (chinese) "返回" else "Back")
                    back.performClick()
                    ui.onNodeWithText(support).assertExists()
                    back.performClick()
                    back.assertDoesNotExist()
                    assertOriginalSettings()
                    aboutEntry.performClick()
                    back.assertIsDisplayed()
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    back.assertDoesNotExist()
                    assertOriginalSettings()
                }
            }
        } finally {
            runBlocking { app.saveThemeMode(priorTheme) }
        }
    }

    @Test fun languageSwitchKeepsChineseChaptersAndReadingPosition() = withAppLanguage { manager ->
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        val prior = runBlocking { app.readingPreferences().first() }
        val prefs = ReadingPreferences(size = 24, indent = 2)
        val file = File.createTempFile("locale-reader-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        try {
            val heading = "第二章 山路"
            val first = "第一章 河岸\n" + "山路经过树林和河岸。\n".repeat(80)
            file.writeText(first + heading + "\n" + "溪水流过村庄。\n".repeat(80))
            db.books().add(Book(uri, "语言测试", 0, position = first.length.toLong()))
            runBlocking { app.saveReadingPreferences(prefs) }
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                val body = ui.onNodeWithTag("paged-body")
                ui.waitUntil(20_000) { ui.onAllNodes(hasStateDescription("Text ready")).fetchSemanticsNodes().isNotEmpty() }
                val original = body.fetchSemanticsNode().config[ReadingRangeKey]
                ui.readerMenu()
                for (label in listOf("Search", "Add bookmark", "Contents", "Layout", "Colors", "Settings",
                    "Prev. chapter", "Next chapter")) {
                    assertTextFits(label)
                }
                ui.onNodeWithText("Contents").performClick()
                ui.waitUntil(15_000) { ui.onAllNodes(hasText(heading) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Close").performClick()
                manager.applicationLocales = LocaleList.forLanguageTags("zh-Hans")
                ui.awaitReader()
                assertEquals(original, body.fetchSemanticsNode().config[ReadingRangeKey])
                assertEquals(prefs, runBlocking { app.readingPreferences().first() })
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                ui.onNode(hasText(heading) and isSelected()).assertIsDisplayed()
            }
        } finally {
            runBlocking { app.saveReadingPreferences(prior) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }
}
