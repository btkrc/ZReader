/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.reader.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

class BackupAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private inner class Fixture(val tag: String, private val lowSpace: Boolean = false) {
        val root = File(app.filesDir, "backup-acceptance-$tag").apply { mkdirs() }
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File {
                val dir = File(root, "durable").apply { mkdirs() }
                return if (lowSpace) object : File(dir.path) { override fun getUsableSpace() = 512L } else dir
            }
        }
        fun db(suffix: String) = Room.databaseBuilder(ctx, ShelfDatabase::class.java, "acceptance-$tag-$suffix.db").build()
        fun clean() {
            for (suffix in listOf("old", "new")) ctx.deleteDatabase("acceptance-$tag-$suffix.db")
            root.deleteRecursively()
        }
    }

    private fun ShelfDatabase.seed(size: Int) = runInTransaction {
        val ids = List(size) { UUID(0, it.toLong()).toString() }
        backup().insertBooks(ids.mapIndexed { i, id -> Book("pending:$id", "验收样书 $i", i.toLong(), 50, 200) })
        backup().insertIdentities(ids.map { BookIdentity(it, "pending:$it") })
        backup().insertBookmarks(List(size * 4) { n ->
            Bookmark("pending:${ids[n / 4]}", (n % 4) * 60L, "原文摘录 $n")
        })
        books().markOpened("pending:${ids.last()}")
    }

    private suspend fun withNewArchive(block: suspend (android.net.Uri) -> Unit) {
        val resolver = app.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", "ZReader-acceptance-${UUID.randomUUID()}.zreader")
            put("mime_type", "application/octet-stream")
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).close()
            block(uri)
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun largeShelfRoundTrip() = runBlocking {
        val f = Fixture(UUID.randomUUID().toString())
        try {
            val original = f.db("old")
            try { original.seed(10000) } finally { original.close() }
            withNewArchive { uri ->
                val service = LocalBackup(f.ctx) { f.db("old") }
                val receiver = LocalBackup(f.ctx) { f.db("new") }
                suspend fun <T> timed(label: String, work: suspend () -> T): T {
                    val start = SystemClock.elapsedRealtime()
                    val result = work()
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
                    println("BACKUP_BENCH $label ms=$elapsed pssKiB=${memory.totalPss}")
                    return result
                }
                timed("export") { service.export(uri) }
                val preview = timed("preview") { receiver.preview(uri) }
                assertEquals(10000, preview.plan.pending)
                timed("restore") { receiver.restore(uri, preview) }
                val repeated = timed("repeatPreview") { receiver.preview(uri) }
                assertEquals(0, repeated.plan.newBooks.size)
                timed("repeatRestore") { receiver.restore(uri, repeated) }
                val restored = f.db("new")
                try {
                    assertEquals(10000L, restored.backup().bookCount())
                    assertEquals(40000L, restored.backup().markCount())
                    assertTrue(restored.books().list().all { it.position == 200L && it.progress == 50 })
                    assertEquals("验收样书 9999", restored.books().lastRead()?.title)
                } finally { restored.close() }
                assertFalse(RestoreJournal.pending(f.ctx))
                assertFalse(File(f.ctx.cacheDir, "backup-work").exists())
            }
        } finally { f.clean() }
    }

    @Test fun overflowAtPreviewAndAfterConfirmationLeavesTheShelfUntouched() = runBlocking {
        val f = Fixture(UUID.randomUUID().toString())
        try {
            val id = UUID.randomUUID().toString()
            val source = f.db("old")
            try { source.books().addWithId(Book("pending:$id", "新增", 0), id) } finally { source.close() }
            withNewArchive { uri ->
                val exporter = LocalBackup(f.ctx) { f.db("old") }
                val receiver = LocalBackup(f.ctx) { f.db("new") }
                exporter.export(uri)
                val confirmation = receiver.preview(uri)
                val local = f.db("new")
                try { local.seed(MAX_BACKUP_BOOKS) } finally { local.close() }
                val previous = f.ctx.snapshotSettings()
                fun assertCapacity(failure: Throwable?) {
                    assertEquals(R.string.backup_merge_capacity, (failure as? UserMessage)?.resource)
                }
                assertCapacity(runCatching { receiver.preview(uri) }.exceptionOrNull())
                assertCapacity(runCatching {
                    receiver.restore(uri, confirmation) { fail("超限后仍启动了提交") }
                }.exceptionOrNull())
                assertEquals(previous, f.ctx.snapshotSettings())
                assertFalse(RestoreJournal.pending(f.ctx))
                assertFalse(File(f.ctx.cacheDir, "backup-work").exists())
                assertFalse(File(f.ctx.filesDir, "shelf-background").exists())
                val checked = f.db("new")
                try {
                    assertEquals(MAX_BACKUP_BOOKS.toLong(), checked.backup().bookCount())
                    assertEquals(40_000L, checked.backup().markCount())
                    assertNull(checked.books().find("pending:$id"))
                } finally { checked.close() }
            }
        } finally { f.clean() }
    }

    @Test fun mergedBookmarkBoundaryDeduplicatesAndEnforcesSerializedSize() = runBlocking {
        val f = Fixture(UUID.randomUUID().toString())
        try {
            val settings = f.ctx.snapshotSettings()
            val id = UUID.randomUUID().toString()
            val book = Book("pending:$id", "测试", 0)
            val record = PortableBook(id, emptyList(), book, "unknown")
            val atBoundary = (MAX_BACKUP_BOOKMARKS - 1).toLong()
            val mark = PortableMark(id, anchorKind("TXT"), atBoundary, "摘录")
            val existing = List(atBoundary.toInt()) { Bookmark(book.uri, it.toLong(), "摘录") }
            val local = ShelfSnapshot(listOf(book), listOf(BookIdentity(id, book.uri)), existing, null)
            val data = BackupData(listOf(record), listOf(mark), null, settings)
            val scratch = File(f.root, "merged.json")
            fun validate(incoming: BackupData, shelf: ShelfSnapshot) {
                validateMergedCapacity(incoming, shelf, planRestore(incoming, shelf, settings),
                    settings, emptySet(), scratch) {}
            }
            validate(data, local)
            val merged = local.copy(marks = existing + Bookmark(book.uri, atBoundary, "本机摘录"))
            validate(data, merged)
            val tooMany = runCatching {
                validate(data.copy(marks = listOf(mark.copy(at = atBoundary + 1))), merged)
            }.exceptionOrNull()
            assertEquals(R.string.backup_merge_capacity, (tooMany as? UserMessage)?.resource)

            val excerpt = " ".repeat(65_536)
            val bigShelf = local.copy(marks = List(250) { Bookmark(book.uri, it.toLong(), excerpt) })
            val bigImport = data.copy(marks = List(150) { mark.copy(at = 250L + it, excerpt = excerpt) })
            val tooLarge = runCatching { validate(bigImport, bigShelf) }.exceptionOrNull()
            assertEquals(R.string.backup_merge_capacity, (tooLarge as? UserMessage)?.resource)
            assertFalse(scratch.exists())
        } finally { f.clean() }
    }

    private suspend fun restoreFixture(f: Fixture, checkpoint: (String) -> Unit) {
        val db = f.db("new")
        try {
            f.ctx.saveReadingPreferences(ReadingPreferences(size = 18))
            f.ctx.saveLastBodySearch("本机搜索")
            val previous = f.ctx.snapshotSettings()
            val id = UUID(0, 5).toString()
            val book = PortableBook(id, emptyList(), Book("pending:$id", "中断恢复样书", 10, 20, 100), "unknown")
            val image = File(f.root, "background").apply { writeText("进程恢复测试资源") }
            val digest = image.inputStream().use { it.transfer(32L * MIB).sha }
            val incoming = previous.copy(reading = ReadingPreferences(size = 26), image = digest)
            val data = BackupData(listOf(book), listOf(PortableMark(id, anchorKind("TXT"), 96, "书签")), id, incoming)
            val snapshot = db.snapshot()
            val plan = planRestore(data, snapshot, previous)
            val p = BackupPreview(plan, incoming, previous, 1, 1, 0, "", snapshot, emptyList())
            RestoreJournal.apply(f.ctx, db, f.root, data, p, checkpoint)
        } finally { db.close() }
    }

    @Test fun lowSpaceAndInjectedEnospcKeepOldState() = runBlocking {
        val low = Fixture(UUID.randomUUID().toString(), lowSpace = true)
        val full = Fixture(UUID.randomUUID().toString())
        try {
            val preflight = runCatching { restoreFixture(low) {} }.exceptionOrNull() as? com.zkryn.reader.UserMessage
            assertEquals(com.zkryn.reader.R.string.backup_no_space, preflight?.resource)
            assertEquals(18, low.ctx.snapshotSettings().reading.size)
            assertFalse(RestoreJournal.pending(low.ctx))
            val failure = runCatching { restoreFixture(full) { stage ->
                if (stage == "preferences-1") throw IOException(ErrnoException("write", OsConstants.ENOSPC))
            } }.exceptionOrNull()
            assertTrue("预期 ENOSPC，实际 $failure", failure is IOException &&
                generateSequence(failure as Throwable) { it.cause }.any { it.toString().contains("ENOSPC") })
            val db = full.db("new")
            try { assertEquals(0L, db.backup().bookCount()); assertEquals(0L, db.backup().markCount()) }
            finally { db.close() }
            assertEquals(18, full.ctx.snapshotSettings().reading.size)
            assertEquals("本机搜索", full.ctx.lastBodySearch())
            assertFalse(RestoreJournal.pending(full.ctx))
        } finally { low.clean(); full.clean() }
    }

    @Test fun killDuringRestore() = runBlocking {
        val point = InstrumentationRegistry.getArguments().getString("backupKillPoint")
        org.junit.Assume.assumeTrue(point == "preferences-2" || point == "after-commit")
        val f = Fixture("kill-$point")
        f.clean()
        f.root.mkdirs()
        restoreFixture(f) {
            if (it == point) android.os.Process.killProcess(android.os.Process.myPid())
        }
        fail("未命中强杀点")
    }

    @Test fun verifyAfterRealKill() = runBlocking {
        val point = InstrumentationRegistry.getArguments().getString("backupKillPoint")
        org.junit.Assume.assumeTrue(point == "preferences-2" || point == "after-commit")
        val f = Fixture("kill-$point")
        try {
            assertTrue(RestoreJournal.pending(f.ctx))
            RestoreJournal.recover(f.ctx) { f.db("new") }
            val committed = point == "after-commit"
            val db = f.db("new")
            try {
                assertEquals(if (committed) 1L else 0L, db.backup().bookCount())
                assertEquals(if (committed) 1L else 0L, db.backup().markCount())
                if (committed) {
                    assertEquals(100L, db.books().lastRead()?.position)
                    assertEquals(96L, db.backup().bookmarks().single().position)
                }
            } finally { db.close() }
            assertEquals(if (committed) 26 else 18, f.ctx.snapshotSettings().reading.size)
            assertEquals("本机搜索", f.ctx.lastBodySearch())
            assertFalse(RestoreJournal.pending(f.ctx))
            val assets = File(f.ctx.filesDir, "shelf-background").listFiles().orEmpty()
            assertEquals(if (committed) 1 else 0, assets.size)
            if (committed) assertEquals("进程恢复测试资源", assets.single().readText())
        } finally { f.clean() }
    }
}
