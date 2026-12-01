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
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReaderModel
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.PageTurnAnimation
import com.zkryn.reader.ui.reader.ReadingRangeKey
import com.zkryn.reader.ui.reader.currentChapter
import com.zkryn.reader.ui.reader.readingPreferences
import com.zkryn.reader.ui.reader.saveReadingPreferences
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class TxtReflowPerformanceTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun longChapterAndUnbrokenParagraph() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("仅按需执行长文本基准", args.getString("reflowBenchmark") == "true")
        val old = runBlocking { app.readingPreferences().first() }
        val db = ShelfDatabase.open(app)
        try {
            for (titled in listOf(false, true)) {
                val file = File.createTempFile("reflow-edge-", ".txt", app.cacheDir)
                val uri = Uri.fromFile(file).toString()
                try {
                    val heading = if (titled) "第一章 山路\n" else ""
                    val unit = "沿着山路走过石桥，看见𠀀和e\u0301，山风吹落枯叶。" + if (titled) "\n" else ""
                    file.bufferedWriter().use { writer ->
                        writer.write(heading)
                        repeat(if (titled) 5_000 else 45_000) { writer.write(unit) }
                    }
                    val original = if (titled) 42_000L else 650_000L
                    val scenario = if (titled) "long-chapter" else "unbroken-paragraph"
                    runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
                    db.books().add(Book(uri, scenario, 0, position = original))
                    val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
                    ActivityScenario.launch<ReaderActivity>(intent).use { activity ->
                        lateinit var model: ReaderModel
                        activity.onActivity { model = ViewModelProvider(it)[ReaderModel::class.java] }
                        val body = ui.onNode(readyReader)
                        fun range() = ui.onAllNodes(readyReader).fetchSemanticsNodes()
                            .singleOrNull()?.config?.getOrNull(ReadingRangeKey)
                        fun previous() = body.performTouchInput { click(Offset(width * .1f, centerY)) }
                        val clusters = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(unit.repeat(3)) }
                        fun assertClusterEdges(page: LongRange) {
                            for (offset in listOf(page.first, page.last + 1)) {
                                if (offset >= heading.length) {
                                    val withinUnit = ((offset - heading.length) % unit.length).toInt()
                                    assertTrue("原文偏移 $offset 应位于字形簇边界", clusters.isBoundary(unit.length + withinUnit))
                                }
                            }
                        }
                        ui.waitUntil(30_000) { !model.indexing && range()?.contains(original) == true }
                        if (titled) assertEquals(1, model.chapters.count { it.headingLength > 0 })
                        val anchor = checkNotNull(range()).first
                        measured(scenario, "rapid-reflow", { "anchor=$anchor" }) {
                            activity.onActivity {
                                model.beginSettings()
                                model.updatePreferences(model.preferences.copy(size = 26))
                                model.updatePreferences(model.preferences.copy(size = 28, topMargin = 22))
                                model.updatePreferences(model.preferences.copy(size = 27, bottomMargin = 24))
                                model.endSettings()
                            }
                            ui.waitUntil(30_000) { range()?.contains(anchor) == true }
                            activity.onActivity { assertTrue(model.localTxtReflow) }
                        }
                        for (mode in PageTurnAnimation.entries) {
                            activity.onActivity { model.updatePreferences(model.preferences.copy(pageTurnAnimation = mode)) }
                            ui.waitForIdle()
                            val start = checkNotNull(range())
                            assertClusterEdges(start)
                            previous()
                            ui.waitUntil(15_000) { range()?.last == start.first - 1 }
                            assertClusterEdges(checkNotNull(range()))
                            ui.readerNext()
                            ui.waitUntil(15_000) { range() == start }
                        }
                        if (titled) {
                            activity.onActivity { model.updatePreferences(model.preferences.copy(pageTurnAnimation = PageTurnAnimation.NONE)) }
                            measured(scenario, "back-to-title", { "anchor=$anchor" }) {
                                var turns = 0
                                while (checkNotNull(range()).first > 0 && turns < 400) {
                                    val start = checkNotNull(range()).first
                                    previous()
                                    ui.waitUntil(15_000) { range()?.last == start - 1 }
                                    turns++
                                }
                                assertEquals(0L, range()?.first)
                                assertTrue("需要超过 128 次回翻，实际 $turns 次", turns > 128)
                                val page = checkNotNull(range())
                                assertTrue("章首页应包含标题和正文", page.last > heading.length + 30)
                                ui.readerNext()
                                ui.waitUntil(15_000) { range()?.first == page.last + 1 }
                                previous()
                                ui.waitUntil(15_000) { range() == page }
                                Log.i("TxtReflowPerf", "long-chapter reverseTurns=$turns firstPageEnd=${page.last}")
                            }
                        }
                    }
                } finally {
                    db.books().remove(uri)
                    file.delete()
                }
            }
        } finally {
            db.close()
            runBlocking { app.saveReadingPreferences(old) }
        }
    }

    @Test fun titlelessBooks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("仅按需执行长文本基准", args.getString("reflowBenchmark") == "true")
        val app = instrumentation.targetContext
        val old = runBlocking { app.readingPreferences().first() }
        val db = ShelfDatabase.open(app)
        try {
            for (size in listOf(1_000_000, 5_000_000, 10_000_000)) {
                for (nearEnd in listOf(false, true)) {
                    val scenario = "$size/${if (nearEnd) "near-end" else "middle"}"
                    val file = File.createTempFile("titleless-perf-", ".txt", app.cacheDir)
                    val uri = Uri.fromFile(file).toString()
                    try {
                        val paragraph = "山间晨雾逐渐散去，河水静静流过石桥。村民沿着小径走向田野，远处的树影映在水面。经过林边时，风吹过枝头，石阶旁落下几片叶子。"
                        file.bufferedWriter().use { out ->
                            repeat(size / paragraph.length) {
                                out.appendLine(paragraph)
                            }
                            out.append(paragraph.take(size % paragraph.length))
                        }
                        val length = size.toLong() + size / paragraph.length
                        val original = if (nearEnd) length - 1_800 else length / 2
                        runBlocking { app.saveReadingPreferences(ReadingPreferences()) }
                        db.books().add(Book(uri, scenario, 0, position = original))
                        val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
                        lateinit var activity: ActivityScenario<ReaderActivity>
                        lateinit var model: ReaderModel
                        fun range(): LongRange? = ui.onAllNodes(readyReader).fetchSemanticsNodes()
                            .singleOrNull()?.config?.getOrNull(ReadingRangeKey)
                        fun awaitRange(check: (LongRange) -> Boolean) = ui.waitUntil(120_000) { range()?.let(check) == true }
                        var indexState = ""
                        fun change(label: String, transform: (ReadingPreferences) -> ReadingPreferences) {
                            val anchor = checkNotNull(range()).first
                            measured(scenario, label, { indexState }) {
                                activity.onActivity {
                                    val segment = currentChapter(model.chapters, anchor, model.length, model.title)
                                    indexState = "indexing=${model.indexing} segments=${model.chapters.size} anchor=$anchor segmentStart=${segment.start}"
                                    model.beginSettings()
                                    model.updatePreferences(transform(model.preferences))
                                    model.endSettings()
                                }
                                awaitRange { anchor in it }
                                activity.onActivity {
                                    assertEquals(null, model.pagedReflowAnchor)
                                    indexState += " indexingAfter=${model.indexing} segmentsAfter=${model.chapters.size}"
                                }
                            }
                        }
                        measured(scenario, "cold-open", { "anchor=$original" }) {
                            activity = ActivityScenario.launch(intent)
                            activity.onActivity { model = ViewModelProvider(it)[ReaderModel::class.java] }
                            awaitRange { original in it }
                        }
                        val saved = activity.use {
                            change("font-immediate") { it.copy(size = 28) }
                            ui.waitUntil(120_000) { !model.indexing }
                            assertTrue(model.chapters.all { chapter -> chapter.headingLength == 0 })
                            change("top-margin") { it.copy(topMargin = 22) }
                            change("bottom-margin") { it.copy(bottomMargin = 29) }
                            val before = checkNotNull(range())
                            measured(scenario, "next") {
                                ui.readerNext()
                                awaitRange { it.first == before.last + 1 }
                            }
                            measured(scenario, "previous") {
                                ui.onNode(readyReader).performTouchInput { click(Offset(width * .1f, centerY)) }
                                awaitRange { it == before }
                            }
                            var savedStart = before.first
                            if (nearEnd) measured(scenario, "last-page-round-trip") {
                                var page = checkNotNull(range())
                                while (page.last < length - 1) {
                                    val next = page.last + 1
                                    ui.readerNext()
                                    awaitRange { it.first == next }
                                    page = checkNotNull(range())
                                }
                                assertEquals(length - 1, page.last)
                                ui.onNode(readyReader).performTouchInput { click(Offset(width * .1f, centerY)) }
                                awaitRange { it.last == page.first - 1 }
                                ui.readerNext()
                                awaitRange { it == page }
                                savedStart = page.first
                            }
                            ui.waitUntil(120_000) { db.books().find(uri)?.position == savedStart }
                            savedStart
                        }
                        var reopened: ActivityScenario<ReaderActivity>? = null
                        try {
                            measured(scenario, "warm-restore", { "anchor=$saved" }) {
                                reopened = ActivityScenario.launch(intent)
                                awaitRange { saved in it }
                            }
                        } finally {
                            reopened?.close()
                        }
                    } finally {
                        db.books().remove(uri)
                        file.delete()
                    }
                }
            }
        } finally {
            db.close()
            runBlocking { app.saveReadingPreferences(old) }
        }
    }

    private fun measured(case: String, operation: String, detail: () -> String = { "" }, action: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val gap = AtomicLong()
        val over50 = AtomicLong()
        val peakPss = AtomicLong(Debug.getPss())
        val initialPss = peakPss.get()
        val running = AtomicBoolean(true)
        val sampler = thread(name = "PssSampler") {
            while (running.get()) {
                peakPss.accumulateAndGet(Debug.getPss(), ::maxOf)
                SystemClock.sleep(200)
            }
        }
        val heartbeat = object : Runnable {
            private var last = SystemClock.uptimeMillis()
            override fun run() {
                val now = SystemClock.uptimeMillis()
                gap.accumulateAndGet(now - last, ::maxOf)
                if (now - last > 50) over50.incrementAndGet()
                last = now
                if (running.get()) main.postDelayed(this, 16)
            }
        }
        val started = SystemClock.elapsedRealtime()
        main.post(heartbeat)
        try {
            action()
        } finally {
            val elapsed = SystemClock.elapsedRealtime() - started
            running.set(false)
            main.removeCallbacks(heartbeat)
            sampler.join()
            val finalPss = Debug.getPss()
            val heap = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024
            Log.i("TxtReflowPerf", "$case $operation ms=$elapsed pssKiB=$initialPss/$finalPss/${maxOf(finalPss, peakPss.get())} " +
                "heapKiB=$heap heartbeatMaxMs=${gap.get()} intervalsOver50=${over50.get()} ${detail()}")
        }
    }
}
