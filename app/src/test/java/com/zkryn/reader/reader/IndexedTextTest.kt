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
import java.nio.charset.Charset

class IndexedTextTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun earlyPageAndRestartAcrossEncodingBoundaries() {
        for (name in TxtDocument.encodings.drop(1)) {
            val ending = if (name == "GBK") "终" else "𠀀"
            val raw = "第一章 春\r\n" + "甲".repeat(89000) + ending + "\r\n第二章 秋\r正文"
            val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
            val source = dir.newFile()
            source.writeBytes(raw.toByteArray(Charset.forName(name)))
            val cache = dir.newFile()
            IndexedText(source.inputStream(), name, "", cache).use { doc ->
                assertFalse(doc.restore())
                doc.scanUntil(720)
                assertFalse(doc.complete)
                assertEquals(normalized.take(360), doc.page(0).text)
                doc.scanUntil(Long.MAX_VALUE)
                assertEquals(listOf("第一章 春", "第二章 秋"), doc.chapters.map { it.title })
                assertEquals(normalized.length.toLong(), doc.length)
                var at = 0L
                while (at < doc.length) {
                    val p = doc.page(at)
                    assertEquals(normalized.substring(at.toInt(), p.end.toInt()), p.text)
                    assertFalse(p.text.last().isHighSurrogate())
                    at = p.end
                }
                doc.persist()
            }
            IndexedText(source.inputStream(), name, "", cache).use { doc ->
                assertTrue(doc.restore())
                assertTrue(doc.complete)
                assertEquals("第二章 秋\n正文", doc.page(doc.chapters.last().offset).text)
            }
        }
    }

    @Test fun lineBreakSplitAtPhysicalBlockBoundary() {
        val file = dir.newFile()
        file.writeText("a".repeat(65535) + "\r\n第一章\n文")
        IndexedText(file.inputStream(), "自动", "").use { doc ->
            doc.scanUntil(Long.MAX_VALUE)
            assertEquals(65536L, doc.chapters.single().offset)
            assertEquals("a\n第一章\n文", doc.page(65534).text)
        }
    }
}
