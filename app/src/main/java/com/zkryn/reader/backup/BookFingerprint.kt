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
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.IOException

internal class SourceChanged : IOException("读取期间书源已变化")

internal fun Context.bookFingerprint(uri: Uri, checkpoint: () -> Unit = {}, budget: (Int) -> Unit = {}): Payload {
    fun metadata(): Pair<Long?, Long?>? = contentResolver.query(uri,
        arrayOf(OpenableColumns.SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        fun number(key: String) = c.getColumnIndex(key).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
        number(OpenableColumns.SIZE) to number(Document.COLUMN_LAST_MODIFIED)
    }
    fun availableMetadata() = try { metadata() } catch (_: IllegalArgumentException) { null }
    val before = availableMetadata()
    val hash = contentResolver.openInputStream(uri)?.use { it.transfer(Long.MAX_VALUE, checkpoint = checkpoint, onBytes = budget) }
        ?: throw IOException("书源不可读")
    if (availableMetadata() != before || before?.first?.let { it >= 0 && it != hash.size } == true)
        throw SourceChanged()
    return hash
}
