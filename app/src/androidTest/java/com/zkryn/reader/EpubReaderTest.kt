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
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.reader.EpubArchive
import com.zkryn.reader.reader.EpubText
import com.zkryn.reader.reader.headingRanges
import com.zkryn.reader.reader.resolveEpub
import com.zkryn.reader.ui.reader.PageRowsKey
import com.zkryn.reader.ui.reader.PageTurnAnimation
import com.zkryn.reader.ui.reader.PageLineGapKey
import com.zkryn.reader.ui.reader.ChineseLayout
import com.zkryn.reader.ui.reader.centerEpubImages
import com.zkryn.reader.ui.reader.ReadingTextView
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.lastBodySearch
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveLastBodySearch
import com.zkryn.reader.ui.reader.saveReadingPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubReaderTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openImageSample(): ParcelFileDescriptor.AutoCloseInputStream {
        val sample = InstrumentationRegistry.getArguments().getString("imageSample")
        org.junit.Assume.assumeNotNull(sample)
        val path = checkNotNull(sample)
        require(path.matches(Regex("""/sdcard/Download/[\p{L}\p{N}_.-]+\.epub""")))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("cat $path"))
    }

    @Test fun scansAnthologyThroughFinalSpineItem() {
        val path = InstrumentationRegistry.getArguments().getString("anthologySample")
        org.junit.Assume.assumeNotNull(path)
        require(path == "/sdcard/Download/zreader-toc-audit.epub")
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cat $path")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val archive = EpubArchive.open(input, app.cacheDir)
            EpubText(archive, eager = false) {}.use { book ->
                while (!book.complete) book.scanNext {}
                assertTrue(archive.toc.isNotEmpty())
                assertTrue(book.chapters.map { it.title }.containsAll(archive.toc.map { it.name }))
            }
        }
    }

    @Test fun imageHeavyBookKeepsLoadingAcrossForwardAndReverseWindows() {
        openImageSample().use { input ->
            EpubText(EpubArchive.open(input, app.cacheDir)) {}.use { book ->
                val body = book.page(0, limit = book.length.toInt()).text
                val offsets = body.indices.filter { body[it] == '\uFFFC' }.take(40)
                assertEquals(40, offsets.size)
                val first = book.prepareImages(book.page(offsets.first().toLong(), limit = 1))
                val firstImage = first.images.getValue(first.start)
                for (backwards in listOf(false, true, false)) {
                    for (offset in if (backwards) offsets.asReversed() else offsets) {
                        val at = offset.toLong()
                        val edge = if (backwards) at + 1 else at
                        val window = book.prepareImages(book.page(edge, backwards, 1), backwards)
                        assertNotNull("图片位置 $at，反向 $backwards", book.decoration(at, window.images)?.image)
                    }
                }
                assertSame(firstImage, book.decoration(first.start, first.images)?.image)
                assertFalse(firstImage.isRecycled)
                val dense = book.page(offsets.first().toLong(), limit = offsets.last() - offsets.first() + 1)
                var checks = 0
                assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                    book.prepareImages(dense) {
                        if (++checks == 2) throw kotlinx.coroutines.CancellationException()
                    }
                }
                val forward = book.prepareImages(dense)
                val reverse = book.prepareImages(dense, backwards = true)
                assertEquals(offsets.take(4).map(Int::toLong), forward.images.keys.sorted())
                assertEquals(offsets.takeLast(4).map(Int::toLong), reverse.images.keys.sorted())
                assertEquals(body.substring(forward.start.toInt(), forward.end.toInt()), forward.text)
                assertEquals(body.substring(reverse.start.toInt(), reverse.end.toInt()), reverse.text)
            }
        }
    }

    @Test fun imageHeavyBookRendersImagesDuringRepeatedDirectionChanges() {
        val input = openImageSample()
        val file = File.createTempFile("epub-image-ui-", ".epub", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val prior = runBlocking { app.readingPreferences().first() }
        try {
            input.use { stream -> file.outputStream().use { stream.copyTo(it) } }
            val source = EpubText(EpubArchive.open(file.inputStream(), app.cacheDir), eager = false) {}.use { book ->
                book.scanUntil(4000) {}
                book.page(0, limit = book.length.toInt()).text
            }
            val start = source.indexOf('\uFFFC')
            assertTrue(start >= 0)
            val mode = InstrumentationRegistry.getArguments().getString("epubAnimation")
                ?.let(PageTurnAnimation::valueOf) ?: PageTurnAnimation.NONE
            runBlocking { app.saveReadingPreferences(ReadingPreferences(pageTurnAnimation = mode)) }
            db.books().add(Book(uri, "鬼吹灯全集", 0, position = start.toLong(), format = "EPUB"))
            val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
            ActivityScenario.launch<ReaderActivity>(intent).use {
                ui.awaitReader(60000)
                val body = ui.onNodeWithTag("paged-body")
                val readerText = ui.onNode(hasAnyAncestor(hasTestTag("paged-body")) and
                    SemanticsMatcher.keyIsDefined(PageRowsKey))
                if (mode != PageTurnAnimation.NONE) {
                    // 首屏封面可早于下一章就绪，待邻页可翻后再截取拖动帧。
                    ui.readerMenu()
                    ui.waitUntil(60000) {
                        ui.onAllNodes(hasText("目录") and hasStateDescription("目录可用")).fetchSemanticsNodes().isNotEmpty()
                    }
                    ui.readerMenu()
                    ui.onNodeWithText("目录").assertDoesNotExist()
                    assertTrue(readerText.fetchSemanticsNode().config[PageRowsKey].any { row ->
                        row.runs.any { it.shape.image != null }
                    })
                    ui.assertWholePageMovesAndCancels(mode)
                }
                var checkedImages = 0
                val directions = List(20) { true } + List(12) { false } + List(12) { true }
                for ((index, forward) in directions.withIndex()) {
                    val before = body.fetchSemanticsNode().config[ReadingRangeKey]
                    android.util.Log.i("EpubTurnTest", "轮次=$index 向前=$forward 范围=$before 动画=$mode")
                    assertTrue(before.last < source.length)
                    val expected = source.substring(before.first.toInt(), before.last.toInt() + 1).count { it == '\uFFFC' }
                    val actual = readerText.fetchSemanticsNode().config[PageRowsKey].sumOf { row ->
                        row.runs.count { it.shape.image != null }
                    }
                    assertEquals("页面正文范围 $before", expected, actual)
                    checkedImages += actual
                    fun turn() = body.performTouchInput { click(Offset(width * if (forward) .9f else .1f, height * .5f)) }
                    if (mode != PageTurnAnimation.NONE) turn()
                    ui.waitUntil(15000) {
                        val node = ui.onAllNodes(readyReader).fetchSemanticsNodes().singleOrNull()
                            ?: return@waitUntil false
                        val range = node.config[ReadingRangeKey]
                        if (range != before) return@waitUntil if (forward) range.first > before.first else range.first < before.first
                        // 动画模式会保留快速输入，这里每个方向只提交一次。
                        if (mode == PageTurnAnimation.NONE) turn()
                        false
                    }
                }
                assertTrue("实际渲染了 $checkedImages 张图片", checkedImages >= 20)
            }
        } finally {
            runBlocking { app.saveReadingPreferences(prior) }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun opensEpub2AndEpub3WithNavigationAndStyles() {
        for (version in listOf(2, 3)) {
            val data = fixture(version)
            EpubArchive.open(data.inputStream(), app.cacheDir).use { archive ->
                assertEquals("本地书", archive.metadata.title)
                assertEquals("作者", archive.metadata.author)
                assertEquals("OPS/art.png", archive.metadata.cover)
                assertEquals(listOf("OPS/a.xhtml", "OPS/b.xhtml"), archive.spine.map { it.target })
                EpubText(archive) {}.let { text ->
                    val window = text.prepareImages(text.page(0, limit = text.length.toInt()))
                    val content = window.text
                    assertTrue(content.indexOf("第一章") < content.indexOf("第二章"))
                    assertFalse(content.contains("恶意内容"))
                    assertEquals(listOf("第一章", "第二章"), text.chapters.map { it.title })
                    val title = text.decoration(content.indexOf("第一章").toLong())!!.style
                    assertTrue(title.bold)
                    assertFalse(title.italic || title.underline || title.strike)
                    val word = text.decoration(content.indexOf("格式").toLong())!!.style
                    assertTrue(word.bold && word.italic)
                    assertNull(word.font)
                    assertNull(word.color)
                    assertEquals(1f, word.sizeScale, .001f)
                    val imageOffset = content.indexOf('\uFFFC')
                    assertNotNull(text.decoration(imageOffset.toLong(), window.images)!!.image)
                    val engine = ChineseLayout(ReadingPreferences(family = 3), 22f, 0f, 4f, 0f)
                    val plan = engine.plan(content, false, emptyList(), 120,
                        decoration = { text.decoration(it.toLong(), window.images) }, imageHeight = 8).centerEpubImages(120)
                    val image = plan.rows.single { row -> row.runs.any { it.shape.image != null } }.runs.single()
                    assertEquals(16f, image.shape.advance, .01f)
                    assertEquals(8f, image.shape.above, .01f)
                    assertEquals(52f, image.x, .01f)
                    val emphasized = plan.rows.flatMap { it.runs }.first { it.shape.paint.typeface.isItalic }
                    assertEquals(android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE,
                        android.graphics.Typeface.BOLD_ITALIC), emphasized.shape.paint.typeface)
                    assertEquals(22f, emphasized.shape.paint.textSize, .01f)
                    assertNull(emphasized.shape.ink)
                }
            }
        }
    }

    @Test fun titleBreakKeepsChapterNameOnSameLineAndPreservesBodyOffsets() {
        val html = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h3 id="one"><span>第1章</span><br/>白粥一样的生活</h3><p>正文<br/>下一行</p></body></html>"""
        val title = "第1章 白粥一样的生活"
        for (version in listOf(2, 3)) {
            val data = fixture(version, mapOf("OPS/a.xhtml" to html.encodeToByteArray()))
            EpubText(EpubArchive.open(data.inputStream(), app.cacheDir)) {}.use { text ->
                assertEquals(title.length, text.chapters.first().headingLength)
                assertTrue(text.page(0).text.startsWith("$title\n正文\n下一行\n"))
                assertTrue(text.page("第1章\n白粥一样的生活\n".length.toLong()).text.startsWith("正文"))
                val raw = text.page(0).text
                val headings = headingRanges(text.chapters, 0, raw.length)
                for (size in 20..26) {
                    val engine = ChineseLayout(ReadingPreferences(size = size, indent = 2),
                        size.toFloat(), 0f, 0f, 0f)
                    for (width in listOf(size * 7, size * 20)) {
                        val rows = engine.plan(raw, false, headings, width,
                            decoration = { text.decoration(it.toLong()) }).rows
                        val titleRows = rows.takeWhile { it.start <= title.lastIndex }
                        assertEquals(width == size * 7, titleRows.size > 1)
                        assertTrue(titleRows.all { it.runs.first().x == 0f && it.runs.all { run -> run.shape.paint.typeface.isBold } })
                        assertEquals(title, titleRows.flatMap { it.runs }.joinToString("") { it.shape.text })
                        assertEquals(size * 2f, rows[titleRows.size].runs.first().x, .001f)
                    }
                }
            }
        }
    }

    @Test fun oldTitleCacheIsRebuiltWithoutMovingSavedBodyPosition() {
        val html = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h3 id="one">第1章<br/>白粥一样的生活</h3><p>这里是正文。</p></body></html>"""
        val data = fixture(3, mapOf("OPS/a.xhtml" to html.encodeToByteArray()))
        val cache = File.createTempFile("epub-title-version-", ".idx", app.cacheDir)
        val oldPrefix = "第1章\n白粥一样的生活\n"
        val savedOffset = oldPrefix.length.toLong()
        fun open() = EpubText(EpubArchive.open(data.inputStream(), app.cacheDir), cache, eager = false) {}
        try {
            open().use { book ->
                book.scanUntil(Long.MAX_VALUE) {}
                book.persist()
            }
            RandomAccessFile(cache, "rw").use { old ->
                old.writeInt(0x45505A33)
                old.seek(12L + "第1章".encodeToByteArray().size)
                old.writeByte('\n'.code)
            }
            open().use { book ->
                assertFalse(book.hasCompleteCache)
                assertEquals(0L, book.length)
                book.scanUntil(Long.MAX_VALUE) {}
                assertTrue(book.page(savedOffset).text.startsWith("这里是正文。"))
                book.persist()
            }
            open().use { book ->
                assertTrue(book.hasCompleteCache)
                assertTrue(book.page(0).text.startsWith("第1章 白粥一样的生活\n"))
                assertTrue(book.page(savedOffset).text.startsWith("这里是正文。"))
            }
        } finally { cache.delete() }
    }

    @Test fun coldIndexResumesFromItsCheckpointAndWarmOpenKeepsOffsets() {
        val source = fixture(3)
        val cache = File.createTempFile("epub-checkpoint-", ".idx", app.cacheDir)
        try {
            lateinit var first: com.zkryn.reader.reader.Page
            EpubText(EpubArchive.open(source.inputStream(), app.cacheDir), cache, eager = false) {}.use { cold ->
                assertEquals(0L, cold.length)
                cold.scanUntil(0) {}
                assertFalse(cold.complete)
                assertEquals(listOf("第一章"), cold.chapters.map { it.title })
                first = cold.page(0)
                val image = first.text.indexOf('\uFFFC').toLong()
                assertNull(cold.decoration(image)?.image)
                val prepared = cold.prepareImages(first)
                assertNotNull(cold.decoration(image, prepared.images)?.image)
                cold.persist()
            }
            var secondOffset = 0L
            EpubText(EpubArchive.open(source.inputStream(), app.cacheDir), cache, eager = false) {}.use { resumed ->
                assertFalse(resumed.complete)
                assertEquals(first, resumed.page(0))
                resumed.scanUntil(Long.MAX_VALUE) {}
                secondOffset = resumed.chapters.last().offset
                assertTrue(resumed.page(secondOffset).text.startsWith("第二章"))
                resumed.persist()
            }
            EpubText(EpubArchive.open(source.inputStream(), app.cacheDir), cache, eager = false) {}.use { warm ->
                assertTrue(warm.complete)
                assertEquals(secondOffset, warm.chapters.last().offset)
                assertTrue(warm.page(secondOffset).text.startsWith("第二章"))
            }
        } finally { cache.delete() }
    }

    @Test fun rejectsUnsafeArchiveAndSkipsExternalReferences() {
        for (extra in mapOf(
            "../escaped" to "禁止路径".encodeToByteArray(),
            "huge.txt" to ByteArray(2 * 1024 * 1024),
            "META-INF/encryption.xml" to """<encryption><EncryptedData><EncryptionMethod Algorithm="urn:drm"/><CipherReference URI="OPS/a.xhtml"/></EncryptedData></encryption>""".encodeToByteArray(),
            "META-INF/container.xml" to """<!DOCTYPE container [<!ENTITY xxe SYSTEM "file:///proc/version">]><container>&xxe;</container>""".encodeToByteArray()
        )) {
            assertThrows(IOException::class.java) { EpubArchive.open(fixture(3, mapOf(extra.key to extra.value)).inputStream(), app.cacheDir).close() }
        }
        assertThrows(IOException::class.java) { EpubArchive.open(byteArrayOf(1, 2).inputStream(), app.cacheDir).close() }
        assertNull(resolveEpub("OPS/a.xhtml", "https://example.invalid/text"))
        assertNull(resolveEpub("OPS/a.xhtml", "%2e%2e/%2e%2e/evil"))
        assertEquals("art.png", resolveEpub("OPS/a.xhtml", "../art.png#pixel")?.path)
    }

    @Test fun sharedReaderDisplaysRichEpubAndRestoresPosition() {
        val file = File.createTempFile("epub-reader-", ".epub", app.cacheDir).apply { writeBytes(fixture(3)) }
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val prior = runBlocking { app.readingPreferences().first() }
        val priorQuery = runBlocking { app.lastBodySearch() }
        val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
        try {
            runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
            db.books().add(Book(uri, "本地书", 0, format = "EPUB", author = "作者"))
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.awaitReader()
                val body = ui.onNode(hasAnyAncestor(hasTestTag("paged-body")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                val node = body.fetchSemanticsNode()
                val rows = node.config[PageRowsKey]
                val image = rows.single { row -> row.runs.any { it.shape.image != null } }.runs.single()
                assertEquals((node.boundsInRoot.width - image.shape.advance) / 2f, image.x, .01f)
                assertEquals(32f, image.shape.advance, .01f)
                assertEquals(0f, node.config[PageLineGapKey], .001f)
                assertTrue(rows.any { row -> row.runs.any { it.shape.paint.typeface.isItalic } })
                ui.readerMenu()
                ui.onNodeWithText("搜索").performClick()
                ui.onNodeWithText("关键词").performTextReplacement("其余正文")
                ui.onNodeWithText("搜索").performClick()
                ui.waitUntil(15_000) { ui.onAllNodesWithTag("search-match-0").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("search-match-0").performClick()
                ui.awaitReader()
                assertEquals(0, db.books().find(uri)!!.position.toInt())
                scene.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                ui.onNodeWithText("保留当前位置").performClick()
                ui.awaitReader()
                ui.waitUntil(15_000) { db.books().find(uri)!!.position > 0 }
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                ui.onNode(hasText("第二章") and isSelected()).assertIsDisplayed()
                ui.onAllNodesWithText("第一章").filterToOne(hasClickAction()).performClick()
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                ui.onAllNodesWithText("第二章").filterToOne(hasClickAction()).performClick()
                ui.awaitReader()
                ui.waitUntil(15000) { db.books().find(uri)!!.position > 0 }
                ui.readerMenu()
                ui.onNodeWithText("目录").performClick()
                ui.onNode(hasText("第二章") and isSelected()).assertIsDisplayed()
            }
            val saved = db.books().find(uri)!!.position
            val cache = com.zkryn.reader.data.ReaderCache.from(app)
            val directory = cache.acquire(uri).use { it.directory() }
            cache.removeBook(uri)
            ui.waitUntil(10_000) { !directory.exists() }
            assertTrue(file.isFile)
            runBlocking { app.saveReadingPreferences(ReadingPreferences(continuous = true)) }
            ActivityScenario.launch<ReaderActivity>(intent).use {
                ui.waitUntil(15000) { ui.onAllNodesWithTag("reader-footer-numbers").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("reader-footer-numbers").assertExists()
                assertEquals(saved, db.books().find(uri)!!.position)
            }
            db.books().saveReading(uri, 0, 0, "自动", "")
            ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                ui.waitUntil(15000) { ui.onAllNodesWithTag("reader-footer-numbers").fetchSemanticsNodes().isNotEmpty() }
                fun findBody(view: android.view.View): ReadingTextView? {
                    if (view is ReadingTextView) return view
                    if (view is android.view.ViewGroup) for (index in 0 until view.childCount) {
                        findBody(view.getChildAt(index))?.let { return it }
                    }
                    return null
                }
                ui.waitUntil(15000) {
                    var visible = false
                    scene.onActivity { activity ->
                        val view = findBody(activity.window.decorView) ?: return@onActivity
                        val run = view.plan.rows.flatMap { it.runs }.firstOrNull { it.shape.image != null } ?: return@onActivity
                        val width = view.width - view.paddingLeft - view.paddingRight
                        assertEquals((width - run.shape.advance) / 2f, run.x, .01f)
                        assertEquals(32f, run.shape.advance, .01f)
                        visible = true
                    }
                    visible
                }
            }
        } finally {
            runBlocking {
                app.saveReadingPreferences(prior)
                app.saveLastBodySearch(priorQuery)
            }
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }

    @Test fun dragAfterLongPressAndCrossHandleInBothFormatsAndModes() {
        val firstLine = "春夏秋冬东西南北"
        val secondLine = "甲乙丙丁"
        val prior = runBlocking { app.readingPreferences().first() }
        val db = ShelfDatabase.open(app)
        try {
            for (epub in listOf(false, true)) {
                val format = if (epub) "EPUB" else "TXT"
                val file = File.createTempFile("selection-", "." + format.lowercase(), app.cacheDir)
                val uri = Uri.fromFile(file).toString()
                try {
                    val lines = listOf(firstLine, secondLine) + List(100) { "测试滚动位置。" }
                    if (epub) {
                        val html = "<html xmlns='http://www.w3.org/1999/xhtml'><body>" +
                            lines.joinToString("") { "<p>$it</p>" } + "</body></html>"
                        file.writeBytes(fixture(3, mapOf("OPS/a.xhtml" to html.encodeToByteArray())))
                    } else file.writeText(lines.joinToString("\n"))
                    db.books().add(Book(uri, "选区测试", 0, format = format))
                    for (continuous in listOf(false, true)) {
                        runBlocking { app.saveReadingPreferences(ReadingPreferences(continuous = continuous,
                            horizontalMargin = 32, topMargin = 0, indent = 0)) }
                        ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                            val tag = if (continuous) "continuous-body" else "paged-body"
                            ui.waitUntil(15_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                            if (!continuous) ui.awaitReader()
                            val bounds = ui.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                            val origin = IntArray(2)
                            scene.onActivity { it.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(origin) }
                            val x = origin[0] + bounds.left + 32 * app.resources.displayMetrics.density
                            val y = origin[1] + bounds.top
                            val unit = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                                22f, app.resources.displayMetrics)
                            var down = 0L
                            fun touch(action: Int, dx: Float, dy: Float) {
                                val now = android.os.SystemClock.uptimeMillis()
                                if (action == 0) down = now
                                val event = android.view.MotionEvent.obtain(down, now, action, x + dx, y + dy, 0)
                                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                                try { scene.onActivity { activity -> activity.dispatchTouchEvent(event) } } finally { event.recycle() }
                            }
                            touch(0, 4f, 6f)
                            val hold = android.view.ViewConfiguration.getLongPressTimeout().toLong() + 250
                            android.os.SystemClock.sleep(hold)
                            ui.mainClock.advanceTimeBy(hold)
                            fun waitMenu(visible: Boolean) {
                                ui.waitUntil(5000) {
                                    ui.onAllNodesWithText(app.getString(R.string.selection_search))
                                        .fetchSemanticsNodes().isNotEmpty() == visible
                                }
                            }
                            waitMenu(true)
                            touch(2, 4 * unit, 6f)
                            waitMenu(false)
                            touch(1, 4 * unit, 6f)
                            val copy = ui.onNodeWithText(app.getString(android.R.string.copy))
                            waitMenu(true)
                            // 从首行左手柄拖过右手柄，再越过换行，保留原右端作为锚点。
                            touch(0, 1f, unit * 1.1f)
                            touch(2, 7 * unit, unit * 1.1f)
                            waitMenu(false)
                            touch(2, 8 * unit, unit * 2.9f)
                            touch(1, 8 * unit, unit * 2.9f)
                            waitMenu(true)
                            copy.performClick()
                            var copied = ""
                            scene.onActivity { activity ->
                                copied = activity.getSystemService(android.content.ClipboardManager::class.java)
                                    .primaryClip?.getItemAt(0)?.text.toString()
                            }
                            assertTrue("$format continuous=$continuous <$copied>",
                                copied.startsWith("东西南北") && copied.contains(secondLine))

                            waitMenu(false)
                            // 再次长按，从中段向右扩展，再将右手柄拖回起点左侧。
                            touch(0, 2.2f * unit, 6f)
                            android.os.SystemClock.sleep(hold)
                            ui.mainClock.advanceTimeBy(hold)
                            waitMenu(true)
                            touch(2, 6 * unit, 6f)
                            waitMenu(false)
                            touch(1, 6 * unit, 6f)
                            waitMenu(true)
                            touch(0, 6 * unit, unit * 1.1f)
                            touch(2, 1f, unit * 1.1f)
                            waitMenu(false)
                            touch(1, 1f, unit * 1.1f)
                            waitMenu(true)
                            copy.performClick()
                            scene.onActivity { activity ->
                                copied = activity.getSystemService(android.content.ClipboardManager::class.java)
                                    .primaryClip?.getItemAt(0)?.text.toString()
                            }
                            assertTrue("$format continuous=$continuous <$copied>",
                                copied.isNotEmpty() && firstLine.startsWith(copied) && copied.length <= 2)
                        }
                    }
                } finally { db.books().remove(uri); file.delete() }
            }
        } finally { db.close(); runBlocking { app.saveReadingPreferences(prior) } }
    }

    private fun fixture(version: Int, overrides: Map<String, ByteArray> = emptyMap()): ByteArray {
        val navigation = if (version == 3) """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            else """<item id="nav" href="toc.ncx" media-type="application/x-dtbncx+xml"/>"""
        val cover = if (version == 3) "properties=\"cover-image\"" else ""
        val toc = if (version == 2) "toc=\"nav\"" else ""
        val html = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第一章</title>
          <link rel="stylesheet" href="theme.css"/></head><body><h1 id="one" style="font-family: serif; font-size: 200%; margin: 2em; color: red; text-decoration: underline"><em>第一章</em></h1>
          <p>正文<strong><em class="face">格式</em></strong>完毕&nbsp;。</p><img src="art.png" alt="插图"/>
          <script>恶意内容</script><iframe src="https://example.invalid/"><p>恶意内容</p></iframe>
          <img src="https://example.invalid/image"/></body></html>"""
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "OPS/book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="$version.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>本地书</dc:title><dc:creator>作者</dc:creator><meta name="cover" content="cover"/></metadata><manifest>
              <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
              <item id="cover" href="art.png" media-type="image/png" $cover/>$navigation
              <item id="font" href="embedded.ttf" media-type="font/ttf"/></manifest><spine $toc><itemref idref="a"/><itemref idref="b"/></spine></package>""",
            "OPS/a.xhtml" to html,
            "OPS/b.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章</title></head><body><h1 id="two">第二章</h1><p>其余正文。</p></body></html>""",
            "OPS/nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="a.xhtml#one">第一章</a></li><li><a href="b.xhtml#two">第二章</a></li></ol></nav></body></html>""",
            "OPS/toc.ncx" to """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint><navLabel><text>第一章</text></navLabel><content src="a.xhtml#one"/><navPoint><navLabel><text>第二章</text></navLabel><content src="b.xhtml#two"/></navPoint></navPoint></navMap></ncx>""",
            "OPS/theme.css" to """@font-face { font-family: local; src: url('embedded.ttf'); } .face {
                font-family: local, serif; font-size: 200%; color: #336633; font-style: normal; font-weight: 400;
            }"""
        ).mapValuesTo(linkedMapOf()) { it.value.encodeToByteArray() }
        val bitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
        entries["OPS/art.png"] = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        entries["OPS/embedded.ttf"] = File("/system/fonts/Roboto-Regular.ttf").readBytes()
        entries.putAll(overrides)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
