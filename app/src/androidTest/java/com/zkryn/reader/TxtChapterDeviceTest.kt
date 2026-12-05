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
import com.zkryn.reader.reader.ChapterRecognizer
import com.zkryn.reader.reader.TxtDocument
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

class TxtChapterDeviceTest {
    @Test fun roundCounterInOriginalMysteriousRevivalStaysInsideChapter() {
        val sample = "/sdcard/Download/神秘复苏.txt"
        val inst = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("chapterSample") == sample)
        val file = File.createTempFile("round-counter-", ".txt", inst.targetContext.cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("cat $sample")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val original = file.readText(Charset.forName("GB18030")).replace("\r\n", "\n").replace('\r', '\n')
            val prose = "第三回合又将会开始。"
            val offset = original.indexOf(prose).toLong()
            assertTrue(offset >= 0)
            assertTrue(Regex(TxtDocument.DEFAULT_RULE).matches(prose))
            IndexedText(file.inputStream(), "自动", "").use { book ->
                book.scanUntil(Long.MAX_VALUE)
                assertEquals("第0110章 离开的方法", book.chapters.last { it.offset <= offset }.title)
                assertEquals("第0111章 厉鬼回棺", book.chapters.first { it.offset > offset }.title)
                assertEquals(prose, book.page(offset, limit = prose.length).text)
            }
        } finally {
            file.delete()
        }
    }

    @Test fun againstOriginalImmortalCultivationNovel() {
        val sample = "/sdcard/Download/凡人修仙传.txt"
        assumeTrue(InstrumentationRegistry.getArguments().getString("chapterSample") == sample)
        val inst = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("prefixed-chapters-", ".txt", inst.targetContext.cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("cat $sample")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val original = file.readText(Charset.forName("GB18030")).replace("\r\n", "\n").replace('\r', '\n')
            val supplied = "^.{0,30}第[零〇一二三四五六七八九十百千万两0-9]+章.*$"
            val reference = Regex(supplied)
            val expected = original.lineSequence().map(String::trim).filter(reference::matches).toList()
            assertEquals(2451, expected.size)
            val samples = expected.distinctBy { it.substringBefore('第') }.take(4)
            val inferred = checkNotNull(ChapterRecognizer.infer(samples))
            for (rule in listOf("", supplied, inferred)) {
                IndexedText(file.inputStream(), "自动", rule).use { book ->
                    val started = android.os.SystemClock.elapsedRealtime()
                    book.scanUntil(Long.MAX_VALUE)
                    val matched = book.chapters.filter { reference.matches(it.title) }
                    assertEquals("规则 $rule 的章节数", expected.size, matched.size)
                    for ((index, chapter) in matched.withIndex()) {
                        assertEquals("目录第 $index 项", expected[index], chapter.title)
                        assertEquals(chapter.title, original.substring(chapter.offset.toInt(),
                            chapter.offset.toInt() + chapter.headingLength).trim())
                        assertFalse(chapter.isVolume)
                    }
                    Log.i("TxtChapterRegression", "目录=${book.chapters.size} 匹配=${matched.size} 耗时=${android.os.SystemClock.elapsedRealtime() - started}ms")
                }
            }
        } finally {
            file.delete()
        }
    }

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
