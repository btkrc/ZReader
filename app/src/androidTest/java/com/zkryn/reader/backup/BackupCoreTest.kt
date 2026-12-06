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
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.reader.*
import com.zkryn.reader.ui.bookshelf.shelfStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class BackupCoreTest {
    @Test fun restoredBookLinksOnlyToUniqueContentInGrantedTree() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "primary:Download/ZReaderDirectoryTrial"
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val resolver = app.contentResolver
        org.junit.Assume.assumeTrue(resolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        })
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val tag = UUID.randomUUID().toString()
        val folder = requireNotNull(DocumentsContract.createDocument(resolver, root,
            DocumentsContract.Document.MIME_TYPE_DIR, "Backup-$tag"))
        val db = ShelfDatabase.open(app)
        val key = "pending:$tag"
        val invalid = DocumentsContract.buildDocumentUriUsingTree(tree, "$id/Missing-$tag.txt").toString()
        try {
            fun create(name: String): android.net.Uri {
                val uri = requireNotNull(DocumentsContract.createDocument(resolver, folder, "text/plain", name))
                resolver.openOutputStream(uri)!!.bufferedWriter().use { it.write("已移动的原书 $tag\n".repeat(20)) }
                return uri
            }
            val original = create("Renamed.txt")
            val duplicate = create("Duplicate.txt")
            val hash = app.bookFingerprint(original)
            val record = Book(key, "备份书名", 17, position = 96, encoding = "UTF-8", digest = hash.sha, byteSize = hash.size)
            db.books().add(record)
            db.bookmarks().add(Bookmark(key, 96, "原书签"))
            assertEquals(1, app.associateSources(tree, pendingOnly = true) {}.ambiguous)
            assertNull(db.books().find(key)?.fileUri)
            assertTrue(DocumentsContract.deleteDocument(resolver, duplicate))
            db.books().add(record.copy(uri = invalid))
            val cancellation = runCatching {
                app.associateSources(tree, pendingOnly = true) { throw kotlinx.coroutines.CancellationException() }
            }.exceptionOrNull()
            assertTrue(cancellation is kotlinx.coroutines.CancellationException)
            assertNull(db.books().find(key)?.fileUri)
            assertEquals(1, app.associateSources(tree, pendingOnly = true) {}.linked)
            assertNull(db.books().find(invalid)?.sourceUri)
            assertEquals(record.copy(sourceUri = original.toString()), db.books().find(key))
            assertEquals(96L, db.bookmarks().list(key).first().single().position)
        } finally {
            db.books().remove(key)
            db.books().remove(invalid)
            db.close()
            DocumentsContract.deleteDocument(resolver, folder)
        }
        Unit
    }

    @Test fun restoredEpubRebuildsCoverAndCleanupPreservesPendingBooks() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "primary:Download/ZReaderDirectoryTrial"
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val resolver = app.contentResolver
        org.junit.Assume.assumeTrue(resolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        })
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val tag = UUID.randomUUID().toString()
        val epub = requireNotNull(DocumentsContract.createDocument(resolver, root, "application/epub+zip", "Cover-$tag.epub"))
        val linked = "pending:$tag"
        val pending = "pending:${UUID.randomUUID()}"
        val unavailable = DocumentsContract.buildDocumentUriUsingTree(tree, "$id/Missing-$tag.txt").toString()
        val db = ShelfDatabase.open(app)
        val repo = ShelfRepository(app)
        try {
            val png = java.io.ByteArrayOutputStream()
            val bitmap = android.graphics.Bitmap.createBitmap(12, 20, android.graphics.Bitmap.Config.ARGB_8888)
            try { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) }
            finally { bitmap.recycle() }
            val entries = linkedMapOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>验收测试</dc:title></metadata><manifest><item id="body" href="body.xhtml" media-type="application/xhtml+xml"/><item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/></manifest><spine><itemref idref="body"/></spine></package>""".toByteArray(),
                "body.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>验收正文</p></body></html>""".toByteArray(),
                "cover.png" to png.toByteArray())
            java.util.zip.ZipOutputStream(requireNotNull(resolver.openOutputStream(epub))).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            val hash = app.bookFingerprint(epub)
            db.books().add(Book(linked, "迁入书籍", 17, position = 3, format = "EPUB", digest = hash.sha, byteSize = hash.size))
            db.books().add(Book(pending, "待关联书籍", 18, position = 80))
            db.books().add(Book(unavailable, "失效书籍", 19))
            db.bookmarks().add(Bookmark(linked, 2, "封面回归"))
            db.bookmarks().add(Bookmark(pending, 70, "保留书签"))
            repo.relink(linked, epub, false)
            val book = requireNotNull(db.books().find(linked))
            assertEquals(3L, book.position)
            val cover = File(app.filesDir, requireNotNull(book.coverFile))
            assertEquals(12, android.graphics.BitmapFactory.decodeFile(cover.path).width)
            assertEquals(1, repo.removeInvalid(setOf(linked, pending, unavailable)))
            assertNull(db.books().find(unavailable))
            assertEquals(80L, db.books().find(pending)?.position)
            assertEquals("保留书签", db.bookmarks().list(pending).first().single().excerpt)
            assertEquals("封面回归", db.bookmarks().list(linked).first().single().excerpt)
        } finally {
            for (key in listOf(linked, pending, unavailable)) db.books().find(key)?.let { repo.remove(it, false) }
            db.close()
            repo.close()
            DocumentsContract.deleteDocument(resolver, epub)
        }
        Unit
    }

    @Test fun protocolRejectsDuplicateKeysAndPreservesLongOffsets() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("json", ".tmp", app.cacheDir)
        try {
            file.writeText("{\"offset\":9007199254740993}")
            assertEquals(9007199254740993L, jsonObject(file).num("offset"))
            file.writeText("{\"offset\":1,\"offset\":2}")
            assertTrue(runCatching { jsonObject(file) }.isFailure)
            file.writeBytes(byteArrayOf(0x7b, 0x22, 0xc0.toByte(), 0x22, 0x7d))
            assertTrue(runCatching { jsonObject(file) }.isFailure)
            assertTrue(runCatching { validateRule("[") }.isFailure)
        } finally { file.delete() }
    }

    @Test fun digestMergeAliasesAndEncodingConflicts() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(app, ShelfDatabase::class.java).build()
        try {
            val settings = BackupSettings(com.zkryn.reader.ui.bookshelf.ShelfSort.RECENT, false, 35, null,
                com.zkryn.reader.ui.theme.ThemeMode.SYSTEM, ReadingPreferences(), emptySet())
            val existing = Book("content://old/1", "本机书名", 100, 75, 500, "GB18030",
                digest = "f".repeat(64), byteSize = 1200)
            val other = UUID.randomUUID().toString()
            db.books().addImported(existing)
            val canonical = db.backup().identities().single().id
            val incoming = PortableBook(other, emptyList(), existing.copy(uri = "pending:$other", title = "迁入书名"), "lastVerified")
            val data = BackupData(listOf(incoming), listOf(PortableMark(other, anchorKind("TXT"), 10, "迁入书签")), other, settings)
            val local = db.snapshot()
            val plan = planRestore(data, local, settings)
            assertTrue(plan.conflicts.isEmpty() && plan.newBooks.isEmpty())
            db.runInTransaction { db.merge(data, local, plan) }
            assertEquals("本机书名", db.books().list().single().title)
            assertEquals(canonical, db.backup().identities().single { it.canonical }.id)
            assertEquals(other, db.backup().identities().single { !it.canonical }.id)
            assertEquals(existing.uri, db.backup().bookmarks().single().bookUri)
            val changed = data.copy(books = listOf(incoming.copy(book = incoming.book.copy(encoding = "UTF-8"))))
            assertEquals("encoding", planRestore(changed, db.snapshot(), settings).conflicts[other])
        } finally { db.close() }
    }

    @Test fun exportPreviewRestoreAndRepeat() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val tag = UUID.randomUUID().toString()
        val root = File(app.cacheDir, "backup-test-$tag").apply { mkdir() }
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "durable").apply { mkdirs() }
        }
        fun db(name: String) = Room.databaseBuilder(app, ShelfDatabase::class.java, "$tag-$name").build()
        val archive = requireNotNull(app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply { put("_display_name", "ZReader-$tag.zreader"); put("mime_type", "application/octet-stream") }))
        val origin = LocalBackup(ctx) { db("a") }
        val target = LocalBackup(ctx) { db("b") }
        val original = PreferenceJournal(ctx).snapshot()
        val search = ctx.lastBodySearch()
        try {
            val id = UUID.randomUUID().toString()
            val alias = UUID.randomUUID().toString()
            val record = Book("pending:$id", "测试书", 123, 12, 345, "GB18030", "^第.*章$", digest = "a".repeat(64), byteSize = 789)
            val a = db("a")
            try {
                a.books().addWithId(record, id)
                a.backup().identify(BookIdentity(alias, record.uri, false))
                a.backup().insertBookmark(Bookmark(record.uri, 320, "书签"))
                a.books().markOpened(record.uri)
            } finally { a.close() }
            val name = "image-test.asset"
            val dir = File(ctx.filesDir, "shelf-background").apply { mkdirs() }
            val image = File(dir, name)
            val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
            try { image.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            val expectedImage = image.readBytes()
            ctx.shelfStore.edit { it[stringPreferencesKey("background_file")] = name }
            ctx.saveReadingPreferences(ReadingPreferences(size = 24))
            ctx.saveLastBodySearch("PRIVATE-SEARCH-$tag")
            requireNotNull(app.contentResolver.openOutputStream(archive)).close()
            assertFalse(origin.needsOverwrite(archive))
            origin.export(archive)
            val oldDigest = ctx.bookFingerprint(archive)
            assertTrue(origin.needsOverwrite(archive))
            assertEquals(24, target.preview(archive).incoming.reading.size)
            ctx.saveReadingPreferences(ReadingPreferences(size = 25))
            assertTrue(runCatching { origin.export(archive) }.isFailure)
            assertEquals(oldDigest, ctx.bookFingerprint(archive))
            origin.export(archive, overwrite = true)
            assertNotEquals(oldDigest, ctx.bookFingerprint(archive))
            val file = File(root, "export.zip")
            app.contentResolver.openInputStream(archive)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
            java.util.zip.ZipFile(file).use { zip ->
                val payload = zip.getInputStream(zip.getEntry("data.json")).bufferedReader().readText()
                assertFalse(payload.contains("PRIVATE-SEARCH"))
                assertFalse(payload.contains("pending:"))
            }
            val archiveDigest = ctx.bookFingerprint(archive)
            assertEquals(file.inputStream().use { it.transfer(64L * MIB) }, archiveDigest)
            ctx.shelfStore.edit { it.remove(stringPreferencesKey("background_file")) }
            ctx.saveReadingPreferences(ReadingPreferences(size = 17))
            ctx.saveLastBodySearch("本机搜索")
            val preview = target.preview(archive)
            assertEquals(25, preview.incoming.reading.size)
            assertEquals(setOf(id), preview.plan.newBooks)
            val empty = db("b")
            try { assertTrue(empty.books().list().isEmpty()) } finally { empty.close() }
            assertTrue(runCatching { target.restore(archive, preview) }.isFailure)
            for (fault in listOf("journal", "image", "preferences-0", "preferences-1",
                "preferences-2", "before-commit", "after-commit")) {
                target.restoreCheckpoint = { step ->
                    if (step == fault) throw java.io.IOException("测试注入：$step")
                }
                val failure = runCatching { target.restore(archive, preview, trustedChapterRules = true) }
                assertEquals("测试注入：$fault", failure.exceptionOrNull()?.message)
                assertFalse(RestoreJournal.pending(ctx))
                val committed = fault == "after-commit"
                assertEquals(if (committed) 25 else 17, ctx.snapshotSettings().reading.size)
                assertEquals("本机搜索", ctx.lastBodySearch())
                val checkDb = db("b")
                try {
                    assertEquals(if (committed) 1 else 0, checkDb.books().list().size)
                    assertEquals(if (committed) 1 else 0, checkDb.backup().bookmarks().size)
                } finally { checkDb.close() }
                if (!committed) assertNull(ctx.snapshotSettings().image)
            }
            target.restoreCheckpoint = {}
            assertEquals("本机搜索", ctx.lastBodySearch())
            assertEquals(25, ctx.snapshotSettings().reading.size)
            val restoredImage = RestoreJournal.image(ctx, requireNotNull(ctx.snapshotSettings().image))
            assertArrayEquals(expectedImage, restoredImage.readBytes())
            val again = target.preview(archive)
            assertTrue(again.plan.newBooks.isEmpty())
            target.restore(archive, again)
            val restored = db("b")
            try {
                val b = restored.books().list().single()
                assertNull(b.fileUri)
                assertEquals(record.position, b.position)
                assertEquals(b.uri, restored.books().lastRead()?.uri)
                assertEquals(listOf(Bookmark(b.uri, 320, "书签")), restored.backup().bookmarks())
                assertEquals(setOf(id, alias), restored.backup().identities().map { it.id }.toSet())
            } finally { restored.close() }
            assertFalse(RestoreJournal.pending(ctx))
            // 用两个可能的数据库判据验证重启分支。日志与资源均位于测试私有目录。
            val journal = PreferenceJournal(ctx)
            val old = journal.snapshot()
            val digest = expectedImage.inputStream().use { it.transfer(32L * MIB) }.sha
            for (committed in listOf(false, true)) {
                val batch = UUID.randomUUID().toString()
                val previous = ctx.snapshotSettings()
                val next = journal.target(previous.copy(reading = ReadingPreferences(size = 29)), previous.image)
                val entry = obj("id" to batch, "old" to old, "new" to next, "oldImage" to previous.image,
                    "newImage" to previous.image, "digest" to digest)
                val journalDir = File(ctx.noBackupFilesDir, "restore-v1").apply { mkdir() }
                File(journalDir, "restore.json").writeText(entry.toString())
                if (committed) {
                    val db = db("b")
                    try { db.backup().commit(RestoreCommit(batch)) } finally { db.close() }
                } else journal.apply(next)
                RestoreJournal.recover(ctx) { db("b") }
                assertEquals(if (committed) 29 else 25, ctx.snapshotSettings().reading.size)
                assertFalse(RestoreJournal.pending(ctx))
                assertEquals("本机搜索", ctx.lastBodySearch())
            }
        } finally {
            PreferenceJournal(ctx).apply(original)
            ctx.saveLastBodySearch(search)
            app.contentResolver.delete(archive, null, null)
            app.deleteDatabase("$tag-a")
            app.deleteDatabase("$tag-b")
            root.deleteRecursively()
        }
        Unit
    }
}
