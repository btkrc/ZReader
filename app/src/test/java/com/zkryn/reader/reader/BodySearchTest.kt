/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BodySearchTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun findsAllMatchesAcrossWindowsAndPreservesExactOffsets() {
        val prefix = "甲".repeat(16_383)
        val text = prefix + "河流\n" + "河流 ".repeat(105)
        TxtDocument.build(text.byteInputStream(), folder.root, "UTF-8", "").use { document ->
            val matches = document.search("河流")
            assertEquals(106, matches.size)
            assertEquals(prefix.length.toLong(), matches[0])
            assertEquals(matches[99] + 3, matches[100])
            assertEquals(100, matches.lowerBound(matches[100]))
            val excerpt = document.excerpt(matches[0], 2)
            assertEquals("河流", excerpt.text.substring(excerpt.start, excerpt.end))
        }
    }

    @Test
    fun handlesOverlappingMatchesAndCancellation() {
        val text = "哈".repeat(20_000)
        TxtDocument.build(text.byteInputStream(), folder.root, "UTF-8", "").use { document ->
            val matches = document.search("哈哈")
            assertEquals(19_999, matches.size)
            assertEquals(16_383L, matches[16_383])
            assertEquals(19_998L, matches[matches.size - 1])
            var steps = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                document.search("哈哈") {
                    if (++steps == 3) throw java.util.concurrent.CancellationException()
                }
            }
        }
    }
}
