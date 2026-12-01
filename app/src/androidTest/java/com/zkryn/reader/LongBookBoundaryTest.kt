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
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.zkryn.reader.ui.reader.ReadingTextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.reader.IndexedText
import com.zkryn.reader.reader.chapterPage
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.projectBody
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveReadingPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import java.io.File

class LongBookBoundaryTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun scrollView(view: View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            scrollView(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test fun readThreeBoundariesWithoutDirectoryJumps() {
        val args = InstrumentationRegistry.getArguments()
        val sample = args.getString("sample") ?: return Assume.assumeTrue(false)
        require(sample.matches(Regex("""/sdcard/Download/[\p{L}\p{N}_.-]+\.txt""")))
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val file = File.createTempFile("boundary-", ".txt", ctx.cacheDir)
        val db = ShelfDatabase.open(ctx)
        val uri = Uri.fromFile(file).toString()
        val prior = runBlocking { ctx.readingPreferences().first() }
        runBlocking { ctx.saveReadingPreferences(ReadingPreferences()) }
        try {
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("cat $sample")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val chapters = IndexedText(file.inputStream(), "自动", "").use { doc ->
                doc.scanUntil(Long.MAX_VALUE)
                doc.chapters.filter { it.title.matches(Regex("""第\d+章.*""")) }.drop(1).take(3)
            }
            Assert.assertEquals(3, chapters.size)
            db.books().add(Book(uri, "跨章验收", 0))
            for (continuous in listOf(false, true)) {
                db.books().saveReading(uri, (chapters.first().offset - 500).coerceAtLeast(0), 0, "自动", "")
                ActivityScenario.launch<ReaderActivity>(Intent(ctx, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                    ui.awaitReader(60000)
                    if (continuous) {
                        ui.readerMenu()
                        ui.onNodeWithText("设置").performClick()
                        ui.onNodeWithText("阅读方式：点击翻页").performClick()
                        ui.onNodeWithText("关闭").performClick()
                    }
                    var scrollHeight: Int? = null
                    for (chapter in chapters) {
                        ui.waitUntil(120000) {
                            ui.onNodeWithTag("reader-loading").assertDoesNotExist()
                            if (continuous) {
                                var visible = false
                                scene.onActivity { activity ->
                                    scrollView(activity.window.decorView)?.let { scroll ->
                                        if (scrollHeight == null) scrollHeight = scroll.height
                                        Assert.assertEquals(scrollHeight, scroll.height)
                                        val body = scroll.getChildAt(0) as ReadingTextView
                                        val plan = body.plan
                                        if (plan.rows.isEmpty()) return@let
                                        val y = (scroll.scrollY - body.paddingTop).toFloat()
                                        val top = plan.rows[plan.lineAt(y)].start
                                        val end = plan.rows[plan.lineAt(y + scroll.height)].end
                                        visible = body.contentDescription.subSequence(top, end).contains(chapter.title)
                                        if (!visible) scroll.scrollBy(0, scroll.height / 2)
                                    }
                                }
                                SystemClock.sleep(45)
                                visible
                            } else {
                                val titleVisible = ui.onAllNodes(hasText(chapter.title.trimEnd('。', '！', '？'), substring = true))
                                    .fetchSemanticsNodes().isNotEmpty()
                                val position = db.books().find(uri)!!.position
                                check(position <= chapter.offset) {
                                    "正文位置 $position 已越过章首 ${chapter.offset}（${chapter.title}）"
                                }
                                if (titleVisible) position == chapter.offset else {
                                    if (ui.onAllNodes(readyReader).fetchSemanticsNodes().isNotEmpty()) ui.readerNext()
                                    false
                                }
                            }
                        }
                        android.util.Log.i("TxtBoundary", "滚动=$continuous，已读入 " + chapter.title)
                    }
                }
            }
        } finally {
            runBlocking { ctx.saveReadingPreferences(prior) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun thirtyConsecutivePagesFillViewport() {
        val sample = InstrumentationRegistry.getArguments().getString("sample") ?: return Assume.assumeTrue(false)
        require(sample.matches(Regex("""/sdcard/Download/[\p{L}\p{N}_.-]+\.txt""")))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("paging-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        val prior = runBlocking { context.readingPreferences().first() }
        try {
            runBlocking { context.saveReadingPreferences(ReadingPreferences()) }
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $sample")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            IndexedText(file.inputStream(), "自动", "").use { doc ->
                doc.scanUntil(Long.MAX_VALUE)
                val initial = doc.chapters.first { it.title.startsWith("第0002章") }.offset
                db.books().add(Book(uri, "长篇整屏分页验收", 0, position = initial))
                val body = ui.onNodeWithTag("paged-body")
                val text = ui.onNode(hasAnyAncestor(hasTestTag("paged-body")) and
                    SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text))
                ActivityScenario.launch<ReaderActivity>(Intent(context, ReaderActivity::class.java).putExtra("bookUri", uri)).use {
                    var expected = initial
                    var fullPages = 0
                    var bodyHeight: Float? = null
                    var maxTailRatio = 0f
                    var maxExtraRatio = 0f
                    var capLimited = 0
                    val settings = ReadingPreferences()
                    val metrics = context.resources.displayMetrics
                    fun sp(value: Int) = android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP, value.toFloat(), metrics
                    )
                    val engine = com.zkryn.reader.ui.reader.ChineseLayout(
                        settings, sp(settings.size), sp(settings.tracking), sp(settings.lineGap), sp(settings.paragraphGap)
                    )
                    repeat(35) { index ->
                        ui.waitUntil(30000) {
                            ui.onNodeWithTag("reader-loading").assertDoesNotExist()
                            ui.onAllNodes(readyReader).fetchSemanticsNodes().isNotEmpty() &&
                                db.books().find(uri)!!.position >= expected
                        }
                        val range = body.fetchSemanticsNode().config[ReadingRangeKey]
                        val actualStart = range.first
                        val pageEnd = range.last + 1
                        Assert.assertEquals("第${index + 1}页正文偏移", expected, actualStart)
                        val node = text.fetchSemanticsNode()
                        val rows = node.config[com.zkryn.reader.ui.reader.PageRowsKey]
                        val extra = node.config[com.zkryn.reader.ui.reader.PageLineGapKey]
                        val drawnHeight = rows.last().bottom + rows.lastIndex * extra
                        val shown = node.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
                        val source = doc.page(actualStart, limit = (pageEnd - actualStart).toInt())
                        for (row in rows.drop(1)) {
                            if (source.text.getOrNull(row.start - 1) != '\n') {
                                Assert.assertFalse(source.text[row.start] in "，。！？：；、）】》”")
                            }
                        }
                        Assert.assertEquals(pageEnd, source.end)
                        Assert.assertEquals(projectBody(source.text.removeSuffix("\n"), !source.paragraphStart, settings.indent > 0).text, shown)
                        expected = pageEnd
                        val chapterEnd = doc.chapters.binarySearchBy(expected) { it.offset } >= 0
                        val height = body.fetchSemanticsNode().boundsInRoot.height
                        if (bodyHeight == null) bodyHeight = height
                        Assert.assertEquals(bodyHeight, height)
                        val usable = node.boundsInRoot.height
                        Assert.assertTrue("第${index + 1}页正文超出显示区", drawnHeight <= usable + 1)
                        if (!chapterEnd) {
                            Assert.assertTrue("第${index + 1}页留白过大，正文 ${drawnHeight}px / ${height}px",
                                drawnHeight >= height * .75f)
                            fullPages++
                            val window = doc.chapterPage(actualStart, limit = (pageEnd - actualStart).toInt() + 512)
                            val headings = com.zkryn.reader.reader.headingRanges(doc.chapters, window.start, window.text.length)
                            val lookahead = engine.plan(window.text, !window.paragraphStart, headings, node.boundsInRoot.width.toInt())
                            val nextRow = lookahead.rows.first { window.start + it.end > pageEnd }
                            Assert.assertTrue("第${index + 1}页仍能容纳下一行", nextRow.bottom > usable - 1)
                            val tail = (usable - drawnHeight).coerceAtLeast(0f) / engine.baselineStep
                            val ratio = extra / engine.baselineStep
                            Assert.assertTrue("第${index + 1}页超出 10% 行间上限", ratio <= .1001f)
                            if (tail > .151f) {
                                Assert.assertEquals("页尾超出 15% 时应已达到行间上限", .1f, ratio, .001f)
                                capLimited++
                            }
                            maxTailRatio = maxOf(maxTailRatio, tail)
                            maxExtraRatio = maxOf(maxExtraRatio, ratio)
                        } else {
                            Assert.assertEquals(0f, extra, .001f)
                        }
                        ui.readerNext()
                    }
                    Assert.assertTrue("普通正文页数量不足", fullPages >= 30)
                    android.util.Log.i("TxtBoundary", "连续核对 35 页，普通正文页 $fullPages 页，最大页尾比 $maxTailRatio，最大行间增量比 $maxExtraRatio，上限约束 $capLimited 页")
                }
            }
        } finally {
            runBlocking { context.saveReadingPreferences(prior) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }
}
