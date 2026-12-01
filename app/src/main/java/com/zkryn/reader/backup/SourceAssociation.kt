/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.*
import com.zkryn.reader.ui.bookshelf.DirectoryLocation
import com.zkryn.reader.ui.bookshelf.queryBookDirectory
import java.io.IOException

internal data class AssociationResult(val linked: Int, val remaining: Int, val ambiguous: Int, val unreadable: Int)

internal suspend fun Context.associateSources(tree: Uri, pendingOnly: Boolean = false, checkpoint: () -> Unit): AssociationResult {
    require(isBookTree(tree))
    val repository = ShelfRepository(this)
    try {
        val entries = repository.list()
        val missing = entries.filter { it.canRelink && (!pendingOnly || it.awaitingSource) }
        val wanted = missing.map { it.book }.filter { it.digest != null && it.byteSize != null }
            .groupBy { Triple(it.format, it.byteSize, it.digest) }
        if (wanted.isEmpty()) return AssociationResult(0, missing.size, 0, 0)
        val occupied = entries.mapNotNull { it.book.fileUri?.let(::safDocumentUri)?.let(::safBookId) }.toHashSet()
        val formats = wanted.keys.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        val folders = ArrayDeque<DirectoryLocation>().apply { add(DirectoryLocation(tree)) }
        val visited = HashSet<String>()
        val files = HashSet<String>()
        val matches = mutableMapOf<Triple<String, Long?, String?>, MutableList<Uri>>()
        var visits = 0
        var unreadable = 0
        fun budget() {
            checkpoint()
            if (++visits > 40_000) throw UserMessage(R.string.backup_scan_limit)
        }
        var remainingBytes = 4L * 1024 * MIB
        while (folders.isNotEmpty()) {
            val folder = folders.removeFirst()
            if (!visited.add(folder.documentId)) continue
            if (folder.path.size > 32) throw UserMessage(R.string.backup_scan_limit)
            for (entry in queryBookDirectory(folder, ::budget).entries) {
                checkpoint()
                if (entry.folder) {
                    if (entry.id !in visited) folders.add(folder.copy(path = folder.path + entry.id))
                    continue
                }
                if (!files.add(entry.id)) continue
                val format = entry.name.substringAfterLast('.').uppercase(java.util.Locale.ROOT)
                val sizes = formats[format] ?: continue
                val size = try {
                    contentResolver.query(entry.uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
                } catch (_: IllegalArgumentException) { null }
                if (size != null && size >= 0 && size !in sizes) continue
                val hash = try {
                    bookFingerprint(entry.uri, checkpoint, budget = { count ->
                        remainingBytes -= count
                        if (remainingBytes < 0) throw ScanLimit()
                    })
                } catch (_: ScanLimit) { throw UserMessage(R.string.backup_scan_limit) }
                catch (_: IOException) { unreadable++; continue }
                catch (_: SecurityException) { unreadable++; continue }
                val key = Triple<String, Long?, String?>(format, hash.size, hash.sha)
                if (key in wanted) matches.getOrPut(key) { mutableListOf() }.add(entry.uri)
            }
        }
        var linked = 0
        var ambiguous = 0
        for ((key, candidates) in matches) {
            checkpoint()
            val books = wanted.getValue(key)
            val candidate = candidates.singleOrNull()
            if (candidate == null || books.size != 1 || safBookId(candidate) in occupied) {
                ambiguous += books.size
                continue
            }
            try {
                repository.relink(books.single().uri, candidate, allowWrite = false, checkpoint = checkpoint)
                linked++
            } catch (_: IOException) { unreadable++ }
            catch (_: SecurityException) { unreadable++ }
        }
        return AssociationResult(linked, missing.size - linked, ambiguous, unreadable)
    } finally { repository.close() }
}

private class ScanLimit : IOException()
