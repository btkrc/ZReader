package com.zkryn.reader

import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.reader.IndexedText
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
                                        val body = scroll.getChildAt(0) as TextView
                                        val lines = body.layout ?: return@let
                                        val top = lines.getLineStart(lines.getLineForVertical(scroll.scrollY))
                                        val end = lines.getLineEnd(lines.getLineForVertical(scroll.scrollY + scroll.height))
                                        visible = body.text.subSequence(top, end).toString().replace("\u2060", "").contains(chapter.title)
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
                        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                        text.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
                        val layout = layouts.single()
                        val shown = layout.layoutInput.text.text
                        for (line in 1 until layout.lineCount) {
                            val at = layout.getLineStart(line)
                            if (shown.getOrNull(at - 1) != '\n') {
                                val first = shown.drop(at).firstOrNull { it != '\u2060' }
                                Assert.assertTrue("第${index + 1}页出现标点孤行", first == null || first !in "，。！？：；、）】》”")
                            }
                        }
                        val source = doc.page(actualStart, limit = (pageEnd - actualStart).toInt())
                        Assert.assertEquals(pageEnd, source.end)
                        Assert.assertEquals(projectBody(source.text.removeSuffix("\n"), !source.paragraphStart, false).text, shown)
                        expected = pageEnd
                        val chapterEnd = doc.chapters.binarySearchBy(expected) { it.offset } >= 0
                        val height = body.fetchSemanticsNode().boundsInRoot.height
                        if (bodyHeight == null) bodyHeight = height
                        Assert.assertEquals(bodyHeight, height)
                        Assert.assertTrue("第${index + 1}页正文超出显示区", layout.size.height <= height + 1)
                        if (!chapterEnd) {
                            Assert.assertTrue("第${index + 1}页留白过大，正文 ${layout.size.height}px / ${height}px",
                                layout.size.height >= height * .75f)
                            fullPages++
                        }
                        ui.readerNext()
                    }
                    Assert.assertTrue("普通正文页数量不足", fullPages >= 30)
                    android.util.Log.i("TxtBoundary", "连续核对 35 页，普通正文页 $fullPages 页")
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
