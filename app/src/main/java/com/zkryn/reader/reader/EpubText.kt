/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import android.graphics.Bitmap
import android.util.AtomicFile
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentSkipListMap
import org.w3c.dom.Element
import org.w3c.dom.Node

/** 正文继续使用全书 UTF-16 坐标。冷开时逐个处理 Spine 文档，缓存命中时直接读规范化正文。 */
internal class EpubText(
    private val archive: EpubArchive, private val cache: File? = null, eager: Boolean = true,
    checkpoint: () -> Unit
) : ReadableText {
    private data class Span(val start: Int, val end: Int, val style: EpubStyle, val image: String? = null)
    private data class State(val length: Long = 0, val chapters: List<Chapter> = emptyList(), val complete: Boolean = false)
    private data class Section(val text: String, val spans: List<Span>, val chapters: List<Chapter>)
    private val body = StringBuilder()
    private val bodyLock = Any()
    private val spans = ConcurrentSkipListMap<Int, Span>()
    private val assets = EpubAssets(archive)
    private val navigation = archive.toc.groupBy { it.target.path }
    private val indexedChapters = ArrayList<Chapter>()
    private var cursor = 0
    val hasCompleteCache: Boolean
    @Volatile private var state = State()
    val complete get() = state.complete
    override val chapters get() = state.chapters
    override val length get() = state.length
    override val encoding = "EPUB"

    init {
        restore()
        hasCompleteCache = complete
        if (eager) scanUntil(Long.MAX_VALUE, checkpoint)
    }

    /** 一次只持有一个章节的解析锁，已就绪的窗口不等待后台扫描。 */
    @Synchronized
    fun scanNext(checkpoint: () -> Unit) {
        if (complete) return
        checkpoint()
        val item = archive.spine[cursor]
        val section = readSection(item, cursor, checkpoint)
        val start = body.length
        requireEpub(start.toLong() + section.text.length <= MAX_TEXT &&
            spans.size + section.spans.size <= 100_000, R.string.epub_structure_limit)
        section.spans.forEach { span ->
            val shifted = span.copy(start = start + span.start, end = start + span.end)
            spans[shifted.start] = shifted
        }
        section.chapters.forEach { indexedChapters.add(it.copy(offset = start + it.offset)) }
        cursor++
        synchronized(bodyLock) {
            body.append(section.text)
            val finished = cursor == archive.spine.size
            if (finished) {
                while (body.lastOrNull() == '\n') body.setLength(body.length - 1)
                requireEpub(body.isNotBlank(), R.string.epub_empty)
            }
            val publishedLength = if (!finished && body.lastOrNull() == '\n') body.length - 1 else body.length
            state = State(publishedLength.toLong(),
                indexedChapters.filter { it.offset < publishedLength }.distinctBy { it.offset }, finished)
        }
    }

    fun scanUntil(offset: Long, checkpoint: () -> Unit) {
        while (!complete && length <= offset) scanNext(checkpoint)
    }

    override fun page(offset: Long, backwards: Boolean, limit: Int): Page {
        val page = synchronized(bodyLock) {
            val edge = offset.coerceIn(0, length).toInt()
            var start = when {
                backwards -> (edge - limit).coerceAtLeast(0)
                edge.toLong() == length -> (edge - limit).coerceAtLeast(0)
                else -> edge
            }
            if (body.getOrNull(start)?.isLowSurrogate() == true) start--
            var end = if (backwards) edge else (start.toLong() + limit).coerceAtMost(length).toInt()
            if (body.getOrNull(end)?.isLowSurrogate() == true) {
                if (end - start == 1 && !backwards) end++ else end--
            }
            Page(body.substring(start, end), start.toLong(), end.toLong(), start == 0 || body[start - 1] == '\n')
        }
        return page
    }

    fun prepareImages(
        page: Page, backwards: Boolean = false, maxImages: Int = 4, checkpoint: () -> Unit = {}
    ): Page {
        val candidates = spans.subMap(page.start.toInt(), true, page.end.toInt(), false)
        val ordered = if (backwards) candidates.descendingMap() else candidates
        val images = HashMap<Long, Bitmap>()
        var count = 0
        for (span in ordered.values) {
            val path = span.image ?: continue
            if (count++ == maxImages) {
                val cut = span.start - page.start.toInt()
                // 窗口只在完整图片行之间截断，分页需要更多内容时继续扩展。
                if (backwards) {
                    val next = cut + if (page.text.getOrNull(cut + 1) == '\n') 2 else 1
                    return Page(page.text.substring(next), page.start + next, page.end, true, images)
                }
                return page.copy(text = page.text.substring(0, cut), end = span.start.toLong(), images = images)
            }
            assets.image(path, checkpoint)?.let { images[span.start.toLong()] = it }
        }
        return if (images.isEmpty()) page else page.copy(images = images)
    }

    fun decoration(offset: Long, images: Map<Long, Bitmap> = emptyMap()): EpubDecoration? {
        if (offset !in 0 until length) return null
        val span = spans.floorEntry(offset.toInt())?.value ?: return null
        if (offset >= span.end) return null
        return EpubDecoration(span.style, images[offset])
    }

    override fun percent(page: Page): Int = if (complete) super.percent(page) else 0
    override fun close() = archive.close()

    private fun readSection(item: EpubItem, index: Int, checkpoint: () -> Unit): Section {
        val root = archive.xml(item.target)
        val content = root.all("body").firstOrNull() ?: throw UserMessage(R.string.epub_body_missing)
        val css = EpubCss(root, item.target, assets)
        val text = StringBuilder()
        val ranges = ArrayList<Span>()
        val anchors = HashMap<String, Int>()
        val headings = HashMap<Int, Int>()
        fun append(node: Node, inherited: EpubStyle, inHeading: Boolean, depth: Int) {
            checkpoint()
            requireEpub(depth <= 96 && text.length <= MAX_TEXT && ranges.size <= 100_000 &&
                anchors.size <= 100_000 && headings.size <= 20_000, R.string.epub_structure_limit)
            if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                val start = text.length
                for (c in node.nodeValue.orEmpty()) {
                    if (inherited.preformatted || !c.isWhitespace() || c == '\u00a0') text.append(c)
                    else if (text.isNotEmpty() && text.last() != '\n' && text.last() != ' ') text.append(' ')
                }
                if (text.length > start && inherited != plain) ranges.add(Span(start, text.length, inherited))
                return
            }
            val element = node as? Element ?: return
            val tag = element.localName.lowercase()
            if (tag in hidden || element.hasAttribute("hidden")) return
            val semanticHeading = tag in headingTags || element.attr("role") in setOf("heading", "doc-title") ||
                element.getAttributeNS("http://www.idpf.org/2007/ops", "type").split(' ').any { it == "title" || it == "fulltitle" }
            val heading = inHeading || semanticHeading
            val (computed, cssHidden) = css.style(element, inherited)
            if (cssHidden && !heading) return
            val style = if (heading) bold else computed
            val block = tag in blocks || semanticHeading
            if (block || tag == "br") text.breakLine()
            val start = text.length
            element.attr("id").takeIf { it.isNotEmpty() }?.let { anchors.putIfAbsent(it, start) }
            if (tag == "img") {
                val path = resolveEpub(item.target, element.attr("src"))?.path
                if (path == null || !archive.hasRasterImage(path)) {
                    text.append(element.attr("alt").take(256))
                } else {
                    text.breakLine()
                    val imageStart = text.length
                    text.append('\uFFFC')
                    ranges.add(Span(imageStart, text.length, plain, path))
                    text.breakLine()
                }
            } else {
                if (tag == "li") text.append("• ")
                generateSequence(element.firstChild) { it.nextSibling }.forEach { append(it, style, heading, depth + 1) }
            }
            if (semanticHeading && text.length > start) {
                // 标题内的展示性换行按等长空格排版，保留正文位置和图片独占行。
                for (at in start + 1 until text.lastIndex) {
                    if (text[at] == '\n' && text[at - 1] != '\uFFFC' && text[at + 1] != '\uFFFC') {
                        text[at] = ' '
                    }
                }
                headings[start] = (text.indexOf("\n", start).takeIf { it >= start } ?: text.length) - start
            }
            if (block) text.breakLine()
        }
        append(content, plain, false, 0)
        if (text.isEmpty()) return Section("", emptyList(), emptyList())
        text.breakLine()
        val declared = navigation[item.target].orEmpty().mapNotNull { entry ->
            val at = entry.target.fragment?.let { anchors[it] ?: return@mapNotNull null } ?: 0
            Chapter(entry.name, at.toLong(), headings[at] ?: 0)
        }
        val fallback = root.all("title").firstOrNull()?.textContent?.trim()?.take(256)?.ifBlank { null }
            ?: "$GENERATED_EPUB_SECTION${index + 1}"
        return Section(text.toString(), ranges,
            declared.ifEmpty { listOf(Chapter(fallback, 0, headings[0] ?: 0)) }.sortedBy { it.offset })
    }

    fun persist() {
        val file = cache ?: return
        if (hasCompleteCache || length == 0L) return
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            val data = DataOutputStream(output.buffered())
            val content = synchronized(bodyLock) { body.toString() }.encodeToByteArray()
            data.writeInt(MAGIC)
            data.writeInt(cursor)
            data.writeInt(content.size)
            data.write(content)
            data.writeInt(chapters.size)
            for (chapter in chapters) {
                data.writeUTF(chapter.title)
                data.writeLong(chapter.offset)
                data.writeInt(chapter.headingLength)
            }
            val nonEmpty = spans.values.filter { it.start < length && it.end > it.start }
            data.writeInt(nonEmpty.size)
            for (span in nonEmpty) {
                data.writeInt(span.start)
                data.writeInt(span.end.coerceAtMost(length.toInt()))
                data.writeByte(span.style.bits())
                data.writeUTF(span.image.orEmpty())
            }
            data.flush()
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    private fun restore(): Boolean {
        val file = cache ?: return false
        if (!file.isFile || file.length() > 42L * 1024 * 1024) return false
        try {
            AtomicFile(file).openRead().use { stream ->
                val data = DataInputStream(stream.buffered())
                requireEpub(data.readInt() == MAGIC, R.string.epub_cache_version)
                val savedCursor = data.readInt()
                requireEpub(savedCursor in 1..archive.spine.size, R.string.epub_cache_chapter)
                val size = data.readInt()
                requireEpub(size in 1..MAX_TEXT * 4, R.string.epub_cache_length)
                val bytes = ByteArray(size).also { data.readFully(it) }
                val text = bytes.decodeToString(throwOnInvalidSequence = true)
                requireEpub(text.length in 1..MAX_TEXT, R.string.epub_cache_text)
                val count = data.readInt()
                requireEpub(count in 0..100_000, R.string.epub_cache_contents)
                val chapters = List(count) {
                    Chapter(data.readUTF(), data.readLong(), data.readInt()).also {
                        requireEpub(it.offset in 0 until text.length && it.headingLength in 0..text.length, R.string.epub_cache_contents)
                    }
                }
                val spanCount = data.readInt()
                requireEpub(spanCount in 0..100_000, R.string.epub_cache_style)
                val records = List(spanCount) {
                    val start = data.readInt()
                    val end = data.readInt()
                    requireEpub(start in 0 until end && end <= text.length, R.string.epub_cache_style)
                    val style = data.readUnsignedByte().toStyle()
                    Span(start, end, style, data.readUTF().ifEmpty { null })
                }
                body.append(text)
                records.forEach { spans[it.start] = it }
                indexedChapters.addAll(chapters)
                cursor = savedCursor
                val finished = cursor == archive.spine.size
                state = State((if (!finished && text.endsWith('\n')) text.length - 1 else text.length).toLong(), chapters, finished)
            }
            file.setLastModified(System.currentTimeMillis())
            return true
        } catch (_: IOException) { return false } catch (_: IllegalArgumentException) { return false }
    }

    private fun EpubStyle.bits(): Int = (if (bold) 1 else 0) or (if (italic) 2 else 0) or
        (if (underline) 4 else 0) or (if (strike) 8 else 0)

    private fun Int.toStyle() = EpubStyle(bold = this and 1 != 0, italic = this and 2 != 0,
        underline = this and 4 != 0, strike = this and 8 != 0)

    private fun StringBuilder.breakLine() {
        while (isNotEmpty() && last() == ' ') setLength(length - 1)
        if (isNotEmpty() && last() != '\n') append('\n')
    }

    private companion object {
        const val MAGIC = 0x45505A35
        const val MAX_TEXT = 8_000_000
        val plain = EpubStyle()
        val bold = EpubStyle(bold = true)
        val headingTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        val blocks = headingTags + setOf("p", "div", "section", "article", "blockquote", "pre", "li", "ul", "ol", "dt", "dd", "tr", "figcaption")
        val hidden = setOf("script", "style", "iframe", "object", "embed", "head", "link", "svg", "math", "video", "audio", "noscript", "template")
    }
}
