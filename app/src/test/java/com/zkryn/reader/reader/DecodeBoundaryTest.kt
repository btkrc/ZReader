/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import java.nio.charset.Charset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DecodeBoundaryTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun indexedReadMatchesCompleteDecodeAcrossEverySplit() {
        val fixtures = mapOf(
            "GB18030" to listOf("似", "𠀀"),
            "GBK" to listOf("似"),
            "UTF-8" to listOf("é", "似", "𠀀"),
            "UTF-16LE" to listOf("𠀀"),
            "UTF-16BE" to listOf("𠀀")
        )
        for ((encoding, characters) in fixtures) {
            val charset = Charset.forName(encoding)
            for (character in characters) {
                val width = character.toByteArray(charset).size
                val unit = "A".toByteArray(charset).size
                for (cut in unit until width step unit) {
                    val prefix = "A".repeat((65536 - cut) / unit)
                    val raw = (prefix + character + "前文\r\n" + "似𠀀后文\r结尾".repeat(8000))
                        .let { if (encoding == "GBK") it.replace("𠀀", "春") else it }
                        .toByteArray(charset)
                    val expected = String(raw, charset).replace("\r\n", "\n").replace('\r', '\n')
                    val source = directory.newFile().apply { writeBytes(raw) }
                    val index = directory.newFile()
                    val label = "$encoding $character / $cut"
                    IndexedText(source.inputStream(), encoding, "", index).use { document ->
                        document.scanUntil(Long.MAX_VALUE)
                        val text = buildString {
                            var offset = 0L
                            while (offset < document.length) {
                                val page = document.page(offset, limit = 511)
                                assertTrue(page.end > offset)
                                append(page.text)
                                offset = page.end
                            }
                        }
                        assertEquals(label, expected, text)
                        assertFalse(label, text.contains('\uFFFD'))
                        document.persist()
                    }
                    IndexedText(source.inputStream(), encoding, "", index).use { document ->
                        assertTrue(label, document.restore())
                        val positions = listOf(expected.length - 30, prefix.length + character.length, 12, prefix.length - 7)
                        for (position in positions) {
                            val window = document.page(position.toLong(), limit = 20)
                            assertEquals(label, expected.substring(window.start.toInt(), window.end.toInt()), window.text)
                            val safeStart = if (expected[position].isLowSurrogate()) position - 1 else position
                            assertEquals(label, safeStart.toLong(), window.start)
                        }
                    }
                }
            }
        }
    }
}
