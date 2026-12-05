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

class ChapterRecognizerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun automaticFiltersProseAndKeepsVolumeAndChapterHeadings() {
        val main = "正文。".repeat(100)
        val titles = listOf("第一卷：长夜", "第九十五章 山谷", "第九十六章 入山！",
            "第二卷风雪", "第二卷 初入南域 第132章 完美道台！", "第三部分：远行")
        val falseVolume = "第一卷结束了，接下来将展开第二卷！" + "这是一段普通正文。".repeat(10)
        val attachedProse = "第二卷江风扬起了衣袖"
        val source = "${titles[0]}\n$main\n${titles[1]}\n\n$falseVolume\n\n" +
            "${titles[2]}\n$main\n第一卷结束了\n第三部分，则是青木蛇。\n$attachedProse\n$main\n" +
            "${titles[3]}\n\n${titles[4]}\n$main\n\n${titles[5]}\n$main"
        val file = temp.newFile().apply { writeText(source) }
        val index = temp.newFile()
        IndexedText(file.inputStream(), "UTF-8", "", index).use { doc ->
            doc.scanUntil(Long.MAX_VALUE)
            assertEquals(titles, doc.chapters.map { it.title })
            assertEquals(listOf(titles[0], titles[3]), doc.chapters.filter { it.isVolume }.map { it.title })
            assertEquals(source, doc.page(0, limit = source.length).text)
            doc.persist()
        }
        IndexedText(file.inputStream(), "UTF-8", "", index).use { doc ->
            assertTrue(doc.restore())
            assertEquals(listOf(titles[0], titles[3]), doc.chapters.filter { it.isVolume }.map { it.title })
        }
        java.io.RandomAccessFile(index, "rw").use { it.writeInt(7) }
        IndexedText(file.inputStream(), "UTF-8", "", index).use { doc ->
            assertFalse(doc.restore())
            doc.scanUntil(Long.MAX_VALUE)
            assertEquals(titles, doc.chapters.map { it.title })
        }
    }

    @Test fun automaticRulesKeepMixedUnitsWithoutSplittingRoundCounter() {
        val titles = listOf("第一卷 新篇", "第 1 章 出发", "风起海外 第 2 章 海路",
            "第 3 节 夜色", "第 4 回 合力", "第 5 回归来")
        val prose = "第三回合即将揭晓。"
        val source = titles.joinToString("\n") { "$it\n$prose\n" + "普通正文。".repeat(30) }
        TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", "").use { doc ->
            assertEquals(titles, doc.chapters.map { it.title })
            assertTrue(doc.chapters.first().isVolume)
            doc.chapters.forEach { assertEquals(source.indexOf(it.title).toLong(), it.offset) }
        }
        TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", "^第三回合.*$").use { doc ->
            assertTrue(doc.chapters.any { it.title == prose })
        }
    }

    @Test fun mixedChapterSamplesGenerateOneSafeRuleAcrossPrefixes() {
        val chapters = listOf("初入修仙界 第一章 山边小村", "第二章 青牛镇",
            "魔道入侵 第三章 选择", "一方风云 第四章 故人")
        val titles = listOf("第一卷 初入修仙界") + chapters.take(2) +
            listOf("第二卷 魔道入侵") + chapters.drop(2)
        val text = titles.joinToString("\n") { "$it\n" + "他们读到了 第三章 的结尾。\n".repeat(20) }
        val inferred = checkNotNull(ChapterRecognizer.infer(chapters))
        assertNotNull(ChapterRule.compile(inferred))
        for (rule in listOf("", inferred)) {
            val source = if (rule.isEmpty()) text else text.replace("他们读到了 第三章 的结尾。", "普通正文。")
            TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", rule).use { doc ->
                assertEquals(titles, doc.chapters.map { it.title })
                assertEquals(listOf(titles[0], titles[3]), doc.chapters.filter { it.isVolume }.map { it.title })
                for (chapter in doc.chapters) assertEquals(source.indexOf(chapter.title).toLong(), chapter.offset)
            }
        }
    }

    @Test fun customRulesStillMatchCompleteLinesWithoutAutomaticFilters() {
        val paragraph = "第一卷结束了，" + "自定义规则直接匹配完整行。".repeat(25) + "自定义标记"
        val source = "$paragraph\n后续正文"
        val rule = "^第一卷结束了.*自定义标记$"
        for ((explicit, global) in listOf(rule to emptyList(), "" to listOf(rule))) {
            TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", explicit, global).use { doc ->
                assertEquals(paragraph.length, doc.chapters.single().headingLength)
                assertEquals(source, doc.page(0, limit = source.length).text)
            }
        }
        val file = temp.newFile().apply { writeText(source) }
        val index = temp.newFile()
        IndexedText(file.inputStream(), "UTF-8", rule, index).use { doc ->
            doc.scanUntil(Long.MAX_VALUE)
            assertEquals(paragraph.length, doc.chapters.single().headingLength)
            doc.persist()
        }
        IndexedText(file.inputStream(), "UTF-8", rule, index).use { doc ->
            assertTrue(doc.restore())
            assertEquals(paragraph.length, doc.chapters.single().headingLength)
        }
    }

    @Test fun oversizedLineIsNeverMatchedAsAHeadingPrefixOrRemovedFromTheBody() {
        val oversized = "章节 " + "甲".repeat(140_000)
        val title = "章节 2"
        val source = "$oversized\n$title\n最后一段。"
        val rule = "^章节 .+$"
        val file = temp.newFile().apply { writeText(source) }
        val index = temp.newFile()
        val verify: (ReadableText) -> Unit = { doc ->
            assertEquals(listOf(title), doc.chapters.map { it.title })
            assertEquals(oversized.length + 1L, doc.chapters.single().offset)
            assertEquals(source, doc.page(0, limit = source.length).text)
        }
        TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", rule).use(verify)
        IndexedText(file.inputStream(), "UTF-8", rule, index).use {
            it.scanUntil(20)
            it.scanUntil(Long.MAX_VALUE)
            verify(it)
            it.persist()
        }
        java.io.RandomAccessFile(index, "rw").use { it.writeInt(5) }
        IndexedText(file.inputStream(), "UTF-8", rule, index).use { assertFalse(it.restore()) }
    }

    @Test(timeout = 3000) fun pathologicalBacktrackingAndExpansionAreBounded() {
        val nearMiss = "a".repeat(3000) + "!"
        val hostile = checkNotNull(ChapterRule.compile("^(a+)+b$"))
        repeat(16) { assertFalse(hostile.matches(nearMiss)) }
        assertTrue(hostile.matches("aaaaab"))
        assertNull(ChapterRule.compile("((a{1000}){1000}){1000}"))
        assertNull(ChapterRule.compile("""^(\w+)\1$"""))
        val scanner = ChapterRecognizer("^(a+)+b$", emptyList())
        scanner.line(nearMiss, 0)
        scanner.line("aaaaab", nearMiss.length + 1L)
        assertEquals(listOf("aaaaab"), scanner.result(nearMiss.length + 7L, true).map { it.title })
    }

    @Test fun infersNumberedFamilyAndPreservesExactOffsets() {
        val titles = listOf("幕间 01｜落日", "幕间 02｜月色", "幕间 03｜黎明")
        val source = titles.joinToString("\n\n") { "  $it\n" + "正文。".repeat(130) }
        val inferred = checkNotNull(ChapterRecognizer.infer(titles))
        assertTrue(titles.all(Regex(inferred)::matches))
        for (rule in listOf("", inferred)) {
            TxtDocument.build(source.byteInputStream(), temp.root, "UTF-8", rule).use { doc ->
                assertEquals(titles, doc.chapters.map { it.title })
                val second = doc.chapters[1]
                assertEquals(source.indexOf("  " + titles[1]).toLong(), second.offset)
                val ranges = headingRanges(doc.chapters, second.offset + 1, 20)
                assertEquals(listOf(0 until second.headingLength - 1), ranges)
            }
        }
    }

    @Test fun selectsGlobalRuleAndRestoresPersistedHeadings() {
        val file = temp.newFile()
        val index = temp.newFile()
        val titles = listOf("开场·河流", "场景·山间", "终场·天光")
        val source = titles.joinToString("\n\n") { "$it\n" + "没有编号的正文。".repeat(80) }
        file.writeText(source)
        val rule = "^(开场|场景|终场)·.+$"
        IndexedText(file.inputStream(), "UTF-8", "", index, listOf(rule)).use { doc ->
            doc.scanUntil(Long.MAX_VALUE)
            assertEquals(titles, doc.chapters.map { it.title })
            doc.persist()
        }
        IndexedText(file.inputStream(), "UTF-8", "", index, listOf(rule)).use { doc ->
            assertTrue(doc.restore())
            val second = doc.chapters[1]
            assertEquals(titles[1].length, second.headingLength)
            assertEquals(titles[1], doc.page(second.offset).text.substringBefore('\n'))
        }
    }

    @Test fun unnumberedTextProducesSyntheticSectionsWithoutInsertedText() {
        val body = "𠀀春风。".repeat(8000)
        TxtDocument.build(body.byteInputStream(), temp.root, "UTF-8", "").use { doc ->
            assertTrue(doc.chapters.size > 1)
            assertTrue(doc.chapters.all { it.headingLength == 0 })
            val contents = doc.chapters.mapIndexed { i, chapter ->
                val next = doc.chapters.getOrNull(i + 1)?.offset ?: doc.length
                doc.chapterPage(chapter.offset, limit = (next - chapter.offset).toInt()).text
            }
            assertEquals(body, contents.joinToString(""))
        }
    }
}
