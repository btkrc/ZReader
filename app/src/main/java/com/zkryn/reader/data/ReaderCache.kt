/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.data

import android.content.Context
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.reader.ReadingTemporaryFiles
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ReaderCache(private val cacheDir: File) {
    private val root = File(cacheDir, "reader-books")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val maintenance = Mutex()
    private val active = mutableMapOf<String, Int>()
    private val pending = mutableSetOf<String>()
    private val guard = Any()
    private var startupCleanupScheduled = false

    fun acquire(bookUri: String): Lease {
        val key = key(bookUri)
        synchronized(guard) { active[key] = (active[key] ?: 0) + 1 }
        return Lease(key)
    }

    inner class Lease internal constructor(private val key: String) : Closeable {
        private val folder = File(root, key)
        private var closed = false
        private var read = false

        fun directory(): File {
            if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
                throw UserMessage(R.string.reader_cache_failed)
            }
            return folder
        }

        fun markRead() {
            synchronized(guard) {
                if (closed) return
                read = true
                touch(folder)
            }
        }

        override fun close() {
            val detached = synchronized(guard) {
                if (closed) return
                closed = true
                if (read) touch(folder)
                val count = checkNotNull(active[key]) - 1
                if (count > 0) {
                    active[key] = count
                    null
                } else {
                    active.remove(key)
                    if (pending.remove(key)) detach(folder) else null
                }
            }
            scope.launch {
                detached?.deleteRecursively()
                enforceLimit()
            }
        }
    }

    fun removeBook(bookUri: String) {
        val key = key(bookUri)
        val detached = synchronized(guard) {
            if (key in active) {
                pending.add(key)
                null
            } else detach(File(root, key))
        }
        detached?.deleteRecursively()
    }

    fun scheduleCheck(context: Context) {
        scope.launch { check(context) }
    }

    fun scheduleStartupCleanup() {
        synchronized(guard) {
            if (startupCleanupScheduled) return
            startupCleanupScheduled = true
        }
        scope.launch {
            maintenance.withLock {
                for (folder in directories() + listOf(cacheDir, File(cacheDir, "txt-reader"))) {
                    folder.listFiles()?.forEach { if (ReadingTemporaryFiles.obsolete(it)) it.delete() }
                }
            }
        }
    }

    internal suspend fun check(context: Context) = maintenance.withLock {
        val prefs = context.getSharedPreferences("reader-cache", Context.MODE_PRIVATE)
        val today = LocalDate.now().toEpochDay()
        if (prefs.getLong("last-expiry-day", Long.MIN_VALUE) != today &&
            prefs.edit().putLong("last-expiry-day", today).commit()) {
            val cutoff = System.currentTimeMillis() - EXPIRY_MS
            clearLegacyFiles()
            directories().forEach { folder ->
                evict(folder) { lastUsed(folder) < cutoff }
            }
        }
        trim()
    }

    fun scheduleLimit() { scope.launch { enforceLimit() } }

    internal suspend fun enforceLimit() = maintenance.withLock { trim() }

    suspend fun clearUnused(): Long = maintenance.withLock {
        clearLegacyFiles()
        directories().forEach { evict(it) }
        size()
    }

    fun size(): Long = directories().sumOf(::sizeOf) + trashDirectories().sumOf(::sizeOf) + legacyFiles().sumOf(File::length)

    private fun trim() {
        val entries = directories().map { Triple(it, lastUsed(it), sizeOf(it)) }.sortedBy { it.second }
        var bytes = entries.sumOf { it.third } + trashDirectories().sumOf(::sizeOf) + legacyFiles().sumOf(File::length)
        if (bytes <= MAX_BYTES) return
        bytes -= clearLegacyFiles()
        for ((folder, _, size) in entries) {
            if (bytes <= MAX_BYTES) break
            if (evict(folder)) bytes -= size
        }
    }

    private fun evict(folder: File, eligible: () -> Boolean = { true }): Boolean {
        // 锁内只摘除目录，实际递归删除在锁外，打开书籍只等待短暂的目录重命名。
        val detached = synchronized(guard) {
            if (folder.name in active || !eligible()) null else detach(folder)
        } ?: return false
        return detached.deleteRecursively()
    }

    private fun detach(folder: File): File? {
        if (!folder.isDirectory) return null
        val trash = File(root, "discard-${UUID.randomUUID()}")
        return trash.takeIf { folder.renameTo(it) }
    }

    private fun directories() = root.listFiles()?.filter { it.isDirectory && BOOK_KEY.matches(it.name) }.orEmpty()

    private fun trashDirectories() = root.listFiles()?.filter { it.isDirectory && DISCARD.matches(it.name) }.orEmpty()

    private fun sizeOf(folder: File) = folder.listFiles()?.filter { it.isFile }?.sumOf(File::length) ?: 0L

    private fun lastUsed(folder: File): Long = File(folder, ".last-read").lastModified().takeIf { it > 0 }
        ?: folder.lastModified()

    private fun touch(folder: File) {
        if (!folder.isDirectory) return
        try {
            val marker = File(folder, ".last-read")
            marker.createNewFile()
            marker.setLastModified(System.currentTimeMillis())
        } catch (_: java.io.IOException) {
            folder.setLastModified(System.currentTimeMillis())
        }
    }

    private fun legacyFiles(): List<File> = buildList {
        addAll(File(cacheDir, "txt-reader").listFiles()?.filter {
            it.isFile && (it.extension in setOf("idx", "part") || ReadingTemporaryFiles.obsolete(it))
        }.orEmpty())
        addAll(File(cacheDir, "epub-index").listFiles()?.filter {
            it.isFile && (it.extension in setOf("idx", "new", "bak"))
        }.orEmpty())
        addAll(cacheDir.listFiles()?.filter { it.extension == "zip" && ReadingTemporaryFiles.obsolete(it) }.orEmpty())
    }

    private fun clearLegacyFiles(): Long {
        val discarded = trashDirectories().sumOf { folder ->
            val bytes = sizeOf(folder)
            if (folder.deleteRecursively()) bytes else 0L
        }
        return discarded + legacyFiles().sumOf { file ->
            val bytes = file.length()
            if (file.delete()) bytes else 0L
        }
    }

    private fun key(uri: String) = MessageDigest.getInstance("SHA-256").digest(uri.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_BYTES = 256L * 1024 * 1024
        private const val EXPIRY_MS = 7L * 24 * 60 * 60 * 1000
        private val BOOK_KEY = Regex("[0-9a-f]{64}")
        private val DISCARD = Regex("discard-[0-9a-f-]{36}")
        private var instance: ReaderCache? = null

        @Synchronized fun from(context: Context): ReaderCache =
            instance ?: ReaderCache(context.cacheDir).also { instance = it }
    }
}
