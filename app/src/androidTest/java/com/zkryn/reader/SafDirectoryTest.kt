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
import android.provider.DocumentsContract
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.Bookmark
import com.zkryn.reader.data.LastReadBook
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.data.ShelfRepository
import com.zkryn.reader.data.bookReadUri
import com.zkryn.reader.ui.bookshelf.DirectoryLocation
import com.zkryn.reader.ui.bookshelf.queryBookDirectory
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.reader.ReadingRangeKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class SafDirectoryTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun openPicker() {
        val importButton = hasText("导入书籍") and hasClickAction() and isEnabled()
        ui.waitUntil(15_000) { ui.onAllNodes(importButton).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(importButton).performClick()
    }

    @Test fun relinkingMovedBookPreservesStableRecordAndBookmarks() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("先在模拟器中授权专用测试目录", args.getString("safDirectoryTrial") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = app.contentResolver
        val rootId = "primary:Download/ZReaderDirectoryTrial"
        val authority = "com.android.externalstorage.documents"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, rootId)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val marker = java.util.UUID.randomUUID().toString().take(8)
        val original = DocumentsContract.buildDocumentUri(authority, "$rootId/Missing-$marker.txt")
        val replacement = checkNotNull(DocumentsContract.createDocument(resolver, root, "text/plain", "Moved-$marker.txt"))
        val db = ShelfDatabase.open(app)
        val repository = ShelfRepository(app)
        val priorLastRead = db.books().lastRead()?.uri
        try {
            checkNotNull(resolver.openOutputStream(replacement)).bufferedWriter().use {
                it.write("故乡的山路蜿蜒过树林。\n".repeat(100))
            }
            val book = Book(original.toString(), "保留原书名", 12, progress = 17, position = 96,
                encoding = "UTF-8", chapterRule = "章节规则")
            val bookmark = Bookmark(book.uri, 96, "树林")
            db.books().addImported(book)
            db.books().markOpened(book.uri)
            runBlocking { db.bookmarks().add(bookmark) }
            val before = checkNotNull(db.books().find(book.uri))
            assertTrue(checkNotNull(repository.sourceStatus(book.uri)).canRelink)
            assertEquals(app.getString(R.string.source_relinked), repository.relink(book.uri, replacement, false))
            assertEquals(before.copy(sourceUri = replacement.toString()), db.books().find(book.uri))
            assertEquals(listOf(bookmark), runBlocking { db.bookmarks().list(book.uri).first() })
            assertEquals(book.uri, repository.startupBook()?.uri)
            assertEquals(replacement, app.bookReadUri(checkNotNull(db.books().find(book.uri)).fileUri))
            assertNull(repository.sourceStatus(book.uri)?.problem)
            assertThrows(IOException::class.java) { repository.relink(book.uri, replacement, false) }
            assertEquals(app.getString(R.string.import_summary, 0, 1, 0), repository.importFiles(listOf(replacement), false, tree))
            ActivityScenario.launch<ReaderActivity>(Intent(app, ReaderActivity::class.java).putExtra("bookUri", book.uri)).use {
                ui.awaitReader()
                assertTrue(96L in ui.onNode(readyReader).fetchSemanticsNode().config[ReadingRangeKey])
            }
        } finally {
            db.books().remove(original.toString())
            priorLastRead?.let { db.books().storeLastRead(LastReadBook(it)) }
            repository.close()
            db.close()
            DocumentsContract.deleteDocument(resolver, replacement)
        }
    }

    @Test fun importTreeAndDeleteLegacyAliasWithPersistedGrant() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val rootId = "primary:Download/ZReaderDirectoryTrial"
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", rootId)
        assumeTrue("先在模拟器中授权专用测试目录", args.getString("safDirectoryTrial") == "true")
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission })
        val txtId = "$rootId/Subdir/DirectoryTrial.txt"
        val epubId = "$rootId/Subdir/DirectoryTrial.epub"
        val legacy = DocumentsContract.buildDocumentUri(checkNotNull(tree.authority), txtId)
        val txt = DocumentsContract.buildDocumentUriUsingTree(tree, txtId)
        val epub = DocumentsContract.buildDocumentUriUsingTree(tree, epubId)
        val db = ShelfDatabase.open(app)
        val repository = ShelfRepository(app)
        try {
            val book = Book(legacy.toString(), "DirectoryTrial TXT", 0, position = 12, progress = 17)
            db.books().addImported(book)
            runBlocking { db.bookmarks().add(Bookmark(book.uri, 12, "测试书签")) }
            assertEquals(txt, app.bookReadUri(legacy))
            assertNull(repository.list().first { it.book.uri == book.uri }.problem)
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                openPicker()
                ui.waitUntil(10_000) { ui.onAllNodesWithText("Subdir").fetchSemanticsNodes().isNotEmpty() ||
                    ui.onAllNodesWithText("DirectoryTrial.txt").fetchSemanticsNodes().isNotEmpty() }
                if (ui.onAllNodesWithText("DirectoryTrial.txt").fetchSemanticsNodes().isEmpty()) {
                    ui.onNodeWithText("Subdir").performClick()
                }
                ui.waitUntil(10_000) { ui.onAllNodesWithText("DirectoryTrial.epub").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("DirectoryTrial.ignore").assertDoesNotExist()
                ui.onNodeWithText("全选").performClick()
                ui.onNodeWithText("已选 2 本").assertIsDisplayed()
                ui.onNodeWithText("取消全选").performClick()
                ui.onNodeWithText("已选 0 本").assertIsDisplayed()
                ui.onNodeWithText("取消").performClick()
                scene.recreate()
                openPicker()
                ui.waitUntil(10_000) { ui.onAllNodesWithText("DirectoryTrial.epub").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("DirectoryTrial.txt").performClick()
                ui.onNodeWithText("DirectoryTrial.epub").performClick()
                ui.onNodeWithText("导入（2）").performClick()
                ui.waitUntil(15_000) { db.books().find(epub.toString()) != null }
            }
            assertNull(db.books().find(txt.toString()))
            assertEquals(12L, db.books().find(book.uri)?.position)
            assertEquals(17, db.books().find(book.uri)?.progress)
            assertEquals(listOf(Bookmark(book.uri, 12, "测试书签")), runBlocking { db.bookmarks().list(book.uri).first() })
            val failure = assertThrows(IOException::class.java) { repository.deleteAuthorizedSource(book.uri, epub, true) }
            assertEquals(R.string.different_source, (failure as UserMessage).resource)
            assertNotNull(db.books().find(book.uri))
            assertTrue(app.contentResolver.openFileDescriptor(txt, "r")?.use { true } == true)
            repository.remove(book, deleteSource = true)
            assertNull(db.books().find(book.uri))
            val subdir = DirectoryLocation(tree, listOf("$rootId/Subdir"))
            assertFalse(app.queryBookDirectory(subdir).entries.any { it.uri == txt })
            repository.remove(checkNotNull(db.books().find(epub.toString())), deleteSource = true)
            assertNull(db.books().find(epub.toString()))
            assertFalse(app.queryBookDirectory(subdir).entries.any { it.uri == epub })
            assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission })
        } finally {
            db.books().remove(legacy.toString())
            db.books().remove(epub.toString())
            repository.close()
            db.close()
        }
    }

    @Test fun removesDeletedRowsOnResumeAndOnlySelectsCurrentBooks() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("先在模拟器中授权专用测试目录", args.getString("safDirectoryTrial") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = app.contentResolver
        val rootId = "primary:Download/ZReaderDirectoryTrial"
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", rootId)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val marker = java.util.UUID.randomUUID().toString().take(8)
        val folderName = "Refresh-$marker"
        val fileName = "Refresh-$marker.txt"
        val folder = checkNotNull(DocumentsContract.createDocument(resolver, root,
            DocumentsContract.Document.MIME_TYPE_DIR, folderName))
        var file: Uri? = null
        var removed = false
        try {
            file = checkNotNull(DocumentsContract.createDocument(resolver, root, "text/plain", fileName))
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                openPicker()
                ui.waitUntil(10_000) { ui.onAllNodesWithText("上一级").fetchSemanticsNodes().isNotEmpty() ||
                    ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isNotEmpty() }
                if (ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isEmpty()) {
                    ui.onNodeWithText("上一级").performClick()
                }
                ui.waitUntil(10_000) { ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("全选").performClick()
                ui.onNodeWithText(fileName).assertIsOn()
                ui.onNodeWithText(folderName).assertHasClickAction()
                ui.onNodeWithText("已选 1 本").assertIsDisplayed()
                scene.moveToState(Lifecycle.State.CREATED)
                assertTrue(DocumentsContract.deleteDocument(resolver, folder))
                assertTrue(DocumentsContract.deleteDocument(resolver, file))
                removed = true
                scene.moveToState(Lifecycle.State.RESUMED)
                ui.waitUntil(10_000) {
                    ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isEmpty() &&
                        ui.onAllNodesWithText("已选 0 本").fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithText(fileName).assertDoesNotExist()
                ui.onNodeWithText("全选").assertIsNotEnabled()
            }
        } finally {
            if (!removed) {
                runCatching { DocumentsContract.deleteDocument(resolver, folder) }
                file?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            }
        }
    }
}
