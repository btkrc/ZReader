package com.zkryn.reader.reader

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BodySearchTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun findsMatchesAcrossWindowsAndContinuesAtExactOffset() {
        val prefix = "甲".repeat(16_383)
        val text = prefix + "河流\n" + "河流 ".repeat(105)
        TxtDocument.build(text.byteInputStream(), folder.root, "UTF-8", "").use { document ->
            val first = document.search("河流")
            assertEquals(100, first.matches.size)
            assertEquals(prefix.length.toLong(), first.matches.first().offset)
            val second = document.search("河流", checkNotNull(first.nextOffset))
            assertEquals(6, second.matches.size)
            assertEquals(first.matches.last().offset + 3, second.matches.first().offset)
            assertNull(second.nextOffset)
        }
    }
}
