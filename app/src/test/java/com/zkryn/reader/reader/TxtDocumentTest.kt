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

class TxtDocumentTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun encodingsChaptersAndRandomAccess() {
        for (name in TxtDocument.encodings.drop(1)) {
            val extra = if (name == "GB18030") "𠀀" else ""
            val source = "第一章 起点\r\n" + "春风".repeat(20000) + extra + "\r第二章 归来\n终"
            val bytes = source.toByteArray(Charset.forName(name))
            TxtDocument.build(bytes.inputStream(), temp.root, "自动", "").use { doc ->
                assertEquals(name, doc.encoding)
            }
            TxtDocument.build(bytes.inputStream(), temp.root, name, "").use { doc ->
                val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
                assertEquals(2, doc.chapters.size)
                val second = doc.chapters.last()
                assertEquals(normalized.indexOf("第二章").toLong(), second.offset)
                assertEquals("第二章 归来\n终", doc.page(second.offset).text)
                val content = StringBuilder()
                var offset = 0L
                while (offset < doc.length) {
                    val page = doc.page(offset)
                    content.append(page.text)
                    offset = page.end
                }
                assertEquals(normalized, content.toString())
            }
        }
    }

    @Test fun largeUnbrokenLineAndTailSeek() {
        val file = temp.newFile()
        val block = ByteArray(65536) { 65 }
        file.outputStream().buffered().use { out ->
            repeat(256) { out.write(block) }
            out.write("\n第二章 结尾\n终".toByteArray())
        }
        file.inputStream().use { stream ->
            TxtDocument.build(stream, temp.root, "自动", "").use { doc ->
                assertTrue(doc.chapters.size > 1)
                assertTrue(doc.chapters.all { it.headingLength == 0 })
                val ending = 16L * 1024 * 1024 + 1
                assertEquals("第二章 结尾\n终", doc.page(ending).text)
            }
        }
    }

    @Test fun supplementaryCharactersAndCustomHeadings() {
        val text = "甲".repeat(359) + "𠀀\n回目一\n正文"
        val bytes = text.toByteArray(Charset.forName("GB18030"))
        TxtDocument.build(bytes.inputStream(), temp.root, "自动", "^回目.*").use { doc ->
            assertEquals("GB18030", doc.encoding)
            val first = doc.page(0)
            assertEquals(359L, first.end)
            assertEquals(text, first.text + doc.page(first.end).text)
            assertEquals(first, doc.page(first.end, true))
            assertEquals("回目一", doc.chapters.single().title)
        }
    }
}
