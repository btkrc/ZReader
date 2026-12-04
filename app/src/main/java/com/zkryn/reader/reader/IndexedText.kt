/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import java.io.*
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 原文件的随机读取窗口。书架位置仍使用统一换行后的 UTF-16 偏移。 */
class IndexedText(
    private val stream: FileInputStream, private val choice: String, rule: String,
    private val indexFile: File? = null, globalRules: List<String> = emptyList()
) : ReadableText {
    private val channel = stream.channel
    private val bytes = channel.size()
    private val recognizer = ChapterRecognizer(rule, globalRules)
    private val indexVersion = 7
    private val initialEncoding by lazy {
        if (choice != "自动") choice else {
            val sample = ByteBuffer.allocate(minOf(bytes, 32768L).toInt())
            readAt(sample, 0)
            TxtDocument.detect(sample.array())
        }
    }
    @Volatile private var knownEncoding: String? = null
    override val encoding: String get() = knownEncoding ?: initialEncoding
    private val compatibleGb by lazy { choice == "自动" && encoding == "GBK" }
    private val charset by lazy { Charset.forName(if (compatibleGb) "GB18030" else encoding) }
    private data class Anchor(val byte: Long, val char: Long, val cr: Boolean)
    private data class Block(val text: String, val next: Anchor, val extended: Boolean)
    private data class Index(val anchors: List<Anchor>, val end: Anchor, val titles: List<Chapter>)
    private val origin = Anchor(0, 0, false)
    @Volatile private var index = Index(emptyList(), origin, emptyList())
    override val length get() = index.end.char
    override val chapters get() = index.titles
    val complete get() = index.end.byte == bytes

    // 扫描器只有一个写入者；翻页只读取已发布的不可变快照。
    private val anchors = ArrayList<Anchor>()
    private var cursor = origin
    private var lineStart = 0L
    private val line = StringBuilder()
    private var lineTruncated = false
    @Volatile private var extendedGb = false
    private val decodedBlocks = LinkedHashMap<Anchor, Block>(4, 0.75f, true)

    private fun cache(anchor: Anchor, block: Block): Block {
        decodedBlocks[anchor] = block
        if (decodedBlocks.size > 3) decodedBlocks.remove(decodedBlocks.keys.first())
        return block
    }

    private fun readAt(buffer: ByteBuffer, start: Long) {
        var position = start
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, position)
            if (n <= 0) throw UserMessage(R.string.file_changed)
            position += n
        }
        buffer.flip()
    }

    private fun decode(anchor: Anchor): Block {
        val count = minOf(65536L, bytes - anchor.byte).toInt()
        val input = ByteBuffer.allocate(count)
        readAt(input, anchor.byte)
        val last = anchor.byte + count == bytes
        val boundary = decodeBoundary(input.array(), charset.name(), last, compatibleGb && !extendedGb)
        check(boundary.end > 0) { throw UserMessage(R.string.decode_boundary_failed) }
        input.limit(boundary.end)
        val output = CharBuffer.allocate(boundary.end + 2)
        val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        check(decoder.decode(input, output, true).isUnderflow && !input.hasRemaining())
        check(decoder.flush(output).isUnderflow)
        output.flip()
        val decoded = output.toString()
        val skip = (anchor.byte == 0L && decoded.startsWith('\uFEFF')) || (anchor.cr && decoded.startsWith('\n'))
        val body = if (skip) decoded.substring(1) else decoded
        val text = if (body.indexOf('\r') < 0) body else body.replace("\r\n", "\n").replace('\r', '\n')
        return Block(text, Anchor(anchor.byte + boundary.end, anchor.char + text.length, decoded.endsWith('\r')), boundary.hasGbExtension)
    }

    private fun finishLine() {
        recognizer.line(line, lineStart, lineTruncated)
        line.setLength(0)
        lineTruncated = false
    }

    fun scanUntil(target: Long, checkpoint: () -> Unit = {}) {
        while (cursor.byte < bytes && cursor.char < target) {
            checkpoint()
            val block = decode(cursor)
            if (anchors.isEmpty()) synchronized(this) { cache(cursor, block) }
            anchors.add(cursor)
            extendedGb = extendedGb || block.extended
            var at = 0
            while (at < block.text.length) {
                val newline = block.text.indexOf('\n', at)
                val end = if (newline < 0) block.text.length else newline
                val retained = minOf(end - at, recognizer.lineLimit - line.length)
                line.append(block.text, at, at + retained)
                if (retained < end - at) lineTruncated = true
                if (newline < 0) break
                finishLine()
                at = end + 1
                lineStart = cursor.char + at
            }
            cursor = block.next
            recognizer.boundary(cursor.char)
        }
        if (cursor.byte == bytes) finishLine()
        if (extendedGb) knownEncoding = "GB18030"
        index = Index(anchors.toList(), cursor, recognizer.result(cursor.char, cursor.byte == bytes))
    }

    @Synchronized private fun slice(start: Long, end: Long, current: Index): String {
        if (end <= start) return ""
        val found = current.anchors.binarySearchBy(start) { it.char }
        var i = if (found >= 0) found else -found - 2
        return buildString {
            while (i in current.anchors.indices) {
                val a = current.anchors[i++]
                if (a.char >= end) break
                val block = decodedBlocks[a] ?: cache(a, decode(a))
                append(block.text, (start - a.char).coerceAtLeast(0).toInt(),
                    minOf(end - a.char, block.text.length.toLong()).toInt())
            }
        }
    }

    override fun page(offset: Long, backwards: Boolean, limit: Int): Page {
        val current = index
        val frontier = current.end.char
        val edge = offset.coerceIn(0, frontier)
        var start = if (backwards || edge == frontier) (edge - limit).coerceAtLeast(0) else edge
        val end = if (backwards) edge else minOf(frontier, start + limit)
        var text = slice(start, end, current)
        if (text.firstOrNull()?.isLowSurrogate() == true && start > 0) {
            start--
            text = slice(start, end, current)
        }
        if (text.lastOrNull()?.isHighSurrogate() == true) text = text.dropLast(1)
        return Page(text, start, start + text.length,
            start == 0L || slice(start - 1, start, current) == "\n")
    }

    override fun percent(page: Page): Int {
        val current = index
        if (current.end.byte == bytes) return super.percent(page)
        return (100.0 * page.start / current.end.char * current.end.byte / bytes).toInt().coerceIn(0, 99)
    }

    fun restore(): Boolean {
        val file = indexFile ?: return false
        if (!file.isFile) return false
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == indexVersion && input.readLong() == bytes)
                val name = input.readUTF()
                val size = input.readLong()
                require(size in 0..bytes)
                val count = input.readInt()
                require(count.toLong() in 1..(bytes / 65530 + 2))
                val saved = List(count) { Anchor(input.readLong(), input.readLong(), input.readBoolean()) }
                require(saved.first() == origin && saved.last().byte < bytes && saved.last().char <= size)
                for (i in 1 until saved.size) {
                    require(saved[i].byte > saved[i-1].byte && saved[i].char >= saved[i-1].char)
                }
                val n = input.readInt()
                require(n in 0..ChapterRecognizer.MAX_ENTRIES)
                val toc = List(n) { Chapter(input.readUTF(), input.readLong(), input.readInt(), input.readBoolean()) }
                require(toc.all { it.offset in 0 until size &&
                    it.title.length in 1..ChapterRecognizer.MAX_STORED_TITLE && it.headingLength.toLong() in 0..(size - it.offset) })
                require(name in TxtDocument.encodings && input.read() == -1)
                index = Index(saved, Anchor(bytes, size, false), toc)
                knownEncoding = name
            }
            file.setLastModified(System.currentTimeMillis())
            true
        } catch (_: IOException) { false } catch (_: IllegalArgumentException) { false }
    }

    fun persist() {
        val file = indexFile ?: return
        val current = index
        if (!complete || current.anchors.isEmpty()) return
        val tmp = File.createTempFile("index-", ".part", file.parentFile)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(indexVersion)
                out.writeLong(bytes)
                out.writeUTF(encoding)
                out.writeLong(length)
                out.writeInt(current.anchors.size)
                for (a in current.anchors) { out.writeLong(a.byte); out.writeLong(a.char); out.writeBoolean(a.cr) }
                out.writeInt(current.titles.size)
                for (chapter in current.titles) {
                    out.writeUTF(chapter.title)
                    out.writeLong(chapter.offset)
                    out.writeInt(chapter.headingLength)
                    out.writeBoolean(chapter.isVolume)
                }
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    override fun close() = stream.close()
}
