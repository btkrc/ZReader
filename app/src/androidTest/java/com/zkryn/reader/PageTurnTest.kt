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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.graphics.HardwareRendererCompat
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.PageTurnAnimation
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
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.roundToInt

internal fun ComposeTestRule.assertWholePageMovesAndCancels(mode: PageTurnAnimation, forward: Boolean = true) {
    val wasDrawingEnabled = HardwareRendererCompat.isDrawingEnabled()
    HardwareRendererCompat.setDrawingEnabled(true)
    try {
        assertRenderedTurn(mode, forward)
    } finally {
        HardwareRendererCompat.setDrawingEnabled(wasDrawingEnabled)
    }
}

private fun ComposeTestRule.assertRenderedTurn(mode: PageTurnAnimation, forward: Boolean) {
    val body = onNodeWithTag("paged-body")
    val viewport = onNodeWithTag("paged-viewport")
    val viewportBounds = viewport.fetchSemanticsNode().boundsInRoot
    val footerBounds = onNodeWithTag("reader-footer").fetchSemanticsNode().boundsInRoot
    val bodyBounds = body.fetchSemanticsNode().boundsInRoot
    assertEquals(bodyBounds.top, viewportBounds.top, 1f)
    assertEquals(bodyBounds.bottom, footerBounds.top, 1f)
    assertEquals(with(density) { 3.dp.toPx() }, viewportBounds.bottom - footerBounds.bottom, 1f)
    val footerTop = (footerBounds.top - viewportBounds.top).roundToInt()
    val original = body.fetchSemanticsNode().config[ReadingRangeKey]
    val root = onRoot()
    val windowBounds = root.fetchSemanticsNode().boundsInWindow
    val safeBounds = viewport.fetchSemanticsNode().boundsInWindow
    fun captureWindow() = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        .asImageBitmap().toPixelMap()
    val windowBefore = captureWindow()
    body.performTouchInput {
        down(center)
        moveTo(Offset(width * (if (forward) .38f else .62f), centerY))
        moveTo(Offset(width * (if (forward) .22f else .78f), centerY))
    }
    try {
        assertEquals(original, body.fetchSemanticsNode().config[ReadingRangeKey])
        val layer = onNodeWithTag("reader-turn-window")
        assertEquals(windowBounds, layer.fetchSemanticsNode().boundsInWindow)
        var windowDragging = captureWindow()
        fun regionChanges(from: Int, to: Int): Boolean = (from until to step 3).any { y ->
            (safeBounds.left.roundToInt() until safeBounds.right.roundToInt() step 4).any { x ->
                windowBefore[x, y] != windowDragging[x, y]
            }
        }
        val safeTop = safeBounds.top.roundToInt()
        waitUntil(5000) {
            windowDragging = captureWindow()
            regionChanges(safeTop, safeTop + footerTop)
        }
        assertTrue("正文应随手势移动", regionChanges(safeTop, safeTop + footerTop))
        assertTrue("底部信息栏应随页面移动", regionChanges(safeTop + footerTop, safeBounds.bottom.roundToInt()))
        val barRows = listOf((safeBounds.top - windowBounds.top).roundToInt() - 2,
            (safeBounds.bottom - windowBounds.top).roundToInt() + 1)
        for (y in barRows) {
            val darkened = (windowBefore.width / 8 until windowBefore.width * 7 / 8).filter { x ->
                windowBefore[x, y].luminance() - windowDragging[x, y].luminance() > .035f
            }
            if (mode == PageTurnAnimation.COVER) {
                assertTrue("渐变阴影应延伸至系统栏背景", darkened.isNotEmpty())
                val x = darkened.first()
                val end = (x + with(density) { 16.dp.roundToPx() }).coerceAtMost(windowBefore.width - 1)
                assertEquals("阴影末端应恢复纸张颜色", windowBefore[end, y], windowDragging[end, y])
                assertTrue("阴影应向外渐淡", windowDragging[x, y].luminance() < windowDragging[end, y].luminance())
            } else {
                assertTrue("平移模式的系统栏背景应无接缝", darkened.isEmpty())
            }
        }
    } finally {
        body.performTouchInput { cancel() }
    }
    waitForIdle()
    assertEquals(original, body.fetchSemanticsNode().config[ReadingRangeKey])
}

class PageTurnTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun animatedTurnsFollowDragCancelAndAcceptRapidInput() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("animated-turn-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(app)
        val old = runBlocking { app.readingPreferences().first() }
        val oldTheme = runBlocking { app.themeModes().first() }
        try {
            file.writeText((1..800).joinToString("\n") { "第${it}段 远山有雾，江水逐渐上涨。" })
            db.books().add(Book(uri, "动画测试", 0))
            runBlocking {
                app.saveThemeMode(ThemeMode.DAY)
                app.saveReadingPreferences(ReadingPreferences())
            }
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)).use { scene ->
                ui.awaitReader()
                val body = ui.onNodeWithTag("paged-body")
                val viewport = ui.onNodeWithTag("paged-viewport").fetchSemanticsNode().boundsInWindow
                scene.onActivity { activity ->
                    val decor = activity.window.decorView
                    val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
                        .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    assertEquals(insets.left.toFloat(), viewport.left, 1f)
                    assertEquals(insets.top.toFloat(), viewport.top, 1f)
                    assertEquals((decor.width - insets.right).toFloat(), viewport.right, 1f)
                    assertEquals((decor.height - insets.bottom).toFloat(), viewport.bottom, 1f)
                }
                fun range() = body.fetchSemanticsNode().config[ReadingRangeKey]
                var selected = PageTurnAnimation.NONE
                for (mode in listOf(PageTurnAnimation.SLIDE, PageTurnAnimation.COVER)) {
                    ui.readerMenu()
                    ui.onNodeWithText("设置").performClick()
                    ui.onNodeWithText(app.getString(R.string.page_animation, app.getString(selected.label))).performClick()
                    val order = listOf("无动画", "覆盖翻页", "平移翻页").map {
                        ui.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top
                    }
                    assertTrue(order.zipWithNext().all { (first, next) -> first < next })
                    ui.onNodeWithText(app.getString(mode.label)).performClick()
                    ui.waitUntil(10000) { runBlocking { app.readingPreferences().first() }.pageTurnAnimation == mode }
                    ui.onNodeWithText("关闭").performClick()
                    val original = range()
                    ui.assertWholePageMovesAndCancels(mode)

                    body.performTouchInput { swipeLeft() }
                    ui.waitUntil(20000) { range().first == original.last + 1 }
                    val second = range()
                    ui.assertWholePageMovesAndCancels(mode, forward = false)
                    body.performTouchInput { swipeRight() }
                    ui.waitUntil(20000) { range() == original }
                    body.performTouchInput {
                        repeat(4) { click(Offset(width * .9f, height * .5f)); advanceEventTime(60L) }
                    }
                    ui.waitUntil(20000) { range().first > second.last }
                    selected = mode
                }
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
}
