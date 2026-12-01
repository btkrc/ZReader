/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import java.io.File
import java.util.UUID

internal object ReadingTemporaryFiles {
    private val processToken = UUID.randomUUID().toString()
    private val txtName = Regex("""reader-(?:([0-9a-f-]{36})-)?[0-9]+\.txtcache""")
    private val epubName = Regex("""epub-(?:([0-9a-f-]{36})-)?[0-9]+\.zip""")

    fun txt(directory: File): File = File.createTempFile("reader-$processToken-", ".txtcache", directory)
    fun epub(directory: File): File = File.createTempFile("epub-$processToken-", ".zip", directory)

    fun obsolete(file: File): Boolean {
        val match = (when (file.extension) {
            "txtcache" -> txtName
            "zip" -> epubName
            else -> return false
        }).matchEntire(file.name) ?: return false
        return match.groupValues[1] != processToken && file.isFile
    }
}
