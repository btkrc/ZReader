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
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingRangeKey
import org.junit.*
import java.io.File

class OpenPerformanceTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun openTwice() {
        val args = InstrumentationRegistry.getArguments()
        val path = args.getString("sample") ?: return Assume.assumeTrue(false)
        require(path.matches(Regex("""/sdcard/Download/[\p{L}\p{N}_.-]+\.txt""")))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val fresh = args.getString("fresh") == "yes"
        val file = if (fresh) File.createTempFile("benchmark-", ".txt", ctx.cacheDir)
            else File(ctx.cacheDir, "benchmark-" + File(path).name)
        if (file.length() == 0L) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $path")).use { stream ->
                file.outputStream().use { stream.copyTo(it) }
            }
        }
        require(file.length() > 0)
        val uri = Uri.fromFile(file).toString()
        val db = ShelfDatabase.open(ctx)
        try {
            db.books().add(Book(uri, "打开性能测试", 0))
            val intent = Intent(ctx, ReaderActivity::class.java).putExtra("bookUri", uri)
            repeat(2) { run ->
                val start = SystemClock.elapsedRealtime()
                ActivityScenario.launch<ReaderActivity>(intent).use { scene ->
                    ui.awaitReader(90000)
                    ui.onNode(readyReader).assertIsDisplayed()
                    val ms = SystemClock.elapsedRealtime() - start
                    val pss = Debug.getPss()
                    ui.readerMenu()
                    ui.waitUntil(90000) { ui.onAllNodes(hasText("目录") and hasStateDescription("目录可用")).fetchSemanticsNodes().isNotEmpty() }
                    val ready = SystemClock.elapsedRealtime() - start
                    Log.i("TxtOpenPerf", "run=$run bytes=${file.length()} visibleMs=$ms directoryMs=$ready pssKiB=$pss")
                    if (run == 1 && args.getString("interactions") == "yes") {
                        ui.onNodeWithText("目录").performClick()
                        val secondChapter = ui.onAllNodes(hasClickAction() and hasText("第", substring = true))[1]
                        val jump = SystemClock.elapsedRealtime()
                        secondChapter.performClick()
                        ui.awaitReader()
                        Log.i("TxtOpenPerf", "jumpMs=${SystemClock.elapsedRealtime() - jump}")
                        val frames = mutableListOf<Long>()
                        val counterPending = mutableListOf<Boolean>()
                        val numbersReady = hasTestTag("reader-footer-numbers") and !hasText("—/—", substring = true)
                        val waitEach = args.getString("waitEach") == "yes"
                        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                            frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                        }
                        scene.onActivity { it.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper())) }
                        val pageTimes = List(12) {
                            if (waitEach) ui.waitUntil(30000) { ui.onAllNodes(numbersReady).fetchSemanticsNodes().isNotEmpty() }
                            counterPending += ui.onAllNodes(hasTestTag("reader-footer-numbers") and
                                hasText("—/—", substring = true)).fetchSemanticsNodes().isNotEmpty()
                            val range = ui.onNode(readyReader).fetchSemanticsNode().config[ReadingRangeKey]
                            val began = SystemClock.elapsedRealtime()
                            ui.readerNext()
                            ui.waitUntil(30000) {
                                ui.onAllNodes(readyReader).fetchSemanticsNodes().any { node ->
                                    node.config[ReadingRangeKey].first == range.last + 1
                                }
                            }
                            SystemClock.elapsedRealtime() - began
                        }
                        val counterWait = SystemClock.elapsedRealtime()
                        ui.waitUntil(30000) {
                            ui.onAllNodes(numbersReady).fetchSemanticsNodes().isNotEmpty()
                        }
                        scene.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
                        val sorted = frames.filter { it > 0 }.sorted()
                        val p95 = sorted.getOrNull((sorted.size * .95).toInt().coerceAtMost(sorted.lastIndex).coerceAtLeast(0))
                        Log.i("TxtOpenPerf", "turnMs=$pageTimes pendingBeforeTurn=$counterPending countWaitMs=${SystemClock.elapsedRealtime() - counterWait} frames=${sorted.size} frameP95Ns=$p95 framesOver16ms=${sorted.count { it > 16_666_667 }} afterTurnsPssKiB=${Debug.getPss()}")
                    }
                }
            }
        } finally {
            db.books().remove(uri)
            db.close()
            if (fresh || args.getString("cleanup") == "yes") file.delete()
        }
    }
}
