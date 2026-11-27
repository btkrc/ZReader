package com.zkryn.reader.reader

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChapterRecognizerTest {
    @get:Rule val temp = TemporaryFolder()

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
