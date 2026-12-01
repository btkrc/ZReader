/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.reader.IndexedText
import com.zkryn.reader.reader.TxtDocument
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

class TxtChapterDeviceTest {
    @Test fun realNovelKeepsChapterBoundariesAndCompleteText() {
        val sample = InstrumentationRegistry.getArguments().getString("chapterSample")
        assumeTrue(sample == "/sdcard/Download/我欲封天.txt")
        val inst = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("chapter-regression-", ".txt", inst.targetContext.cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("cat $sample")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val original = file.readText(Charset.forName("GB18030")).removePrefix("\uFEFF")
                .replace("\r\n", "\n").replace('\r', '\n')
            val oldPattern = Regex(TxtDocument.DEFAULT_RULE)
            val oldTitles = original.lineSequence().filter { it.length <= 160 }.map(String::trim)
                .filter(oldPattern::matches).toList()
            assertTrue(oldTitles.any { it.startsWith("第一卷结束了") })
            IndexedText(file.inputStream(), "自动", "").use { book ->
                book.scanUntil(Long.MAX_VALUE)
                val titles = book.chapters.map { it.title }
                assertTrue("识别目录有 ${titles.size} 条", titles.size > 2400)
                assertTrue(book.chapters.zipWithNext().all { (first, next) -> first.offset < next.offset })
                assertFalse(titles.any { it.startsWith("第一卷结束了") })
                for (title in listOf("第二卷 初入南域 第132章 完美道台！", "第二卷 初入南域 终章", "第四卷！")) {
                    assertTrue(title, title in titles)
                }
                val prose = original.indexOf("第一卷结束了").toLong()
                assertTrue(prose >= 0)
                assertTrue(book.chapters.last { it.offset < prose }.title.startsWith("第九十五章"))
                assertTrue(book.chapters.first { it.offset > prose }.title.startsWith("第九十六章"))
                for (chapter in book.chapters) {
                    assertEquals(chapter.title, original.substring(chapter.offset.toInt(),
                        chapter.offset.toInt() + chapter.headingLength).trim())
                }
                assertEquals(original.length.toLong(), book.length)
                var offset = 0L
                while (offset < book.length) {
                    val page = book.page(offset, limit = 32_768)
                    assertEquals(offset, page.start)
                    assertTrue(page.end > offset)
                    assertTrue("正文位置 $offset", original.regionMatches(offset.toInt(), page.text, 0, page.text.length))
                    offset = page.end
                }
                val recognized = titles.toHashSet()
                val excluded = oldTitles.filterNot(recognized::contains).distinct()
                Log.i("TxtChapterRegression", "字节=${file.length()} 字符=${book.length} 旧候选=${oldTitles.size} 目录=${titles.size} 排除=${excluded.size}")
                for (title in excluded.take(30)) Log.i("TxtChapterRegression", "排除候选 ${title.take(32)}")
            }
        } finally {
            file.delete()
        }
    }
}
