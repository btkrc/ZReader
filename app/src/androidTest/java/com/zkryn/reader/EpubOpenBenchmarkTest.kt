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
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.ui.reader.ReaderActivity
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class EpubOpenBenchmarkTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun realBookColdWarmAndJump() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("epubBenchmark") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val file = File.createTempFile("epub-benchmark-", ".epub", app.cacheDir)
        val db = ShelfDatabase.open(app)
        val uri = Uri.fromFile(file).toString()
        try {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "cat /data/local/tmp/zreader-layout-benchmark.epub"
            )).use { input -> file.outputStream().use { input.copyTo(it) } }
            check(file.length() > 0)
            db.books().add(Book(uri, "EPUB 性能样书", 0, format = "EPUB"))
            val intent = Intent(app, ReaderActivity::class.java).putExtra("bookUri", uri)
            repeat(2) { phase ->
                val start = SystemClock.elapsedRealtime()
                ActivityScenario.launch<ReaderActivity>(intent).use {
                    ui.awaitReader(60_000)
                    val first = SystemClock.elapsedRealtime() - start
                    ui.readerMenu()
                    ui.waitUntil(60_000) {
                        ui.onAllNodes(hasText("目录") and hasStateDescription("目录可用")).fetchSemanticsNodes().isNotEmpty()
                    }
                    val toc = SystemClock.elapsedRealtime() - start
                    ui.onNodeWithText("目录").performClick()
                    val targets = ui.onAllNodes(hasClickAction() and hasText("章", substring = true))
                    val destination = if (targets.fetchSemanticsNodes().size >= 2) targets[1] else targets[0]
                    val old = db.books().find(uri)!!.position
                    val jump = SystemClock.elapsedRealtime()
                    destination.performClick()
                    ui.waitUntil(30_000) { db.books().find(uri)!!.position != old }
                    ui.awaitReader()
                    Log.i("EpubBench", "phase=$phase bytes=${file.length()} firstMs=$first tocMs=$toc jumpMs=${SystemClock.elapsedRealtime() - jump}")
                }
                db.books().saveReading(uri, 0, 0, "自动", "")
            }
        } finally {
            db.books().remove(uri)
            db.close()
            file.delete()
        }
    }
}
