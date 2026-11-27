package com.zkryn.reader

import android.content.Intent
import android.net.Uri
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.reader.ReaderActivity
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
        val file = File(ctx.cacheDir, "benchmark-" + File(path).name)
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
                ActivityScenario.launch<ReaderActivity>(intent).use {
                    ui.awaitReader(90000)
                    ui.onNode(readyReader).assertIsDisplayed()
                    val ms = SystemClock.elapsedRealtime() - start
                    val pss = Debug.getPss()
                    ui.readerMenu()
                    ui.waitUntil(90000) { ui.onAllNodes(hasText("目录") and hasStateDescription("目录可用")).fetchSemanticsNodes().isNotEmpty() }
                    val ready = SystemClock.elapsedRealtime() - start
                    Log.i("TxtOpenPerf", "run=$run bytes=${file.length()} visibleMs=$ms directoryMs=$ready pssKiB=$pss")
                }
            }
        } finally {
            db.books().remove(uri)
            db.close()
            if (args.getString("cleanup") == "yes") file.delete()
        }
    }
}
