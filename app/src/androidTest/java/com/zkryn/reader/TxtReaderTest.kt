/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.Bookmark
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ContinuousText
import com.zkryn.reader.ui.reader.ReadingTextView
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.PageRowsKey
import com.zkryn.reader.ui.reader.ChineseLayout
import com.zkryn.reader.ui.reader.select
import com.zkryn.reader.ui.reader.projectBody
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.TapAction
import com.zkryn.reader.ui.reader.lastBodySearch
import com.zkryn.reader.ui.reader.saveLastBodySearch
import com.zkryn.reader.ui.reader.saveReadingPreferences
import com.zkryn.reader.ui.reader.readingPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class TxtReaderTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var prior: ReadingPreferences

    @org.junit.Before fun resetPreferences() = runBlocking {
        prior = app.readingPreferences().first()
        app.saveReadingPreferences(ReadingPreferences())
    }

    @org.junit.After fun restorePreferences() = runBlocking { app.saveReadingPreferences(prior) }

    private fun waitForText(label: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun pressSystemBack() = InstrumentationRegistry.getInstrumentation()
        .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)

    @Test fun savedIndentOverridesTheNewDefault() = runBlocking {
        assertEquals(2, ReadingPreferences().indent)
        for (indent in listOf(0, 1, 4)) {
            app.saveReadingPreferences(ReadingPreferences(indent = indent))
            assertEquals(indent, app.readingPreferences().first().indent)
        }
    }

    @Test fun scrollAcrossChapterAndRestore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("continuous-test-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        try {
            file.writeText("第一章\n" + "春风拂过山间。".repeat(60) + "\n第二章\n" + "秋雨落下。".repeat(300))
            val boundary = file.readText().indexOf("第二章")
            db.books().add(Book(uri, "连续阅读测试", 0))
            val intent = Intent(context, ReaderActivity::class.java).putExtra("bookUri", uri)
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("设置").performClick()
                ui.onNodeWithText("阅读方式：点击翻页").performClick()
                ui.waitUntil(10000) { runBlocking { context.readingPreferences().first() }.continuous }
                ui.onNodeWithText("关闭").performClick()
                ui.waitUntil(15000) {
                    ui.onAllNodes(hasTestTag("reader-footer-numbers") and hasText("%", substring = true) and
                        !hasText("/", substring = true)).fetchSemanticsNodes().isNotEmpty()
                }
                fun scrollView(view: android.view.View): android.widget.ScrollView? {
                    if (view is android.widget.ScrollView) return view
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                        scrollView(view.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                ui.waitUntil(20000) {
                    scene.onActivity { activity ->
                        scrollView(activity.window.decorView)?.let { it.scrollBy(0, it.height / 2) }
                    }
                    android.os.SystemClock.sleep(350)
                    db.books().find(uri)!!.position > boundary
                }
            }
            val offset = db.books().find(uri)!!.position.toInt()
            assertTrue(runBlocking { app.readingPreferences().first() }.continuous)
            runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
            ActivityScenario.launch<ReaderActivity>(intent).use {
                val prefix = file.readText().drop(offset).take(5)
                ui.waitUntil(15000) { ui.onAllNodes(hasText(projectBody(prefix, true, false).text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun typesettingRestoresExactOffsetAndPersistsZones() {
        val file = File.createTempFile("preferences-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
        try {
            val text = (0..500).joinToString("\n") { "正文第${it}段，测试（禁则）、字距与缩进。" }
            val customized = ReadingPreferences(family = 3, size = 19, tracking = 2, lineGap = 12,
                paragraphGap = 5, horizontalMargin = 14, topMargin = 10, bottomMargin = 10, indent = 1,
                backgroundRgb = 0xddc090, textRgb = 0x3e3422, volumePages = true)
            runBlocking { app.saveReadingPreferences(customized) }
            file.writeText(text)
            db.books().add(Book(uri, "排版恢复", 0))
            ActivityScenario.launch<ReaderActivity>(intent).use {
                ui.awaitReader()
                ui.readerNext()
                ui.waitUntil(10000) { db.books().find(uri)!!.position > 0 }
                val offset = db.books().find(uri)!!.position
                ui.readerMenu()
                ui.onNodeWithText("设置").performClick()
                ui.onNodeWithText("九宫格点击区域").performClick()
                val centerZone = ui.onNode(hasAnyAncestor(hasTestTag("tap-zone-4")) and hasClickAction())
                centerZone.performClick()
                ui.onNodeWithTag("preference-option-2").performClick()
                ui.waitUntil(10000) { runBlocking { app.readingPreferences().first() }.zones[4] == TapAction.SETTINGS }
                centerZone.performClick()
                ui.onNodeWithTag("preference-option-3").performClick()
                ui.onNode(hasAnyAncestor(hasTestTag("tap-zone-0")) and hasClickAction()).performClick()
                ui.onNodeWithTag("preference-option-5").performClick()
                assertEquals(offset, db.books().find(uri)!!.position)
                ui.onNodeWithText("关闭").performClick()
                ui.readerMenu()
                ui.onNodeWithText("排版").performClick()
                ui.onNodeWithText("应用").assertDoesNotExist()
                for (size in listOf(22f, 26f, 28f)) {
                    ui.onNodeWithTag("字号").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(size) }
                }
                ui.onNodeWithTag("段距").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(8f) }
                ui.onNodeWithTag("首行缩进（字）").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(2f) }
                ui.onNodeWithTag("上边距").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(18f) }
                ui.onNodeWithTag("下边距").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(25f) }
                ui.waitUntil(10000) {
                    val saved = runBlocking { app.readingPreferences().first() }
                    saved.size == 28 && saved.paragraphGap == 8 && saved.indent == 2 &&
                        saved.topMargin == 18 && saved.bottomMargin == 25 && saved.zones.first() == TapAction.NONE
                }
                ui.onNodeWithText("关闭").performClick()
                val body = ui.onNodeWithTag("paged-body")
                fun range() = body.fetchSemanticsNode().config.getOrNull(ReadingRangeKey)
                ui.waitUntil(15000) { range()?.contains(offset) == true }
                val reflowedStart = checkNotNull(range()).first
                ui.waitUntil(10000) { db.books().find(uri)!!.position == reflowedStart }
                ActivityScenario.launch<ReaderActivity>(intent).use {
                    ui.awaitReader()
                    ui.readerMenu()
                    ui.onNodeWithText("排版").performClick()
                    fun waitForSize(expected: Int) {
                        val slider = hasTestTag(app.getString(R.string.font_size)) and
                            SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                                androidx.compose.ui.semantics.ProgressBarRangeInfo(expected.toFloat(), 14f..36f, 21))
                        ui.waitUntil(15000) { ui.onAllNodes(slider).fetchSemanticsNodes().isNotEmpty() }
                    }
                    waitForSize(28)
                    ui.onNodeWithText("恢复默认").performClick()
                    ui.onNodeWithText("取消").performClick()
                    waitForSize(28)
                    assertEquals(28, runBlocking { app.readingPreferences().first().size })

                    ui.onNodeWithText("恢复默认").performClick()
                    ui.onNodeWithText("恢复").performClick()
                    waitForSize(22)
                    ui.waitUntil(10000) {
                        val saved = runBlocking { app.readingPreferences().first() }
                        saved == ReadingPreferences(zones = saved.zones, backgroundRgb = customized.backgroundRgb,
                            textRgb = customized.textRgb, volumePages = true)
                    }
                    ui.onNodeWithText("关闭").performClick()
                    ui.waitUntil(15000) { range()?.contains(reflowedStart) == true }
                }
            }
            val saved = runBlocking { app.readingPreferences().first() }
            assertEquals(22, saved.size)
            assertEquals(0, saved.paragraphGap)
            assertEquals(2, saved.indent)
            assertEquals(TapAction.NONE, saved.zones.first())
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun reflowBackToChapterStartReusesForwardPageBoundaries() {
        val file = File.createTempFile("chapter-reflow-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val firstChapter = "第一章 山路\n" + (1..600).joinToString("\n", postfix = "\n") {
            "第${it}段 山路穿过竹林，溪水绕过山石。"
        }
        try {
            file.writeText(firstChapter + "第二章 河岸\n" + "河水漫过木桥。\n".repeat(80))
            db.books().add(Book(uri, "章节回翻测试", 0))
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                ui.awaitReader()
                val body = ui.onNodeWithTag("paged-body")
                fun range() = body.fetchSemanticsNode().config.getOrNull(ReadingRangeKey)
                repeat(12) {
                    val before = checkNotNull(range())
                    ui.readerNext()
                    ui.waitUntil(15000) { range()?.first == before.last + 1 }
                }
                val anchor = checkNotNull(range()).first
                ui.readerMenu()
                ui.onNodeWithText("排版").performClick()
                for ((name, value) in listOf("字号" to 27f, "上边距" to 24f, "下边距" to 2f)) {
                    ui.onNodeWithTag(name).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(value) }
                }
                ui.onNodeWithText("关闭").performClick()
                val started = android.os.SystemClock.elapsedRealtime()
                ui.waitUntil(15000) { range()?.contains(anchor) == true }
                android.util.Log.i("ChapterReflowTest", "中段排版恢复等待 ${android.os.SystemClock.elapsedRealtime() - started} ms")
                var page = checkNotNull(range())
                var turns = 0
                while (page.first > 0 && turns++ < 60) {
                    val before = page
                    body.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .1f, centerY)) }
                    ui.waitUntil(15000) { range()?.last == before.first - 1 }
                    page = checkNotNull(range())
                }
                assertEquals(0L, page.first)
                assertTrue("章首页应包含标题和正文", page.last > firstChapter.indexOf('\n') + 30)
                ui.readerNext()
                ui.waitUntil(15000) { range()?.first == page.last + 1 }
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun onlyStandaloneVolumePageCentersItsTitleAndHitTargets() {
        val file = File.createTempFile("volume-page-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val title = "第一卷 如坠地狱"
        val nextTitle = "第二卷 云开见日"
        try {
            file.writeText("$title\n\n$nextTitle\n这里有正文。\n第一章 开始\n" + "正文继续。".repeat(120))
            db.books().add(Book(uri, "卷标题排版测试", 0))
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                ui.awaitReader()
                val content = ui.onNode(SemanticsMatcher.keyIsDefined(PageRowsKey))
                ui.waitUntil(15_000) { content.fetchSemanticsNode().config[PageRowsKey].first().top > 10f }
                val node = content.fetchSemanticsNode()
                val row = node.config[PageRowsKey].single()
                val left = row.runs.minOf { run -> run.x }
                val right = row.runs.maxOf { run -> run.x + run.shape.advance }
                assertEquals(node.boundsInRoot.width / 2f, (left + right) / 2f, 1f)
                assertEquals(node.boundsInRoot.height / 2f, (row.top + row.bottom) / 2f, 1f)
                val plan = ChineseLayout.Plan(listOf(row), row.bottom)
                val firstRun = row.runs.first()
                val selection = plan.select("$title\n\n", firstRun.x + firstRun.shape.advance / 2f,
                    (row.top + row.bottom) / 2f, 0f, 0f, 0f, node.boundsInRoot.height.toInt(), 0)
                assertEquals(0, selection?.cells?.get(selection.first)?.start)
                assertNull(plan.select("$title\n\n", left + 1f, 1f, 0f, 0f, 0f,
                    node.boundsInRoot.height.toInt(), 0))
                ui.readerNext()
                ui.waitUntil(15_000) { content.fetchSemanticsNode().config[PageRowsKey].size >= 2 }
                assertEquals(0f, content.fetchSemanticsNode().config[PageRowsKey].first().top, .01f)
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun tapsAndSwipesShareWholeLinePages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("line-fit-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        val novel = (0 until 160).joinToString("") { "第${it}行Agyp高低𠀀，" }
        try {
            file.writeText(novel)
            db.books().add(Book(uri, "整行分页", 0))
            ActivityScenario.launch<ReaderActivity>(Intent(context, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                val body = ui.onNodeWithTag("paged-body")
                fun visible(): String {
                    val text = ui.onNode(hasAnyAncestor(hasTestTag("paged-body")) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text))
                    val node = text.fetchSemanticsNode()
                    val rows = node.config[com.zkryn.reader.ui.reader.PageRowsKey]
                    val extra = node.config[com.zkryn.reader.ui.reader.PageLineGapKey]
                    assertTrue(rows.first().top >= 0)
                    assertTrue(rows.last().bottom + extra * rows.lastIndex <= node.boundsInRoot.height + 1)
                    return node.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
                }
                ui.waitUntil(15000) { ui.onAllNodes(hasText("第0行", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                val first = visible()
                val coveredBounds = body.fetchSemanticsNode().boundsInRoot
                val coveredRange = body.fetchSemanticsNode().config[com.zkryn.reader.ui.reader.ReadingRangeKey]
                ui.onNodeWithText("设置").assertDoesNotExist()
                ui.readerMenu()
                ui.onNodeWithText("设置").assertIsDisplayed()
                ui.onNodeWithText("目录").assertIsDisplayed()
                val topMenu = ui.onNodeWithTag("reader-menu-top").fetchSemanticsNode().boundsInRoot
                val bottomMenu = ui.onNodeWithTag("reader-menu-bottom").fetchSemanticsNode().boundsInRoot
                assertEquals(0f, topMenu.top, 1f)
                assertTrue(topMenu.top < coveredBounds.top && bottomMenu.bottom > coveredBounds.bottom)
                assertEquals(coveredBounds, body.fetchSemanticsNode().boundsInRoot)
                assertEquals(coveredRange, body.fetchSemanticsNode().config[com.zkryn.reader.ui.reader.ReadingRangeKey])
                assertEquals(first, visible())
                body.performTouchInput { click(center) }
                ui.onNodeWithText("设置").assertDoesNotExist()
                assertEquals(coveredBounds, body.fetchSemanticsNode().boundsInRoot)
                body.performTouchInput { swipeLeft() }
                val second = visible()
                assertTrue(novel.startsWith(first + second))
                body.performTouchInput { swipeRight() }
                assertEquals(first, visible())
                body.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .9f, height * .5f)) }
                assertEquals(second, visible())
                val joined = StringBuilder(first + second)
                while (joined.length < novel.length) {
                    ui.readerNext()
                    ui.waitUntil(10000) { ui.onAllNodes(hasText(projectBody(novel.substring(joined.length).take(5), true, false).text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
                    val next = visible()
                    assertTrue(novel.startsWith(next, joined.length))
                    joined.append(next)
                }
                assertEquals(novel, joined.toString())
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun longPressSearchesSelectedBodyInBothModes() {
        val file = File.createTempFile("selected-text-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val priorQuery = runBlocking { app.lastBodySearch() }
        try {
            file.writeText("苹果。\n苹果。\n苹。")
            db.books().add(Book(uri, "选区测试", 0))
            for (continuous in listOf(false, true)) {
                runBlocking { app.saveReadingPreferences(ReadingPreferences(continuous = continuous,
                    horizontalMargin = 0, topMargin = 0, indent = 0)) }
                ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                    val tag = if (continuous) "continuous-body" else "paged-body"
                    ui.waitUntil(15_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    if (!continuous) ui.awaitReader()
                    val body = ui.onNodeWithTag(tag)
                    val bounds = body.fetchSemanticsNode().boundsInRoot
                    val down = android.os.SystemClock.uptimeMillis()
                    fun touch(action: Int) {
                        it.onActivity { activity ->
                            val origin = IntArray(2)
                            activity.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(origin)
                            val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(),
                                action, origin[0] + bounds.left + 8, origin[1] + bounds.top + 8, 0)
                            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
                        }
                    }
                    touch(android.view.MotionEvent.ACTION_DOWN)
                    val hold = android.view.ViewConfiguration.getLongPressTimeout().toLong() + 250
                    android.os.SystemClock.sleep(hold)
                    ui.mainClock.advanceTimeBy(hold)
                    val search = app.getString(R.string.selection_search)
                    ui.waitUntil(15_000) { ui.onAllNodes(hasText(search) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                    touch(android.view.MotionEvent.ACTION_UP)
                    ui.onNodeWithText(search).performClick()
                    waitForText(app.getString(R.string.search_result_count, 2))
                    ui.onNodeWithText("苹果").assertIsDisplayed()
                }
            }
        } finally {
            runBlocking { app.saveLastBodySearch(priorQuery) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun continuousSearchCentersMatchAfterEachJump() {
        val file = File.createTempFile("continuous-search-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val priorQuery = runBlocking { app.lastBodySearch() }
        fun findBody(view: android.view.View): ContinuousText? {
            if (view is ContinuousText) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                findBody(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        try {
            val context = "石板路通往山间。\n".repeat(160)
            val text = "第一章 山路\n${context}山间明灯。\n${context}山间明灯。\n$context"
            file.writeText(text)
            db.books().add(Book(uri, "连续搜索测试", 0))
            runBlocking { app.saveReadingPreferences(ReadingPreferences(continuous = true)) }
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                ui.waitUntil(15_000) { ui.onAllNodesWithTag("continuous-body").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("continuous-body").performTouchInput { click(center) }
                ui.onNodeWithText("搜索").performClick()
                ui.onNodeWithText("关键词").performTextReplacement("山间明灯")
                ui.onNodeWithText("搜索").performClick()
                waitForText("共 2 条结果")
                fun assertCentered(offset: Int) {
                    ui.waitUntil(15_000) {
                        var centered = false
                        scene.onActivity { activity ->
                            val view = findBody(activity.window.decorView) ?: return@onActivity
                            val body = view.getChildAt(0) as ReadingTextView
                            val row = body.plan.rows.firstOrNull { offset.toLong() in
                                (body.sourceOffset + it.start) until (body.sourceOffset + it.end) } ?: return@onActivity
                            centered = kotlin.math.abs(row.baseline + body.paddingTop - view.scrollY - view.height / 2f) < view.height * .1f
                        }
                        centered
                    }
                }
                ui.onNodeWithTag("search-match-0").performClick()
                assertCentered(text.indexOf("山间明灯"))
                ui.onNodeWithTag("next-search-match").performClick()
                assertCentered(text.lastIndexOf("山间明灯"))
                ui.onNodeWithTag("continuous-body").performTouchInput { swipeDown() }
                ui.onNodeWithText("返回搜索").performClick()
                ui.onNodeWithTag("search-match-1").performClick()
                assertCentered(text.lastIndexOf("山间明灯"))
                assertEquals(0L, db.books().find(uri)!!.position)
            }
        } finally {
            runBlocking { app.saveLastBodySearch(priorQuery) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun chapterAndBookmarkSwipesKeepBothListPositions() {
        val file = File.createTempFile("directory-swipe-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        try {
            file.writeText((1..40).joinToString("\n") { "第${it}章 山路\n" + "石板路通往山间。".repeat(36) })
            db.books().add(Book(uri, "目录滑动测试", 0))
            val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
            fun openDirectory() {
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                waitForText("第1章 山路")
                ui.onNode(hasText("第1章 山路") and isSelected()).assertIsDisplayed()
            }
            val tabs = ui.onNodeWithTag("contents-tabs")
            val close = ui.onNodeWithText("退出目录")
            ActivityScenario.launch<ReaderActivity>(intent).use {
                openDirectory()
                val pageBounds = tabs.fetchSemanticsNode().boundsInRoot
                val closeBounds = close.fetchSemanticsNode().boundsInRoot
                ui.onNodeWithText("书签").performClick()
                waitForText("还没有书签")
                assertEquals(pageBounds, tabs.fetchSemanticsNode().boundsInRoot)
                assertEquals(closeBounds, close.fetchSemanticsNode().boundsInRoot)
            }
            runBlocking { for (i in 1..40) db.bookmarks().add(Bookmark(uri, i.toLong(), "书签位置 $i")) }
            ActivityScenario.launch<ReaderActivity>(intent).use {
                openDirectory()
                val pageBounds = tabs.fetchSemanticsNode().boundsInRoot
                val closeBounds = close.fetchSemanticsNode().boundsInRoot
                assertTrue(pageBounds.height >= ui.onNodeWithTag("paged-body").fetchSemanticsNode().boundsInRoot.height)
                val chapters = ui.onNodeWithTag("chapter-list")
                val bookmarks = ui.onNodeWithTag("bookmark-list")
                chapters.performTouchInput { swipeUp() }
                ui.onNode(hasText("章节") and isSelected()).assertIsDisplayed()
                val fastScroll = ui.onNodeWithTag("chapter-fast-scroll")
                fastScroll.performTouchInput { swipeDown() }
                waitForText("第40章 山路")
                ui.onNode(hasText("章节") and isSelected()).assertIsDisplayed()
                chapters.performScrollToIndex(24)
                val chapter = ui.onNodeWithText("第25章 山路")
                val chapterTop = chapter.fetchSemanticsNode().boundsInRoot.top
                chapters.performTouchInput { swipeLeft() }
                waitForText("删除")
                assertEquals(pageBounds, tabs.fetchSemanticsNode().boundsInRoot)
                assertEquals(closeBounds, close.fetchSemanticsNode().boundsInRoot)
                bookmarks.performScrollToIndex(24)
                val bookmark = ui.onNodeWithText("书签位置 25")
                val bookmarkTop = bookmark.fetchSemanticsNode().boundsInRoot.top
                bookmarks.performTouchInput { swipeRight() }
                assertEquals(chapterTop, chapter.fetchSemanticsNode().boundsInRoot.top, 1f)
                ui.onNodeWithText("书签").performClick()
                assertEquals(bookmarkTop, bookmark.fetchSemanticsNode().boundsInRoot.top, 1f)
                close.performClick()
                openDirectory()
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun volumeSearchProgressAndBookmarks() {
        val context = app
        val file = File.createTempFile("reading-tools-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        val priorQuery = runBlocking { context.lastBodySearch() }
        val contextLines = "江水东流，经过岸边的树林。\n".repeat(80)
        val text = "第一章 山风\n" + "山风吹来。".repeat(500) + "\n第二章 江水\n" + contextLines +
            "三色琥珀\n" + contextLines + "\n第三章 江岸\n" + contextLines + "三色琥珀落在岸边。"
        val target = text.indexOf("三色琥珀").toLong()
        val last = text.lastIndexOf("三色琥珀").toLong()
        try {
            runBlocking {
                val prefs = ReadingPreferences(backgroundRgb = 0xefdcb0,
                    textRgb = 0x203025, volumePages = true)
                context.saveReadingPreferences(prefs)
                assertEquals(prefs, context.readingPreferences().first())
            }
            file.writeText(text)
            db.books().add(Book(uri, "阅读工具测试", 0))
            val intent = Intent(context, ReaderActivity::class.java).putExtra("bookUri", uri)
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.awaitReader()
                scene.onActivity {
                    val key = android.view.KeyEvent.KEYCODE_VOLUME_DOWN
                    assertTrue(it.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key)))
                    it.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key))
                }
                ui.waitUntil(15000) { db.books().find(uri)!!.position > 0 }
                val origin = db.books().find(uri)!!.position
                val body = ui.onNodeWithTag("paged-body")
                fun range() = body.fetchSemanticsNode().config[ReadingRangeKey]
                fun assertCentered(offset: Long) {
                    val viewport = body.fetchSemanticsNode()
                    val start = viewport.config[ReadingRangeKey].first
                    val content = ui.onNode(hasAnyAncestor(hasTestTag("paged-body")) and
                        SemanticsMatcher.keyIsDefined(com.zkryn.reader.ui.reader.PageRowsKey)).fetchSemanticsNode()
                    val rows = content.config[com.zkryn.reader.ui.reader.PageRowsKey]
                    val index = rows.indexOfFirst { offset in (start + it.start) until (start + it.end) }
                    assertTrue("应包含命中行", index > 0)
                    val row = rows[index]
                    val center = content.boundsInRoot.top + (row.top + row.bottom) / 2f +
                        index * content.config[com.zkryn.reader.ui.reader.PageLineGapKey]
                    assertEquals(viewport.boundsInRoot.center.y, center, viewport.boundsInRoot.height * .15f)
                }
                fun openMenu() {
                    ui.awaitReader()
                    val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
                    body.performSemanticsAction(click) { it() }
                }
                fun openBookmarks() {
                    openMenu()
                    ui.onNodeWithText("目录").performClick()
                    val tabs = ui.onNodeWithTag("contents-tabs")
                    tabs.performTouchInput { swipeLeft() }
                    ui.onNode(hasText("书签") and isSelected()).assertIsDisplayed()
                    tabs.performTouchInput { swipeRight() }
                    ui.onNode(hasText("章节") and isSelected()).assertIsDisplayed()
                    ui.onNodeWithText("书签").performClick()
                }
                openMenu()
                ui.onNodeWithText("搜索").performClick()
                ui.onNodeWithText("关键词").performTextReplacement("三色琥珀")
                ui.onNodeWithText("搜索").performClick()
                waitForText("共 2 条结果")
                ui.onNodeWithTag("search-match-0").performClick()
                ui.awaitReader()
                assertCentered(target)
                val pixels = body.captureToImage().toPixelMap()
                assertTrue("正文应绘制红色命中标记", (0 until pixels.height).any { y ->
                    (0 until pixels.width).any { x ->
                        val color = pixels[x, y]
                        color.red > .55f && color.red > color.green * 1.65f && color.red > color.blue * 1.65f
                    }
                })
                assertEquals(origin, db.books().find(uri)!!.position)
                ui.onNodeWithTag("previous-search-match").assertIsNotEnabled()
                ui.onNodeWithTag("next-search-match").performClick()
                ui.awaitReader()
                assertCentered(last)
                assertEquals(text.length - 1L, range().last)
                ui.onNodeWithTag("next-search-match").assertIsNotEnabled()
                ui.onNodeWithTag("previous-search-match").performClick()
                ui.awaitReader()
                assertCentered(target)
                val bookmarkPosition = range().first
                assertEquals(origin, db.books().find(uri)!!.position)
                openMenu()
                ui.onNodeWithText("搜索").performClick()
                waitForText("共 2 条结果")
                pressSystemBack()
                ui.onNodeWithText("恢复原进度").assertDoesNotExist()
                openMenu()
                ui.onNodeWithText("添加书签").performClick()
                waitForText("已添加书签")
                ui.onNodeWithTag("reader-menu-top").assertIsDisplayed()
                val savedBookmark = runBlocking { db.bookmarks().list(uri).first().single() }
                assertEquals(bookmarkPosition, savedBookmark.position)
                val bookmark = hasText(savedBookmark.excerpt) and hasClickAction() and hasAnyAncestor(isDialog())
                scene.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                ui.onNodeWithTag("reader-menu-top").assertDoesNotExist()
                pressSystemBack()
                waitForText("恢复原进度")
                ui.onNodeWithText("恢复原进度").performClick()
                ui.awaitReader()
                assertTrue(origin in range())
                ui.onNodeWithTag("previous-search-match").assertDoesNotExist()
                openBookmarks()
                ui.waitUntil(15000) { ui.onAllNodes(bookmark).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(bookmark).performClick()
                ui.waitUntil(15000) { db.books().find(uri)!!.position == bookmarkPosition }
                openBookmarks()
                assertTrue(runBlocking { db.bookmarks().list(uri).first().any { it.position == bookmarkPosition } })
                val deleteBookmark = hasText("删除") and hasClickAction() and hasAnyAncestor(isDialog())
                ui.waitUntil(15000) { ui.onAllNodes(deleteBookmark).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(deleteBookmark).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                waitForText("还没有书签")
            }
        } finally {
            runBlocking { context.saveLastBodySearch(priorQuery) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun footerPageCountTracksChapterWithoutMovingBody() {
        val file = File.createTempFile("footer-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        try {
            val chapter = "第一章 " + "小路".repeat(30)
            file.writeText("$chapter\n" + "前面的树林里有一条隐约可见的小路。\n".repeat(190) + "\n第二章 河边\n到河边了。")
            db.books().add(Book(uri, "页脚测试", 0))
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                ui.awaitReader()
                fun waitForNumber(number: Int) {
                    ui.waitUntil(20000) {
                        ui.onAllNodes(hasTestTag("reader-footer-numbers") and hasText("$number/", substring = true))
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                }
                val body = ui.onNodeWithTag("paged-body")
                val bounds = body.fetchSemanticsNode().boundsInRoot
                waitForNumber(1)
                val footer = ui.onNodeWithTag("reader-footer")
                val footerBounds = footer.fetchSemanticsNode().boundsInRoot
                val numbers = ui.onNodeWithTag("reader-footer-numbers").fetchSemanticsNode().boundsInRoot
                val title = ui.onNodeWithText(chapter).fetchSemanticsNode().boundsInRoot
                assertTrue(title.right <= numbers.left)
                assertTrue(numbers.bottom <= footerBounds.bottom)
                scene.onActivity { activity ->
                    val decor = activity.window.decorView
                    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                    val safeBottom = insets!!.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()).bottom
                    assertTrue(footerBounds.bottom <= decor.height - safeBottom + 1)
                    android.util.Log.i("LayoutMatrix", "safeBottom=$safeBottom decor=${decor.height} footer=$footerBounds numbers=$numbers")
                }
                assertEquals(bounds.bottom, footer.fetchSemanticsNode().boundsInRoot.top, 1f)
                assertEquals(bounds, body.fetchSemanticsNode().boundsInRoot)
                ui.readerNext()
                waitForNumber(2)
                assertEquals(bounds, body.fetchSemanticsNode().boundsInRoot)
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun searchListRestoresScrollAfterOpeningResult() {
        val file = File.createTempFile("search-list-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val priorQuery = runBlocking { app.lastBodySearch() }
        try {
            runBlocking { app.saveLastBodySearch("初始搜索词") }
            file.writeText("第一章 山路\n" + (1..60).joinToString("\n") { "夜桥。石板路经过第 ${it} 户人家。" })
            db.books().add(Book(uri, "搜索列表测试", 0))
            val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
            ActivityScenario.launch<ReaderActivity>(intent).use {
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("搜索").performClick()
                waitForText("初始搜索词")
                ui.onNodeWithTag("search-results").assertDoesNotExist()
                val input = ui.onNodeWithText("关键词")
                input.performTextReplacement("夜桥")
                input.performImeAction()
                waitForText("共 60 条结果")
                ui.onNodeWithTag("search-fast-scroll").performTouchInput {
                    swipe(topCenter, bottomCenter)
                }
                ui.onNodeWithTag("search-match-59").assertIsDisplayed()
                ui.onNodeWithTag("search-results").performScrollToIndex(30)
                val anchor = ui.onNodeWithTag("search-match-30")
                val top = anchor.fetchSemanticsNode().boundsInRoot.top
                anchor.performClick()
                ui.awaitReader()
                val body = ui.onNodeWithTag("paged-body")
                val temporary = body.fetchSemanticsNode().config[ReadingRangeKey]
                val origin = db.books().find(uri)!!.position
                assertTrue(temporary.first > origin)
                ui.onNodeWithText("返回搜索").performClick()
                waitForText("共 60 条结果")
                ui.onNodeWithText("恢复原进度").assertDoesNotExist()
                ui.onNodeWithText("夜桥").assertIsDisplayed()
                anchor.assertIsDisplayed()
                assertEquals(top, anchor.fetchSemanticsNode().boundsInRoot.top, 1f)
                pressSystemBack()
                ui.awaitReader()
                assertEquals(temporary, body.fetchSemanticsNode().config[ReadingRangeKey])
                assertEquals(origin, db.books().find(uri)!!.position)
                ui.onNodeWithText("退出搜索").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                waitForText("恢复原进度")
                pressSystemBack()
                ui.waitUntil(15_000) { ui.onAllNodesWithText("恢复原进度").fetchSemanticsNodes().isEmpty() }
                ui.onNodeWithText("返回搜索").performClick()
                input.performTextReplacement("尚未提交")
                pressSystemBack()
                assertEquals("夜桥", runBlocking { app.lastBodySearch() })
                ui.onNodeWithText("返回搜索").performClick()
                waitForText("夜桥")
                anchor.assertIsDisplayed()
                ui.onNodeWithText("退出搜索").performClick()
                ui.onNodeWithText("恢复原进度").assertIsDisplayed()
                pressSystemBack()
                anchor.assertIsDisplayed()
                ui.onNodeWithText("退出搜索").performClick()
                ui.onNodeWithText("保留当前位置").performClick()
                ui.awaitReader()
                ui.waitUntil(15000) { db.books().find(uri)!!.position == temporary.first }
                ui.onNodeWithText("返回搜索").assertDoesNotExist()
            }
            ActivityScenario.launch<ReaderActivity>(intent).use {
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("搜索").performClick()
                waitForText("夜桥")
                ui.onNodeWithTag("search-results").assertDoesNotExist()
                val input = ui.onNodeWithText("关键词")
                input.performClick()
                input.performTextReplacement("石板路")
                input.performKeyInput { pressKey(Key.Enter) }
                waitForText("共 60 条结果")
                ui.waitUntil(15_000) { runBlocking { app.lastBodySearch() } == "石板路" }
                ui.onNodeWithText("退出搜索").performClick()
                ui.awaitReader()
                ui.onNodeWithText("恢复原进度").assertDoesNotExist()
            }
        } finally {
            runBlocking { app.saveLastBodySearch(priorQuery) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun turnJumpAndReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("reader-test-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        val start = Intent(context, ReaderActivity::class.java).putExtra("bookUri", uri)
        try {
            file.writeText("第一章 春\n" + "春".repeat(900) + "\n第二章 秋\n秋风")
            db.books().add(Book(uri, "阅读测试", 0))
            ActivityScenario.launch<ReaderActivity>(start).use {
                ui.awaitReader()
                ui.readerNext()
                ui.waitUntil(10000) { db.books().find(uri)!!.position > 0 }
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                ui.onNodeWithText("第二章 秋").performClick()
                waitForText("第二章 秋\n秋风")
                val rows = ui.onNodeWithText("第二章 秋\n秋风").fetchSemanticsNode()
                    .config[com.zkryn.reader.ui.reader.PageRowsKey]
                assertEquals(0, rows.first().start)
                assertEquals("第二章 秋\n".length, rows.first().end)
                assertTrue(rows.first().runs.all { it.shape.paint.typeface.isBold })
                assertTrue(rows.last().runs.none { it.shape.paint.typeface.isBold })
            }
            assertEquals(100, db.books().find(uri)!!.progress)
            val cache = com.zkryn.reader.data.ReaderCache.from(context)
            val directory = cache.acquire(uri).use { it.directory() }
            assertTrue(directory.listFiles()?.any { it.extension == "idx" } == true)
            cache.removeBook(uri)
            ui.waitUntil(10_000) { !directory.exists() }
            ActivityScenario.launch<ReaderActivity>(start).use {
                waitForText("第二章 秋\n秋风")
                assertTrue(directory.listFiles()?.any { it.extension == "idx" } == true)
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }
}
