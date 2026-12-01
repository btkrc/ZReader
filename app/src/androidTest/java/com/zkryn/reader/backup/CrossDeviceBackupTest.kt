/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.awaitReader
import com.zkryn.reader.readyReader
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.bookshelf.savedBookDirectory
import com.zkryn.reader.ui.bookshelf.shelfStore
import com.zkryn.reader.ui.reader.*
import com.zkryn.reader.ui.theme.ThemeMode
import com.zkryn.reader.ui.theme.saveThemeMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class CrossDeviceBackupTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app = test.targetContext
    private val resolver = app.contentResolver
    private val authorities = "com.android.externalstorage.documents"
    private val sourcePath = "primary:Documents/ZRAuditOld"
    private val targetPath = "primary:Documents/ZRAuditNew"
    private val expectedPositions = mapOf("TXT" to 96L, "EPUB" to 144L)
    private val prefs = ReadingPreferences(size = 24, indent = 3, backgroundRgb = 0xddc090, textRgb = 0x3e3422,
        nightBackgroundRgb = 0x171717, nightTextRgb = 0xeeeeee)

    private fun requirePhase(value: String) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("auditCrossDevice") == value)
    }

    private fun granted(path: String) = DocumentsContract.buildTreeDocumentUri(authorities, path).also { uri ->
        assertTrue("要求实际的 SAF 持久读授权：$path", resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
    }

    private fun document(path: String, file: String) =
        DocumentsContract.buildDocumentUriUsingTree(granted(path), "$path/$file")

    private fun newArchive(name: String) = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put("_display_name", name)
            put("mime_type", "application/octet-stream")
        }))

    @Test fun exportFromSourceDevice() = runBlocking {
        requirePhase("source")
        val tree = granted(sourcePath)
        val repo = ShelfRepository(app)
        val txt = document(sourcePath, "Old.txt")
        val epub = document(sourcePath, "Old.epub")
        try { repo.importFiles(listOf(txt, epub), allowWrite = false, tree = tree) } finally { repo.close() }
        val db = ShelfDatabase.open(app)
        try {
            val books = db.books().list()
            assertEquals(2, books.size)
            for (book in books) {
                val at = expectedPositions.getValue(book.format)
                db.books().saveReading(book.uri, at, 37, if (book.format == "TXT") "UTF-8" else "自动", "")
                db.bookmarks().add(Bookmark(book.uri, at - 8, "audit-${book.format}"))
                db.backup().identify(BookIdentity(if (book.format == "TXT") TXT_ALIAS else EPUB_ALIAS, book.uri, false))
            }
            db.books().markOpened(books.single { it.format == "EPUB" }.uri)
        } finally { db.close() }
        app.saveReadingPreferences(prefs)
        app.saveThemeMode(ThemeMode.NIGHT)
        app.storeChapterRule("^第.*章$")
        app.saveLastBodySearch("source-term")
        val image = RestoreJournal.image(app, "image-cross-audit.asset")
        image.parentFile!!.mkdirs()
        val bitmap = Bitmap.createBitmap(17, 23, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xff315779.toInt())
            image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        app.shelfStore.edit { data ->
            data[stringPreferencesKey("background_file")] = image.name
            data[intPreferencesKey("background_mask")] = 47
        }
        val backup = newArchive("ZReader-CrossAudit.zreader")
        checkNotNull(resolver.openOutputStream(backup)).close()
        LocalBackup(app).export(backup)
        println("CROSS_AUDIT source image=${image.inputStream().use { it.transfer(32L * MIB).sha }}")
    }

    @Test fun restoreOnUnrelatedTargetDevice() = runBlocking {
        requirePhase("target")
        assertTrue(resolver.persistedUriPermissions.isEmpty())
        assertNull(app.savedBookDirectory())
        val archive = newArchive("ZReader-CrossAudit-Import.zreader")
        try {
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "cat /sdcard/Download/ZReader-CrossAudit.zreader")).use { input ->
                checkNotNull(resolver.openOutputStream(archive)).use { input.copyTo(it) }
            }
            app.saveLastBodySearch("target-term")
            val backup = LocalBackup(app)
            val preview = backup.preview(archive)
            assertEquals(2, preview.plan.pending)
            backup.restore(archive, preview, trustedChapterRules = true)
            assertTrue(backup.preview(archive).plan.newBooks.isEmpty())
        } finally { resolver.delete(archive, null, null) }
        assertTrue(resolver.persistedUriPermissions.isEmpty())
        assertNull(app.savedBookDirectory())
        val db = ShelfDatabase.open(app)
        try { assertTrue(checkShelf(db).all { it.fileUri == null }) } finally { db.close() }
        val settings = app.snapshotSettings()
        assertEquals(prefs, settings.reading)
        assertEquals(ThemeMode.NIGHT, settings.theme)
        assertEquals(47, settings.mask)
        assertEquals(setOf("^第.*章$"), settings.rules)
        assertEquals("target-term", app.lastBodySearch())
        val image = RestoreJournal.image(app, checkNotNull(settings.image))
        val bitmap = checkNotNull(BitmapFactory.decodeFile(image.path))
        try {
            assertEquals(17, bitmap.width)
            assertEquals(23, bitmap.height)
            assertEquals(0xff315779.toInt(), bitmap.getPixel(0, 0))
        } finally { bitmap.recycle() }
        println("CROSS_AUDIT target image=${image.inputStream().use { it.transfer(32L * MIB).sha }}")
    }

    @Test fun associateRenamedSourcesAndResumeReadingOnTarget() {
        requirePhase("associate")
        val tree = granted(targetPath)
        assertFalse(resolver.persistedUriPermissions.any { it.uri.toString().contains("ZRAuditOld") })
        val db = ShelfDatabase.open(app)
        try {
            val before = checkShelf(db).associateBy { it.format }
            assertTrue(before.values.all { it.fileUri == null })
            assertEquals(2, runBlocking { app.associateSources(tree, pendingOnly = true) {} }.linked)
            for (book in checkShelf(db)) {
                val name = if (book.format == "TXT") "Renamed.txt" else "Renamed.epub"
                val source = document(targetPath, "Moved/$name")
                assertEquals(source, book.fileUri)
                val fingerprint = app.bookFingerprint(source)
                assertEquals(before.getValue(book.format).digest, fingerprint.sha)
                assertEquals(before.getValue(book.format).byteSize, fingerprint.size)
                assertEquals(before.getValue(book.format).uri, book.uri)
                ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", book.uri)).use {
                    ui.awaitReader()
                    assertTrue(book.position in ui.onNode(readyReader).fetchSemanticsNode().config[ReadingRangeKey])
                }
            }
        } finally { db.close() }
    }

    private fun checkShelf(db: ShelfDatabase): List<Book> {
        val books = db.books().list()
        assertEquals(2, books.size)
        assertEquals("EPUB", db.books().lastRead()?.format)
        val ids = db.backup().identities()
        for (book in books) {
            val at = expectedPositions.getValue(book.format)
            assertEquals(at, book.position)
            assertEquals(37, book.progress)
            assertTrue(checkNotNull(book.digest).length == 64)
            assertEquals(listOf(Bookmark(book.uri, at - 8, "audit-${book.format}")),
                db.backup().bookmarks().filter { it.bookUri == book.uri })
            val alias = if (book.format == "TXT") TXT_ALIAS else EPUB_ALIAS
            assertTrue(ids.contains(BookIdentity(alias, book.uri, false)))
        }
        return books
    }

    private companion object {
        const val TXT_ALIAS = "94dd7296-c38a-4dbc-a035-c509b67eebb1"
        const val EPUB_ALIAS = "030719ac-31bf-4c45-8506-5ebcb8b28567"
    }
}
