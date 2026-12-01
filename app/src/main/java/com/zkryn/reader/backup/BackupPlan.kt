/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.*
import java.io.File

internal data class ShelfSnapshot(val books: List<Book>, val ids: List<BookIdentity>,
    val marks: List<Bookmark>, val last: String?)
internal fun ShelfDatabase.snapshot(): ShelfSnapshot {
    val dao = backup()
    requireMergeCapacity(dao.bookCount() <= MAX_BACKUP_BOOKS && dao.markCount() <= MAX_BACKUP_BOOKMARKS &&
        dao.identityCount() <= MAX_BACKUP_IDENTITIES && dao.textBytes() <= 24L * MIB)
    return ShelfSnapshot(books().list(), dao.identities(), dao.bookmarks(), books().lastRead()?.uri)
}

private fun requireMergeCapacity(fits: Boolean) {
    if (!fits) throw UserMessage(R.string.backup_merge_capacity)
}

internal fun validateMergedCapacity(data: BackupData, local: ShelfSnapshot, plan: RestorePlan,
    settings: BackupSettings, unreadable: Set<String>, file: File, checkpoint: () -> Unit) {
    requireMergeCapacity("globalChapterRules" !in plan.conflicts)
    if (plan.conflicts.isNotEmpty()) return
    requireMergeCapacity(local.books.size + plan.newBooks.size <= MAX_BACKUP_BOOKS)

    val identities = local.ids.groupBy { it.bookUri }
    val known = local.ids.mapTo(HashSet()) { it.id }
    val incoming = data.books.associateBy { plan.targets.getValue(it.id) }
    val additions = data.books.filter { it.id in plan.newBooks }.map { it.book }
    val records = (local.books + additions).map { book ->
        checkpoint()
        val record = incoming[book.uri]
        val ids = identities[book.uri].orEmpty()
        val primary = ids.firstOrNull { it.canonical }?.id ?: checkNotNull(record).id
        val aliases = ids.filterNot { it.canonical }.map { it.id }.toMutableList()
        if (record != null) {
            for (id in listOf(record.id) + record.aliases) {
                if (known.add(id) && id != primary) aliases.add(id)
            }
        }
        requireMergeCapacity(known.size <= MAX_BACKUP_IDENTITIES)
        val merged = if (book.fileUri == null && book.digest == null && record?.book?.digest != null) {
            book.copy(digest = record.book.digest, byteSize = record.book.byteSize)
        } else book
        val state = when {
            merged.digest == null -> "unknown"
            merged.fileUri == null || merged.uri in unreadable -> "lastVerified"
            else -> "current"
        }
        PortableBook(primary, aliases, merged, state)
    }.associateBy { it.book.uri }

    val positions = HashSet<Pair<String, Long>>()
    val marks = ArrayList<PortableMark>(local.marks.size)
    fun addMark(key: String, at: Long, excerpt: String) {
        checkpoint()
        if (!positions.add(key to at)) return
        requireMergeCapacity(marks.size < MAX_BACKUP_BOOKMARKS)
        val record = records.getValue(key)
        marks.add(PortableMark(record.id, anchorKind(record.book.format), at, excerpt))
    }
    local.marks.forEach { addMark(it.bookUri, it.position, it.excerpt) }
    data.marks.forEach { addMark(plan.targets.getValue(it.id), it.at, it.excerpt) }
    val last = local.last ?: data.last?.let(plan.targets::getValue)
    val projected = BackupData(records.values.toList(), marks, last?.let { records.getValue(it).id },
        data.settings.copy(rules = settings.rules + data.settings.rules))
    try {
        // 用同一协议检查 JSON 实际字节数、每条记录和整个文档的解析预算。
        BackupProtocol.write(file, projected, checkpoint)
        BackupProtocol.checkDataCapacity(file, checkpoint)
    } catch (e: IllegalArgumentException) {
        throw UserMessage(R.string.backup_merge_capacity, e)
    } finally {
        file.delete()
    }
}

internal data class RestorePlan(val targets: Map<String, String>, val newBooks: Set<String>,
    val pending: Int, val ambiguous: Set<String>, val conflicts: Map<String, String>, val settingsChanged: Boolean)

internal fun planRestore(data: BackupData, local: ShelfSnapshot, settings: BackupSettings,
    unreadable: Set<String> = emptySet()): RestorePlan {
    val byKey = local.books.associateBy { it.uri }
    val byId = local.ids.associate { it.id to it.bookUri }
    fun fingerprint(b: Book) = b.digest?.let { Triple(b.format, it, b.byteSize) }
    val byDigest = local.books.filter { it.digest != null && it.uri !in unreadable }.groupBy(::fingerprint)
    val incomingCounts = data.books.groupingBy { fingerprint(it.book) }.eachCount()
    val targets = mutableMapOf<String, String>()
    val additions = mutableSetOf<String>()
    val claimed = HashSet<String>()
    val conflicts = mutableMapOf<String, String>()
    val ambiguous = mutableSetOf<String>()
    var pending = 0
    for (record in data.books) {
        val b = record.book
        val identities = (record.aliases + record.id).mapNotNull(byId::get).distinct()
        val digest = fingerprint(b)
        val matches = byDigest[digest].orEmpty()
        val localBook = when {
            identities.size > 1 -> { conflicts[record.id] = "aliasCollision"; continue }
            identities.size == 1 -> byKey.getValue(identities.single())
            digest != null && matches.size == 1 && incomingCounts[digest] == 1 -> matches.single()
            else -> null
        }
        if (localBook == null) {
            check(b.uri !in byKey)
            if (matches.isNotEmpty()) ambiguous.add(record.id)
            additions.add(record.id)
            targets[record.id] = b.uri
            pending++
        } else {
            val conflict = when {
                !claimed.add(localBook.uri) -> "aliasCollision"
                b.format != localBook.format -> "format"
                b.encoding != localBook.encoding -> "encoding"
                digest != null && localBook.digest != null && digest != fingerprint(localBook) -> "content"
                else -> null
            }
            if (conflict != null) conflicts[record.id] = conflict
            targets[record.id] = localBook.uri
            if (localBook.fileUri == null || localBook.uri in unreadable) pending++
        }
    }
    val rules = data.settings.rules + settings.rules
    if (rules.size > 32) conflicts["globalChapterRules"] = "ruleCapacity"
    return RestorePlan(targets, additions, pending, ambiguous, conflicts, settings != data.settings.copy(rules = rules))
}

internal fun ShelfDatabase.merge(data: BackupData, local: ShelfSnapshot, plan: RestorePlan) {
    require(plan.conflicts.isEmpty())
    val known = local.ids.mapTo(mutableSetOf()) { it.id }
    val localByKey = local.books.associateBy { it.uri }
    var order = local.books.minOfOrNull { it.shelfOrder } ?: 1L
    val additions = ArrayList<Book>(plan.newBooks.size)
    val identities = ArrayList<BookIdentity>()
    for (entry in data.books) {
        val key = plan.targets.getValue(entry.id)
        if (entry.id in plan.newBooks) {
            order = Math.decrementExact(order)
            additions.add(entry.book.copy(uri = key, shelfOrder = order))
            identities.add(BookIdentity(entry.id, key))
            known.add(entry.id)
        }
        val existing = localByKey[key]
        if (existing != null && existing.fileUri == null && existing.digest == null &&
            entry.book.digest != null && entry.book.byteSize != null) {
            check(backup().fingerprint(key, null, entry.book.digest, entry.book.byteSize) == 1)
        }
        for (id in listOf(entry.id) + entry.aliases) if (known.add(id)) {
            identities.add(BookIdentity(id, key, canonical = false))
        }
    }
    backup().insertBooks(additions)
    backup().insertIdentities(identities)
    backup().insertBookmarks(data.marks.map { Bookmark(plan.targets.getValue(it.id), it.at, it.excerpt) })
    if (local.last == null && data.last != null) books().storeLastRead(LastReadBook(plan.targets.getValue(data.last)))
}
