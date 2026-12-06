/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.bookshelf.backgroundLock
import com.zkryn.reader.ui.bookshelf.decodeShelfBackground
import com.zkryn.reader.ui.bookshelf.MAX_BACKGROUND_PIXELS
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.io.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable

internal data class BackupPreview(val plan: RestorePlan, val incoming: BackupSettings,
    val previous: BackupSettings, val bookCount: Int, val bookmarkCount: Int, val importedRuleCount: Int, val archiveSha: String,
    internal val snapshot: ShelfSnapshot, internal val verified: List<Book>)

internal val shelfWriteLock = Mutex()
internal val backupOperations = Mutex()
internal suspend fun <T> snapshotLock(block: suspend () -> T): T = shelfWriteLock.withLock {
    backgroundLock.withLock { settingsLock.withLock { block() } }
}

internal class LocalBackup(private val context: Context,
    private val openDatabase: () -> ShelfDatabase = { ShelfDatabase.open(context) }) {
    internal var restoreCheckpoint: (String) -> Unit = {}
    private val resolver get() = context.contentResolver
    private fun checkpoint(job: Job): () -> Unit = { job.ensureActive() }
    private suspend fun <T> work(block: suspend (File, ShelfDatabase, Job) -> T): T = withContext(Dispatchers.IO) {
        backupOperations.withLock {
            check(!RestoreJournal.pending(context))
            com.zkryn.reader.ui.reader.ReaderModel.awaitSavedPreferences()
            val folder = File(context.cacheDir, "backup-work")
            // 只回收本服务在进程中断后留下的私有暂存。
            if (folder.exists()) check(folder.deleteRecursively())
            check(folder.mkdir())
            val db = openDatabase()
            try { block(folder, db, currentCoroutineContext().job) }
            finally { db.close(); folder.deleteRecursively() }
        }
    }

    private fun validateImage(folder: File, data: BackupData) {
        if (data.settings.image == null) return
        val file = File(folder, "background")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
            bounds.outWidth.toLong() * bounds.outHeight <= MAX_BACKGROUND_PIXELS)
        decodeShelfBackground(file).recycle()
    }

    private fun unpack(archive: File, folder: File, job: Job): BackupData {
        val entries = BackupZip.unpack(archive, folder, checkpoint(job))
        return BackupProtocol.read(folder, entries, checkpoint(job)).also { validateImage(folder, it) }
    }
    private fun stage(uri: Uri, folder: File, job: Job): Pair<BackupData, String> {
        require(uri.scheme == "content")
        val file = File(folder, "source.zip")
        val info = file.outputStream().use { out -> requireNotNull(resolver.openInputStream(uri)).use {
            it.transfer(64L * MIB, out, checkpoint(job))
        } }
        return unpack(file, folder, job) to info.sha
    }
    private fun fingerprint(book: Book, job: Job): Payload? {
        val uri = book.fileUri ?: return null
        return try { context.bookFingerprint(context.bookReadUri(uri), checkpoint(job)) }
        catch (e: CancellationException) { throw e }
        catch (e: SourceChanged) { throw e }
        catch (_: IOException) { null }
        catch (_: SecurityException) { null }
        catch (_: IllegalArgumentException) { null }
    }

    suspend fun needsOverwrite(destination: Uri): Boolean = withContext(Dispatchers.IO) {
        exportErrors { !destinationIsEmpty(destination) }
    }

    private fun destinationIsEmpty(destination: Uri): Boolean {
        require(destination.scheme == "content")
        val size = resolver.query(destination, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { value -> value >= 0 } else null
        }
        if (size != null && size > 0) return false
        val empty = try { resolver.openInputStream(destination)?.use { it.read() == -1 } }
            catch (e: SecurityException) { if (size == 0L) true else throw e }
        return empty ?: if (size == 0L) true else throw UserMessage(R.string.backup_export_unsupported)
    }

    private fun isNoSpace(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
        it is ErrnoException && it.errno == OsConstants.ENOSPC ||
            it is IOException && it.message?.let { message ->
                message.contains("ENOSPC") || message.contains("No space left on device", ignoreCase = true)
            } == true
    }

    private inline fun <T> exportErrors(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw UserMessage(R.string.backup_export_permission, e)
    } catch (e: IOException) {
        if (e !is UserMessage && isNoSpace(e)) throw UserMessage(R.string.backup_export_space, e)
        throw e
    }

    suspend fun export(destination: Uri, overwrite: Boolean = false, onWrite: () -> Unit = {}) = exportErrors {
        work { folder, db, job -> exportArchive(destination, overwrite, onWrite, folder, db, job) }
    }

    private suspend fun exportArchive(destination: Uri, overwrite: Boolean, onWrite: () -> Unit,
        folder: File, db: ShelfDatabase, job: Job) {
        require(destination.scheme == "content")
        val (snapshot, settings) = snapshotLock {
            val snap = db.runInTransaction(Callable { db.snapshot() })
            val prefs = context.snapshotSettings()
            val digest = prefs.image?.let { name ->
                val image = RestoreJournal.image(context, name)
                File(folder, "background").outputStream().use { output ->
                    image.inputStream().use { it.transfer(32L * MIB, output, checkpoint(job)).sha }
                }
            }
            snap to prefs.copy(image = digest)
        }
        val destinationId = context.safDocumentUri(destination)?.let(::safBookId)
        if (snapshot.books.any { b ->
            val uri = b.fileUri
            uri == destination || destinationId != null && uri?.let(context::safDocumentUri)?.let(::safBookId) == destinationId
        }) throw UserMessage(R.string.backup_export_unsupported)
        val ids = snapshot.ids.groupBy { it.bookUri }
        val records = snapshot.books.map { b ->
            val all = ids.getValue(b.uri)
            val primary = all.single { it.canonical }.id
            val hash = fingerprint(b, job)
            val state = when {
                hash != null -> "current"
                b.digest != null -> "lastVerified"
                else -> "unknown"
            }
            val refreshed = if (hash == null) b else b.copy(digest = hash.sha, byteSize = hash.size)
            if (hash != null) check(db.backup().fingerprint(b.uri, b.sourceUri, hash.sha, hash.size) == 1)
            PortableBook(primary, all.filterNot { it.canonical }.map { it.id }, refreshed, state)
        }
        val keys = records.associateBy { it.book.uri }
        val marks = snapshot.marks.map { m ->
            val record = keys.getValue(m.bookUri)
            PortableMark(record.id, anchorKind(record.book.format), m.position, m.excerpt)
        }
        val data = BackupData(records, marks, snapshot.last?.let { keys.getValue(it).id }, settings)
        val files = linkedMapOf("data.json" to File(folder, "data.json"))
        BackupProtocol.write(files.getValue("data.json"), data, checkpoint(job))
        settings.image?.let { files["images/$it"] = File(folder, "background") }
        val entries = JSONArray()
        files.forEach { (name, file) ->
            val info = file.inputStream().use { it.transfer(32L * MIB, checkpoint = checkpoint(job)) }
            entries.put(obj("name" to name, "bytes" to info.size, "sha256" to info.sha))
        }
        val app = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val version = if (android.os.Build.VERSION.SDK_INT >= 28) app.longVersionCode else app.versionCode.toLong()
        val manifest = File(folder, "manifest.json")
        manifest.writeText(obj("format" to "zreader", "version" to 1, "writerVersionCode" to version,
            "writerVersionName" to app.versionName, "createdAt" to Instant.now().toString(), "entries" to entries).toString())
        files["manifest.json"] = manifest
        val zip = File(folder, "export.zip")
        BackupZip.pack(zip, files, checkpoint(job))
        unpack(zip, folder, job)
        val previous = if (destinationIsEmpty(destination)) null else {
            if (!overwrite) throw UserMessage(R.string.backup_export_unsupported)
            val oldFolder = File(folder, "previous").apply { check(mkdir()) }
            val old = File(oldFolder, "source.zip")
            try {
                stage(destination, oldFolder, job)
            } catch (e: IllegalArgumentException) {
                throw UserMessage(R.string.backup_export_unsupported, e)
            } catch (e: IOException) {
                if (isNoSpace(e) || e is FileNotFoundException) throw e
                throw UserMessage(R.string.backup_export_unsupported, e)
            }
            old
        }
        if (DocumentsContract.isDocumentUri(context, destination)) {
            val flags = DocumentsContract.Document.COLUMN_FLAGS
            val writable = resolver.query(destination, arrayOf(flags), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0
                else null
            }
            if (writable == false) throw UserMessage(R.string.backup_export_unsupported)
        }
        job.ensureActive()
        withContext(Dispatchers.Main.immediate) { onWrite() }
        withContext(NonCancellable) {
            var started = false
            try {
                writeBackup(destination, zip, verify = previous != null) { started = true }
            } catch (failure: Exception) {
                if (started && previous != null) {
                    try {
                        writeBackup(destination, previous, verify = true)
                    } catch (rollback: Exception) {
                        failure.addSuppressed(rollback)
                        throw UserMessage(R.string.backup_export_rollback_failed, failure)
                    }
                }
                throw failure
            }
        }
    }

    private fun writeBackup(destination: Uri, archive: File, verify: Boolean, onOpen: () -> Unit = {}) {
        val output = try { resolver.openOutputStream(destination, "wt") }
            catch (e: UnsupportedOperationException) { throw UserMessage(R.string.backup_export_unsupported, e) }
        val expected = (output ?: throw IOException("未能打开备份输出流")).use {
            onOpen()
            archive.inputStream().use { input -> input.transfer(64L * MIB, it) }
        }
        val input = try { resolver.openInputStream(destination) }
            catch (e: SecurityException) { if (verify) throw e else null }
        if (input == null && verify ||
            input?.use { it.transfer(64L * MIB) != expected } == true) throw IOException("备份回读校验失败")
    }

    private suspend fun preview(data: BackupData, sha: String, db: ShelfDatabase, folder: File, job: Job): BackupPreview {
        val (snapshot, prefs) = snapshotLock {
            db.runInTransaction(Callable { db.snapshot() }) to context.snapshotSettings()
        }
        val unreadable = mutableSetOf<String>()
        val verified = snapshot.books.map { b ->
            val hash = fingerprint(b, job)
            if (hash == null) {
                if (b.fileUri != null) unreadable.add(b.uri)
                b
            } else b.copy(digest = hash.sha, byteSize = hash.size)
        }
        val current = prefs.image?.let { name ->
            backgroundLock.withLock {
                RestoreJournal.image(context, name).inputStream().use { it.transfer(32L * MIB, checkpoint = checkpoint(job)).sha }
            }
        }
        val checked = snapshot.copy(books = verified)
        val plan = planRestore(data, checked, prefs.copy(image = current), unreadable)
        validateMergedCapacity(data, checked, plan, prefs, unreadable, File(folder, "merged.json"), checkpoint(job))
        val rules = (data.settings.rules - prefs.rules).toMutableSet()
        data.books.filter { it.id in plan.newBooks && it.book.chapterRule.isNotBlank() }.forEach { rules.add(it.book.chapterRule) }
        return BackupPreview(plan, data.settings, prefs, data.books.size, data.marks.size, rules.size, sha, snapshot, verified)
    }
    suspend fun preview(source: Uri) = work { folder, db, job ->
        val (data, sha) = stage(source, folder, job)
        preview(data, sha, db, folder, job)
    }

    suspend fun restore(source: Uri, confirmation: BackupPreview, trustedChapterRules: Boolean = false,
        onCommit: () -> Unit = {}) = work { folder, db, job ->
        val (data, sha) = stage(source, folder, job)
        check(sha == confirmation.archiveSha)
        val fresh = preview(data, sha, db, folder, job)
        check(fresh == confirmation && fresh.plan.conflicts.isEmpty())
        require(fresh.importedRuleCount == 0 || trustedChapterRules)
        snapshotLock {
            check(context.snapshotSettings() == fresh.previous)
            job.ensureActive()
            withContext(NonCancellable) {
                RestoreAccess.begin()
                try {
                    // 禁止新阅读写入后，核对刚完成容量校验的书架，再创建日志或资源。
                    check(db.runInTransaction(Callable { db.snapshot() }) == fresh.snapshot)
                    onCommit()
                    RestoreJournal.apply(context, db, folder, data, fresh, restoreCheckpoint)
                }
                finally { RestoreAccess.end(RestoreJournal.pending(context)) }
            }
        }
    }
}
