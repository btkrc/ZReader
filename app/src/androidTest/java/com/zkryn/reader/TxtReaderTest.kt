package com.zkryn.reader

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.projectBody
import com.zkryn.reader.ui.reader.ReadingPreferences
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
                paragraphGap = 5, horizontalMargin = 14, verticalMargin = 10, indent = 1,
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
                ui.waitUntil(10000) { runBlocking { app.readingPreferences().first() }.zones[4].label == "设置" }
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
                ui.waitUntil(10000) {
                    val saved = runBlocking { app.readingPreferences().first() }
                    saved.size == 28 && saved.paragraphGap == 8 && saved.indent == 2 && saved.zones.first().label == "无操作"
                }
                assertEquals(offset, db.books().find(uri)!!.position)
                ui.onNodeWithText("关闭").performClick()
                val prefix = text.drop(offset.toInt()).substringBefore('\n').take(12)
                ui.waitUntil(15000) { ui.onAllNodes(hasAnyAncestor(hasTestTag("paged-body")) and
                    hasText(projectBody(prefix, true, false).text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(offset, db.books().find(uri)!!.position)
                ActivityScenario.launch<ReaderActivity>(intent).use {
                    ui.awaitReader()
                    ui.readerMenu()
                    ui.onNodeWithText("排版").performClick()
                    waitForText("字号　28")
                    ui.onNodeWithText("恢复默认").performClick()
                    ui.onNodeWithText("取消").performClick()
                    waitForText("字号　28")
                    assertEquals(28, runBlocking { app.readingPreferences().first().size })

                    ui.onNodeWithText("恢复默认").performClick()
                    ui.onNodeWithText("恢复").performClick()
                    waitForText("字号　22")
                    ui.waitUntil(10000) {
                        val saved = runBlocking { app.readingPreferences().first() }
                        saved == ReadingPreferences(zones = saved.zones, backgroundRgb = customized.backgroundRgb,
                            textRgb = customized.textRgb, volumePages = true)
                    }
                    assertEquals(offset, db.books().find(uri)!!.position)
                    ui.onNodeWithText("关闭").performClick()
                    ui.waitUntil(15000) { ui.onAllNodes(hasAnyAncestor(hasTestTag("paged-body")) and
                        hasText(projectBody(prefix, true, false).text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(offset, db.books().find(uri)!!.position)
                }
            }
            val saved = runBlocking { app.readingPreferences().first() }
            assertEquals(22, saved.size)
            assertEquals(0, saved.paragraphGap)
            assertEquals(2, saved.indent)
            assertEquals("无操作", saved.zones.first().label)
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

    @Test fun volumeSearchProgressAndBookmarks() {
        val context = app
        val file = File.createTempFile("reading-tools-", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(context)
        val text = "第一章 山风\n" + "山风吹来。".repeat(500) + "\n第二章 江水\n三色琥珀\n" + "江水东流。".repeat(500)
        val target = text.indexOf("三色琥珀").toLong()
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
                fun openTool(label: String) {
                    ui.awaitReader()
                    val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
                    ui.onNodeWithTag("paged-body").performSemanticsAction(click) { it() }
                    ui.onNodeWithText("更多").performSemanticsAction(click) { it() }
                    waitForText("阅读工具")
                    ui.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())).performSemanticsAction(click) { it() }
                    waitForText(if (label == "书签") "添加当前位置" else label)
                }
                openTool("正文搜索")
                ui.onNodeWithText("关键词").performTextInput("三色琥珀")
                ui.onNodeWithText("搜索").performClick()
                val result = hasText("三色琥珀", substring = true) and hasClickAction() and
                    !SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetText)
                ui.waitUntil(15000) { ui.onAllNodes(result).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(result).performClick()
                ui.waitUntil(15000) { db.books().find(uri)!!.position == target }
                openTool("书签")
                ui.onNodeWithText("添加当前位置")
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                val bookmark = hasText("三色琥珀", substring = true) and hasClickAction() and hasAnyAncestor(isDialog())
                ui.waitUntil(15000) { runBlocking { db.bookmarks().list(uri).first().any { it.position == target } } }
                ui.waitUntil(15000) { ui.onAllNodes(bookmark).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("关闭").performClick()
                ui.awaitReader()
                ui.readerMenu()
                ui.onNodeWithText("上一章").performClick()
                ui.waitUntil(15000) { db.books().find(uri)!!.position == 0L }
                openTool("书签")
                ui.waitUntil(15000) { ui.onAllNodes(bookmark).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(bookmark).performClick()
                ui.waitUntil(15000) { db.books().find(uri)!!.position == target }
                ui.awaitReader()
                ui.waitUntil(15000) { ui.onAllNodesWithText("书签").fetchSemanticsNodes().isEmpty() }
                openTool("书签")
                assertTrue(runBlocking { db.bookmarks().list(uri).first().any { it.position == target } })
                val deleteBookmark = hasText("删除") and hasClickAction() and hasAnyAncestor(isDialog())
                ui.waitUntil(15000) { ui.onAllNodes(deleteBookmark).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(deleteBookmark).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                waitForText("还没有书签")
            }
        } finally {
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
            ActivityScenario.launch<ReaderActivity>(start).use {
                waitForText("第二章 秋\n秋风")
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }
}
