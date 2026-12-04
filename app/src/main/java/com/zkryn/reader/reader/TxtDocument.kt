/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import java.io.*
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset

data class Chapter(val title: String, val offset: Long, val headingLength: Int = title.length, val isVolume: Boolean = false)
internal const val GENERATED_EPUB_SECTION = "\u0000epub-section:"
data class Page(
    val text: String, val start: Long, val end: Long, val paragraphStart: Boolean = true,
    internal val images: Map<Long, android.graphics.Bitmap> = emptyMap()
)

interface ReadableText : Closeable {
    val encoding: String
    val length: Long
    val chapters: List<Chapter>
    fun page(offset: Long, backwards: Boolean = false, limit: Int = TxtDocument.PAGE_SIZE): Page
    fun percent(page: Page): Int = when {
        length == 0L -> 0
        page.end == length -> 100
        else -> (page.start * 100.0 / length).toInt()
    }
}

/** 翻页在目录边界收束，向前和向后读取都保留下一次衔接所需的精确端点。 */
fun ReadableText.chapterPage(offset: Long, backwards: Boolean = false, limit: Int = TxtDocument.PAGE_SIZE,
    boundaries: List<Chapter>? = null): Page {
    val raw = page(offset, backwards, limit)
    val toc = boundaries ?: chapters
    if (toc.isEmpty() || raw.text.isEmpty()) return raw
    val reference = if (backwards) raw.end - 1 else raw.start
    val found = toc.binarySearchBy(reference) { it.offset }
    val insertion = if (found >= 0) found + 1 else -found - 1
    val boundary = toc.getOrNull(if (backwards) insertion - 1 else insertion)?.offset ?: return raw
    if (boundary <= raw.start || boundary >= raw.end) return raw
    val split = (boundary - raw.start).toInt()
    return if (backwards) Page(raw.text.substring(split), boundary, raw.end)
    else raw.copy(text = raw.text.substring(0, split), end = boundary)
}

class TxtDocument private constructor(
    private val file: File, override val encoding: String, override val length: Long, override val chapters: List<Chapter>
) : ReadableText {
    override fun page(offset: Long, backwards: Boolean, limit: Int): Page = RandomAccessFile(file, "r").use { input ->
        val edge = offset.coerceIn(0, length)
        var start = if (backwards) (edge - limit).coerceAtLeast(0) else edge
        if (start == length && length > 0 && !backwards) start = (length - limit).coerceAtLeast(0)
        input.seek(start * 2)
        if (start > 0 && start < length && input.readChar().isLowSurrogate()) start--
        input.seek(start * 2)
        val count = (if (backwards) edge - start else length - start).coerceAtMost(limit + 1L).toInt()
        val chars = CharArray(if (backwards) count else minOf(count, limit)) { input.readChar() }
        val size = if (chars.lastOrNull()?.isHighSurrogate() == true) chars.size - 1 else chars.size
        val paragraphStart = start == 0L || run { input.seek((start - 1) * 2); input.readChar() == '\n' }
        Page(String(chars, 0, size), start, start + size, paragraphStart)
    }

    override fun close() { file.delete() }

    internal class GbStream(input: InputStream) : FilterInputStream(input) {
        var extended = false
            private set
        private var lead = false

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            val count = super.read(buffer, off, len)
            if (!extended) for (i in off until off + count) {
                val byte = buffer[i].toInt() and 255
                if (lead && byte in 0x30..0x39) {
                    extended = true
                    break
                }
                lead = !lead && byte in 0x81..0xfe
            }
            return count
        }
    }

    companion object {
        const val PAGE_SIZE = 360
        const val DEFAULT_RULE = """^(?:第[零〇一二三四五六七八九十百千万两0-9０-９]+[章节回卷部篇].*|(?:序章|楔子|尾声|后记)(?:\s.*)?|(?i:chapter\s+\d+.*))$"""
        val encodings = listOf("自动", "UTF-8", "UTF-16LE", "UTF-16BE", "GBK", "GB18030")

        internal fun detect(bytes: ByteArray): String {
            fun byte(i: Int) = bytes[i].toInt() and 255
            if (bytes.size >= 3 && byte(0) == 239 && byte(1) == 187 && byte(2) == 191) return "UTF-8"
            if (bytes.size >= 2) {
                if (byte(0) == 255 && byte(1) == 254) return "UTF-16LE"
                if (byte(0) == 254 && byte(1) == 255) return "UTF-16BE"
            }
            var evenZeros = 0
            var oddZeros = 0
            val pairs = bytes.size / 2
            for (i in 0 until pairs) {
                val left = byte(i * 2)
                val right = byte(i * 2 + 1)
                if (left == 0) evenZeros++
                if (right == 0) oddZeros++
                if ((left == 10 || left == 13) && right == 0) return "UTF-16LE"
                if ((right == 10 || right == 13) && left == 0) return "UTF-16BE"
            }
            if (oddZeros > pairs / 3) return "UTF-16LE"
            if (evenZeros > pairs / 3) return "UTF-16BE"
            fun valid(name: String) = !Charset.forName(name).newDecoder()
                .decode(ByteBuffer.wrap(bytes), CharBuffer.allocate(bytes.size + 1), false).isError
            if (valid("UTF-8")) return "UTF-8"
            return if (valid("GBK")) "GBK" else "GB18030"
        }

        fun build(source: InputStream, directory: File, choice: String, rule: String, globalRules: List<String> = emptyList(), checkpoint: () -> Unit = {}): TxtDocument {
            val recognizer = ChapterRecognizer(rule, globalRules)
            val input = source.buffered(32768)
            input.mark(32769)
            val sample = ByteArray(32768)
            var n = 0
            while (n < sample.size) {
                val read = input.read(sample, n, sample.size - n)
                if (read <= 0) break
                n += read
            }
            input.reset()
            val encoding = if (choice == "自动") detect(sample.copyOf(n)) else choice
            // GBK 与 GB18030 共用双字节区，扩展字符可能出现在探测窗口之外。
            val probe = if (choice == "自动" && encoding == "GBK") GbStream(input) else null
            val reader = InputStreamReader(probe ?: input, Charset.forName(if (probe == null) encoding else "GB18030"))
            val file = ReadingTemporaryFiles.txt(directory)
            try {
                var offset = 0L
                var lineStart = 0L
                val line = StringBuilder()
                var lineTruncated = false
                fun finishLine() {
                    recognizer.line(line, lineStart, lineTruncated)
                    line.setLength(0)
                    lineTruncated = false
                    lineStart = offset
                }
                DataOutputStream(file.outputStream().buffered(65536)).use { out ->
                    val buffer = CharArray(8192)
                    var previousCR = false
                    var first = true
                    while (true) {
                        checkpoint()
                        val size = reader.read(buffer)
                        if (size < 0) break
                        for (i in 0 until size) {
                            val raw = buffer[i]
                            val skip = (first && raw == '\uFEFF') || (previousCR && raw == '\n')
                            if (i == 0 && !raw.isLowSurrogate()) recognizer.boundary(offset)
                            first = false
                            previousCR = raw == '\r'
                            if (skip) continue
                            val char = if (previousCR) '\n' else raw
                            out.writeChar(char.code)
                            offset++
                            if (char == '\n') finishLine() else if (line.length < recognizer.lineLimit) line.append(char)
                            else lineTruncated = true
                        }
                    }
                    finishLine()
                }
                return TxtDocument(file, if (probe?.extended == true) "GB18030" else encoding, offset, recognizer.result(offset, true))
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
    }
}


/** 正文范围可能从标题中间开始，按原始字符位置裁剪。 */
fun headingRanges(chapters: List<Chapter>, start: Long, length: Int): List<IntRange> {
    if (length == 0 || chapters.isEmpty()) return emptyList()
    val found = chapters.binarySearchBy(start) { it.offset }
    val first = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
    val end = start + length
    return buildList {
        for (i in first until chapters.size) {
            val chapter = chapters[i]
            if (chapter.offset >= end) break
            val from = maxOf(chapter.offset, start)
            val to = minOf(chapter.offset + chapter.headingLength, end)
            if (from < to) add((from - start).toInt() until (to - start).toInt())
        }
    }
}
