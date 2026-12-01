/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.content.ContextWrapper
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.ReaderCache
import com.zkryn.reader.reader.ReadingTemporaryFiles
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReaderCacheTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val killFixture = "stage8-test:abandoned-reader-temp"

    @Test fun processKillLeavesOnlyRebuildableReadingTemps() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("readerCacheKill") == "yes")
        val cache = ReaderCache.from(app)
        cache.removeBook(killFixture)
        val directory = cache.acquire(killFixture).directory()
        ReadingTemporaryFiles.txt(directory).writeText("上次转码")
        ReadingTemporaryFiles.epub(directory).writeText("上次 EPUB 副本")
        File(directory, "body.idx").writeText("有效索引")
        android.os.Process.killProcess(android.os.Process.myPid())
        fail("未能终止测试进程")
    }

    @Test fun coldStartRemovesAbandonedTempsButKeepsLiveFilesAndIndex() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("readerCacheKill") == "yes")
        val cache = ReaderCache.from(app)
        try {
            cache.acquire(killFixture).use { lease ->
                val directory = lease.directory()
                val abandoned = directory.listFiles().orEmpty().filter(ReadingTemporaryFiles::obsolete)
                assertEquals(setOf("txtcache", "zip"), abandoned.map { it.extension }.toSet())
                val txt = ReadingTemporaryFiles.txt(directory).apply { writeText("当前转码") }
                val epub = ReadingTemporaryFiles.epub(directory).apply { writeText("当前 EPUB 副本") }
                ActivityScenario.launch(MainActivity::class.java).use {
                    runBlocking { withTimeout(10_000) { while (abandoned.any(File::exists)) delay(20) } }
                    assertEquals("有效索引", File(directory, "body.idx").readText())
                    assertEquals("当前转码", txt.readText())
                    assertEquals("当前 EPUB 副本", epub.readText())
                }
            }
        } finally {
            cache.removeBook(killFixture)
        }
    }

    @Test fun dailyExpiryAndManualCleanupRespectActiveBooks() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File.createTempFile("cache-policy-", ".test", app.cacheDir)
        assertTrue(root.delete() && root.mkdir())
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(root.name, mode)
        }
        val cache = ReaderCache(root)
        val oldTime = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000
        fun age(folder: File) {
            assertTrue(File(folder, ".last-read").apply { writeText("") }.setLastModified(oldTime))
        }
        try {
            val expired = cache.acquire("expired").use { it.directory().also(::age) }
            cache.acquire("active").use { lease ->
                val active = lease.directory().also(::age)
                File(active, "body.idx").writeText("active")
                val recent = cache.acquire("recent").use { it.directory() }
                cache.check(context)
                assertFalse(expired.exists())
                assertTrue(active.exists() && recent.exists())
                age(recent)
                cache.check(context)
                assertTrue(recent.exists())
                assertEquals(6L, cache.clearUnused())
                assertFalse(recent.exists())
                cache.removeBook("active")
                assertTrue(active.exists())
            }
            withTimeout(5_000) { while (cache.size() != 0L) delay(10) }
        } finally {
            app.deleteSharedPreferences(root.name)
            root.deleteRecursively()
        }
    }

    @Test fun capacityEvictsOldestCacheFirst() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File.createTempFile("cache-capacity-", ".test", app.cacheDir)
        assertTrue(root.delete() && root.mkdir())
        val cache = ReaderCache(root)
        try {
            val now = System.currentTimeMillis()
            val folders = (0..2).map { index ->
                cache.acquire("book-$index").use { lease ->
                    lease.directory().also { folder ->
                        assertTrue(File(folder, ".last-read").apply { writeText("") }.setLastModified(now - (3 - index) * 60_000))
                    }
                }
            }
            val bytes = 90L * 1024 * 1024
            folders.forEach { folder ->
                RandomAccessFile(File(folder, "body.idx"), "rw").use { it.setLength(bytes) }
            }
            cache.enforceLimit()
            assertFalse(folders[0].exists())
            assertTrue(folders[1].exists() && folders[2].exists())
            assertEquals(bytes * 2, cache.size())
        } finally {
            root.deleteRecursively()
        }
    }
}
