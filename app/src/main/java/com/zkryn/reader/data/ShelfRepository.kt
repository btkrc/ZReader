/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.data

import com.zkryn.reader.backup.bookFingerprint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.failureText
import java.io.FileNotFoundException
import java.io.IOException

data class ShelfEntry(val book: Book, val problem: String?, val canRelink: Boolean = false) {
    val awaitingSource: Boolean get() = book.fileUri == null
    val invalidSource: Boolean get() = canRelink && !awaitingSource
}

internal class SourceWriteRequired(val book: Book) : IOException()

class ShelfRepository(private val context: Context) {
    private val resolver = context.contentResolver
    private val database = ShelfDatabase.open(context)
    private val books = database.books()
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun close() = database.close()

    private fun readable(uri: Uri) {
        resolver.openFileDescriptor(uri, "r")?.use { } ?: throw UserMessage(R.string.provider_unresponsive)
    }

    private fun hasWriteAccess(uri: Uri): Boolean = context.checkUriPermission(
        uri, android.os.Process.myPid(), android.os.Process.myUid(), write
    ) == PackageManager.PERMISSION_GRANTED

    private fun persistAccess(uri: Uri, allowWrite: Boolean): Int {
        val prior = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        resolver.takePersistableUriPermission(uri, read)
        var added = if (prior?.isReadPermission == true) 0 else read
        val hasWrite = allowWrite || hasWriteAccess(uri)
        if (hasWrite && prior?.isWritePermission != true) {
            try {
                resolver.takePersistableUriPermission(uri, write)
                added = added or write
            } catch (_: SecurityException) {
                // 文件提供方可能只允许持久化读取授权。
            }
        }
        return added
    }

    internal fun relink(bookUri: String, uri: Uri, allowWrite: Boolean, checkpoint: () -> Unit = {}): String {
        val book = books.find(bookUri) ?: throw UserMessage(R.string.book_not_on_shelf)
        val grants = SafBookGrants(resolver)
        if (!sourceStatus(book, grants).canRelink) throw UserMessage(R.string.relink_not_needed)
        val identity = safBookId(uri) ?: throw UserMessage(R.string.use_document_picker)
        if (!displayName(uri).endsWith(".${book.format}", ignoreCase = true)) {
            throw UserMessage(R.string.relink_format, null, book.format)
        }
        if (books.list().any { it.uri != bookUri && it.fileUri?.let(context::safDocumentUri)?.let(::safBookId) == identity }) {
            throw UserMessage(R.string.already_linked)
        }
        readable(uri)
        val fingerprint = if (book.digest != null || book.fileUri == null) context.bookFingerprint(uri, checkpoint) else null
        if (book.digest != null && (fingerprint?.sha != book.digest || fingerprint.size != book.byteSize))
            throw UserMessage(R.string.different_source)
        val added = if (DocumentsContract.isTreeUri(uri)) {
            if (grants.candidates(uri).none { it == uri }) throw UserMessage(R.string.folder_read_expired)
            0
        } else persistAccess(uri, allowWrite)
        try {
            database.runInTransaction {
                val source = uri.toString().takeUnless { it == bookUri }
                if (books.relink(bookUri, source) != 1) throw UserMessage(R.string.book_not_on_shelf)
                if (fingerprint != null) check(database.backup().fingerprint(bookUri, source, fingerprint.sha, fingerprint.size) == 1)
            }
        } catch (error: Exception) {
            if (added != 0) release(uri, added)
            throw error
        }
        book.fileUri?.takeUnless { it == uri }?.let(::releaseUnusedFileGrant)
        if (book.format == "EPUB" && book.coverFile == null) rebuildCover(bookUri, uri, checkpoint)
        return context.getString(R.string.source_relinked)
    }

    internal fun startupBook(): Book? {
        val book = books.lastRead() ?: return null
        return book.takeIf { sourceStatus(it, SafBookGrants(resolver)).problem == null }
    }

    fun list(): List<ShelfEntry> = checkSources(shelfBooks())

    internal fun shelfBooks(): List<Book> = books.list()

    internal fun checkSources(snapshot: List<Book>, checkpoint: () -> Unit = {}): List<ShelfEntry> {
        val grants = SafBookGrants(resolver)
        return snapshot.map {
            checkpoint()
            sourceStatus(it, grants)
        }
    }

    internal fun sourceStatus(bookUri: String): ShelfEntry? =
        books.find(bookUri)?.let { sourceStatus(it, SafBookGrants(resolver)) }

    private fun sourceStatus(book: Book, grants: SafBookGrants): ShelfEntry {
        val uri = book.fileUri ?: return ShelfEntry(book, context.getString(R.string.backup_waiting_source), canRelink = true)
        val document = context.safDocumentUri(uri) ?: uri
        return try {
            if (grants.openable(document) != null || document != uri && grants.openable(uri) != null) ShelfEntry(book, null)
            else ShelfEntry(book, context.getString(R.string.source_unavailable), canRelink = true)
        } catch (_: IOException) {
            ShelfEntry(book, context.getString(R.string.source_read_temporary))
        }
    }

    internal fun removeInvalid(confirmed: Set<String>): Int {
        val grants = SafBookGrants(resolver)
        return confirmed.count { key ->
            val book = books.find(key)
            if (book == null || !sourceStatus(book, grants).invalidSource) false
            else {
                remove(book, deleteSource = false)
                true
            }
        }
    }

    private fun extractCover(archive: com.zkryn.reader.reader.EpubArchive): java.io.File? {
        val path = archive.metadata.cover ?: return null
        val bitmap = try {
            com.zkryn.reader.reader.decodeEpubImage(archive.bytes(path, 8 * 1024 * 1024), 384)
        } catch (_: IOException) { return null }
          catch (_: IllegalArgumentException) { return null } ?: return null
        try {
            val file = java.io.File.createTempFile("cover-", ".jpg", context.filesDir)
            try {
                file.outputStream().use {
                    if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it))
                        throw UserMessage(R.string.save_cover_failed)
                }
                return file
            } catch (failure: Exception) {
                file.delete()
                throw failure
            }
        } finally { bitmap.recycle() }
    }

    private fun rebuildCover(key: String, uri: Uri, checkpoint: () -> Unit) {
        var asset: java.io.File? = null
        try {
            ReaderCache.from(context).acquire(key).use { cache ->
                resolver.openInputStream(uri)?.use { stream ->
                    com.zkryn.reader.reader.EpubArchive.open(stream, cache.directory(), checkpoint).use { archive ->
                        asset = extractCover(archive)
                    }
                }
            }
            asset?.let { if (books.attachCover(key, it.name) == 1) asset = null }
        } catch (cancel: java.util.concurrent.CancellationException) {
            throw cancel
        } catch (_: IOException) {
            // 书源已关联，封面读取失败时沿用文字封面。
        } catch (_: SecurityException) {
            // 关联后授权仍可能被系统撤销。
        } finally { asset?.delete() }
    }

    private fun displayName(uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: throw UserMessage(R.string.file_name_unavailable)

    fun importFiles(uris: List<Uri>, allowWrite: Boolean, tree: Uri? = null): String {
        var added = 0
        var duplicate = 0
        var failed = 0
        var firstError = ""
        val currentBooks = books.list()
        val unlinked = currentBooks.filter { it.fileUri == null && it.digest != null }.toMutableList()
        val identities = currentBooks.mapNotNull { book ->
            book.fileUri?.let(context::safDocumentUri)?.let(::safBookId)
        }.toMutableSet()
        for (uri in uris) {
            var newGrants = 0
            var newCover: java.io.File? = null
            try {
                val identity = safBookId(uri) ?: throw UserMessage(R.string.use_document_picker)
                if (tree != null && (uri.authority != tree.authority ||
                        !DocumentsContract.isTreeUri(uri) ||
                        DocumentsContract.getTreeDocumentId(uri) != DocumentsContract.getTreeDocumentId(tree) ||
                        resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission })) {
                    throw SecurityException(context.getString(R.string.folder_read_expired))
                }
                val name = displayName(uri)
                val epub = name.endsWith(".epub", ignoreCase = true)
                require(epub || name.endsWith(".txt", ignoreCase = true)) { throw UserMessage(R.string.only_txt_epub) }
                readable(uri)
                if (tree == null) newGrants = persistAccess(uri, allowWrite)
                if (identity in identities || books.find(uri.toString()) != null) {
                    duplicate++
                    newGrants = 0
                    continue
                }
                val format = if (epub) "EPUB" else "TXT"
                val pending = unlinked.filter { it.format == format }
                if (pending.isNotEmpty()) {
                    val hash = context.bookFingerprint(uri)
                    val matches = pending.filter { it.digest == hash.sha && it.byteSize == hash.size }
                    if (matches.isNotEmpty()) {
                        val match = matches.singleOrNull() ?: throw UserMessage(R.string.backup_ambiguous, null, matches.size)
                        relink(match.uri, uri, allowWrite)
                        unlinked.remove(match)
                        identities.add(identity)
                        newGrants = 0
                        added++
                        continue
                    }
                }
                val title = name.substringBeforeLast('.').trim().ifBlank { name }
                val book = if (!epub) Book(uri.toString(), title, System.currentTimeMillis())
                else ReaderCache.from(context).acquire(uri.toString()).use { cache ->
                    val input = resolver.openInputStream(uri) ?: throw UserMessage(R.string.open_epub_failed)
                    input.use { stream ->
                        com.zkryn.reader.reader.EpubArchive.open(stream, cache.directory()).use { archive ->
                            val meta = archive.metadata
                            newCover = extractCover(archive)
                            Book(uri.toString(), meta.title.ifBlank { title }, System.currentTimeMillis(),
                                format = "EPUB", author = meta.author, coverFile = newCover?.name)
                        }
                    }
                }
                val row = books.addImported(book)
                newGrants = 0
                if (row == -1L) duplicate++ else {
                    identities.add(identity)
                    newCover = null
                    added++
                }
            } catch (error: Exception) {
                failed++
                if (firstError.isEmpty()) firstError = when (error) {
                    is SecurityException -> context.getString(R.string.read_access_failed)
                    is FileNotFoundException -> context.getString(R.string.file_missing)
                    else -> context.failureText(error, R.string.read_file_failed)
                }
            } finally {
                if (newGrants != 0) release(uri, newGrants)
                newCover?.delete()
            }
        }
        val summary = context.getString(R.string.import_summary, added, duplicate, failed)
        return if (firstError.isEmpty()) summary else context.getString(R.string.import_summary_error, summary, firstError)
    }

    private fun release(uri: Uri, flags: Int) {
        try {
            resolver.releasePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // 授权已失效时无需再次释放。
        }
    }

    private fun releaseUnusedFileGrant(uri: Uri) {
        if (isBookTree(uri)) return
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        if (books.list().any { book -> book.fileUri == uri || book.fileUri?.let(::safBookId)?.let { it == safBookId(uri) } == true }) return
        val flags = (if (grant.isReadPermission) read else 0) or (if (grant.isWritePermission) write else 0)
        if (flags != 0) release(uri, flags)
    }

    fun rename(book: Book, title: String) {
        require(title.isNotBlank()) { throw UserMessage(R.string.empty_book_title) }
        books.rename(book.uri, title.trim())
    }

    fun remove(book: Book, deleteSource: Boolean) = remove(book.uri, deleteSource, null)

    internal fun deleteAuthorizedSource(bookUri: String, authorizedUri: Uri, allowWrite: Boolean) =
        remove(bookUri, true, authorizedUri, allowWrite)

    private fun remove(bookUri: String, deleteSource: Boolean, authorizedUri: Uri?, allowWrite: Boolean = false) {
        val current = books.find(bookUri) ?: throw UserMessage(R.string.book_not_on_shelf)
        val uri = current.fileUri
        if (deleteSource) {
            if (uri == null) throw UserMessage(R.string.source_unavailable)
            val source = if (authorizedUri != null) {
                requireSameDocument(uri, authorizedUri)
                if (allowWrite && hasWriteAccess(authorizedUri)) authorizedUri
                else SafBookGrants(resolver).openable(authorizedUri, write = true)
                    ?: throw UserMessage(R.string.provider_no_write)
            } else {
                val document = context.safDocumentUri(uri)
                    ?: throw UserMessage(R.string.not_deletable_document)
                val grants = SafBookGrants(resolver)
                grants.openable(document, write = true)
                    ?: document.takeIf { grants.candidates(document, write = true).firstOrNull() == document }
                    ?: throw SourceWriteRequired(current)
            }
            try {
                val columns = arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS)
                resolver.query(source, columns, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) throw FileNotFoundException()
                    val mime = cursor.getString(cursor.getColumnIndexOrThrow(columns[0]))
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) throw UserMessage(R.string.source_is_folder)
                    val flags = cursor.getInt(cursor.getColumnIndexOrThrow(columns[1]))
                    if (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE == 0) {
                        throw UserMessage(R.string.delete_not_supported)
                    }
                } ?: throw UserMessage(R.string.delete_capability_unknown)
                if (!DocumentsContract.deleteDocument(resolver, source)) {
                    throw UserMessage(R.string.provider_delete_failed)
                }
            } catch (error: SecurityException) {
                if (authorizedUri == null) throw SourceWriteRequired(current)
                throw UserMessage(R.string.provider_delete_denied, error)
            } catch (error: FileNotFoundException) {
                throw UserMessage(R.string.source_missing_delete, error)
            } catch (error: IllegalArgumentException) {
                throw UserMessage(R.string.source_cannot_locate, error)
            }
        }
        books.remove(current.uri)
        ReaderCache.from(context).removeBook(current.uri)
        current.coverFile?.takeIf { it.matches(Regex("cover-[0-9]+\\.jpg")) }
            ?.let { java.io.File(context.filesDir, it).delete() }
        uri?.let(::releaseUnusedFileGrant)
    }

    private fun requireSameDocument(original: Uri, selected: Uri) {
        val identity = context.safDocumentUri(original)?.let(::safBookId)
        if (identity == null || identity != safBookId(selected)) {
            throw UserMessage(R.string.different_source)
        }
    }
}

