/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.zkryn.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

internal object RestoreJournal {
    private fun directory(c: Context) = File(c.noBackupFilesDir, "restore-v1")
    private fun journal(c: Context) = File(directory(c), "restore.json")
    fun pending(c: Context) = directory(c).exists()
    fun image(c: Context, name: String): File {
        require(name.matches(Regex("image-[a-zA-Z0-9-]+\\.asset")))
        return File(File(c.filesDir, "shelf-background"), name)
    }
    private fun sync(folder: File) {
        val fd = Os.open(folder.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
    private fun discard(file: File) { check(!file.exists() || file.delete()) }

    suspend fun apply(c: Context, db: ShelfDatabase, folder: File, data: BackupData, preview: BackupPreview,
        checkpoint: (String) -> Unit = {}) {
        val file = journal(c)
        check(!file.exists())
        val id = UUID.randomUUID().toString()
        val preferences = PreferenceJournal(c)
        val name = data.settings.image?.let { "image-$id.asset" }
        val target = data.settings.copy(rules = data.settings.rules + preview.previous.rules)
        val record = obj("id" to id, "old" to preferences.snapshot(), "new" to preferences.target(target, name),
            "oldImage" to preview.previous.image, "newImage" to name, "digest" to target.image)
        val bytes = record.toString().toByteArray()
        val reserve = File(file.parentFile, "restore.reserve")
        val temp = File(file.parentFile, "restore.tmp")
        val needed = bytes.size * 3L + File(folder, "background").length() +
            File(folder, "data.json").length() * 3 + 4L * MIB
        if (c.noBackupFilesDir.usableSpace < needed)
            throw com.zkryn.reader.UserMessage(com.zkryn.reader.R.string.backup_no_space)
        check(directory(c).mkdir())
        try {
            sync(c.noBackupFilesDir)
            reserve.outputStream().use { out ->
                val buffer = ByteArray(65536)
                repeat((bytes.size / buffer.size) + 16) { out.write(buffer) }
                out.fd.sync()
            }
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            require(temp.length() <= 24L * MIB)
            jsonObject(temp)
            Os.rename(temp.path, file.path)
            sync(file.parentFile!!)
            checkpoint("journal")
            if (name != null) {
                val asset = image(c, name)
                val dir = asset.parentFile!!
                check(dir.isDirectory || dir.mkdir())
                sync(c.filesDir)
                asset.outputStream().use { out ->
                    val actual = File(folder, "background").inputStream().use { it.transfer(32L * MIB, out) }
                    require(actual.sha == target.image)
                    out.fd.sync()
                }
                sync(dir)
                checkpoint("image")
            }
            // SQLite 持有写事务，涵盖其他 Room 实例；偏好写入已由外层设置锁隔离。
            db.runInTransaction {
                check(db.snapshot() == preview.snapshot)
                db.merge(data, preview.snapshot, preview.plan)
                for (b in preview.verified) if (b.digest != null && b.byteSize != null)
                    check(db.backup().fingerprint(b.uri, b.sourceUri, b.digest, b.byteSize) == 1)
                db.backup().clearCommits()
                db.backup().commit(RestoreCommit(id))
                runBlocking { preferences.apply(record.getJSONArray("new")) { checkpoint("preferences-$it") } }
                checkpoint("before-commit")
            }
            checkpoint("after-commit")
        } finally {
            finish(c, db)
        }
    }

    private suspend fun finish(c: Context, db: ShelfDatabase) {
        val file = journal(c)
        discard(File(file.parentFile, "restore.reserve"))
        discard(File(file.parentFile, "restore.tmp"))
        if (!file.exists()) {
            discard(directory(c))
            sync(c.noBackupFilesDir)
            return
        }
        // 私有日志可能含两套完整规则；按协议预算单独限制，不复用 64 KiB manifest 上限。
        require(file.length() <= 24L * MIB)
        val record = jsonObject(file)
        val committed = db.backup().committed(uuid(record.str("id")))
        val current = record.nullStr(if (committed) "newImage" else "oldImage")
        val obsolete = record.nullStr(if (committed) "oldImage" else "newImage")
        if (current != null && committed) {
            check(image(c, current).inputStream().use { it.transfer(32L * MIB) }.sha == record.str("digest"))
        }
        PreferenceJournal(c).apply(record.getJSONArray(if (committed) "new" else "old"))
        if (obsolete != null && obsolete != current) {
            val old = image(c, obsolete)
            discard(old)
            if (old.parentFile!!.exists()) sync(old.parentFile!!)
        }
        discard(file)
        sync(file.parentFile!!)
        discard(directory(c))
        sync(c.noBackupFilesDir)
    }

    suspend fun recover(c: Context, openDatabase: () -> ShelfDatabase = { ShelfDatabase.open(c) }) = withContext(Dispatchers.IO + NonCancellable) {
        backupOperations.withLock {
            snapshotLock {
                if (pending(c)) {
                    val db = openDatabase()
                    try {
                        finish(c, db)
                        File(c.cacheDir, "backup-work").deleteRecursively()
                    } finally { db.close() }
                }
            }
        }
    }
}

