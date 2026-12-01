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
import com.zkryn.reader.reader.ChapterRule
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

class IndexedDecodingDeviceTest {
    @Test(timeout = 5000)
    fun chapterRulesHaveBoundedMatchingOnAndroid() {
        val rule = checkNotNull(ChapterRule.compile("^(a+)+b{1,2}$"))
        org.junit.Assert.assertFalse(rule.matches("a".repeat(4096)))
        org.junit.Assert.assertTrue(rule.matches("aaabb"))
        org.junit.Assert.assertNull(ChapterRule.compile("((a{1000}){1000}){1000}"))
        org.junit.Assert.assertNull(ChapterRule.compile("""^(\w+)\1$"""))
    }

    @Test
    fun gb18030NovelMatchesFullDecode() {
        val input = InstrumentationRegistry.getArguments().getString("sample") ?: return Assume.assumeTrue(false)
        require(input.matches(Regex("""/sdcard/Download/[\p{L}\p{N}_.-]+\.txt""")))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("decode-check-", ".txt", instrumentation.targetContext.cacheDir)
        val cache = File(file.parentFile, file.name + ".idx")
        try {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $input")).use { source ->
                file.outputStream().use { source.copyTo(it) }
            }
            val raw = file.readBytes()
            val charset = Charset.forName("GB18030")
            val decoded = String(raw, charset)
            val expected = decoded.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            val sentence = "一切似乎就这样僵住了。"
            val chapter = decoded.indexOf("第0046章 鬼的身份")
            check(chapter >= 0)
            val offset = decoded.indexOf(sentence, chapter)
            check(offset >= 0)
            val byteOffset = decoded.substring(0, offset).toByteArray(charset).size
            val normalizedOffset = decoded.substring(0, offset).removePrefix("\uFEFF")
                .replace("\r\n", "\n").replace('\r', '\n').length
            val bytes = raw.copyOfRange(byteOffset, byteOffset + sentence.toByteArray(charset).size)
            Log.i("TxtDecodeCheck", "byte=$byteOffset normalized=$normalizedOffset hex=" +
                bytes.joinToString(" ") { "%02X".format(it.toInt() and 255) })
            IndexedText(file.inputStream(), "GB18030", "", cache).use { document ->
                document.scanUntil(Long.MAX_VALUE)
                val actual = StringBuilder(expected.length)
                var position = 0L
                while (position < document.length) {
                    val window = document.page(position, limit = 32768)
                    check(window.end > position)
                    actual.append(window.text)
                    position = window.end
                }
                val near = document.page(normalizedOffset.toLong(), limit = sentence.length).text
                val first = (0 until minOf(expected.length, actual.length)).firstOrNull { expected[it] != actual[it] }
                Log.i("TxtDecodeCheck", "full=$sentence indexed=$near mismatched=$first expected=${expected.length} actual=${actual.length} replacements=${actual.count { it == '\uFFFD' }}")
                assertEquals(sentence, near)
                assertEquals(expected, actual.toString())
                document.persist()
            }
            IndexedText(file.inputStream(), "GB18030", "", cache).use { document ->
                check(document.restore())
                assertEquals(sentence, document.page(normalizedOffset.toLong(), limit = sentence.length).text)
            }
        } finally {
            cache.delete()
            file.delete()
        }
    }
}
