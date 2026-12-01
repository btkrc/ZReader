/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import org.w3c.dom.Element

internal data class EpubStyle(
    val font: Typeface? = null,
    val italic: Boolean = false,
    val bold: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val preformatted: Boolean = false,
    val sizeScale: Float = 1f,
    val color: Int? = null
)

internal data class EpubDecoration(val style: EpubStyle = EpubStyle(), val image: Bitmap? = null)

internal fun decodeEpubImage(content: ByteArray, bound: Int): Bitmap? {
    val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(content, 0, content.size, probe)
    if (probe.outWidth !in 1..24000 || probe.outHeight !in 1..24000 ||
        probe.outWidth.toLong() * probe.outHeight > 48_000_000) return null
    val options = BitmapFactory.Options()
    while (maxOf(probe.outWidth, probe.outHeight) / options.inSampleSize.coerceAtLeast(1) > bound * 2) {
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    }
    return BitmapFactory.decodeByteArray(content, 0, content.size, options)
}

internal class EpubAssets(private val archive: EpubArchive) {
    private val images = object : android.util.LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val stylesheets = android.util.LruCache<String, String>(8)

    @Synchronized fun image(path: String, checkpoint: () -> Unit): Bitmap? {
        checkpoint()
        return images.get(path) ?: readImage(path)?.also { images.put(path, it) }
    }

    private fun readImage(path: String) = try {
        decodeEpubImage(archive.bytes(path, 8 * 1024 * 1024), 640)
    } catch (_: java.io.IOException) { null }

    fun stylesheet(path: String): String? = stylesheets.get(path) ?: try {
        archive.bytes(path, 256 * 1024).decodeToString().also { stylesheets.put(path, it) }
    } catch (_: java.io.IOException) { null }
}

internal class EpubCss(section: Element, path: String, assets: EpubAssets) {
    private data class Rule(val tag: String, val id: String?, val classes: Set<String>, val values: Map<String, String>) {
        val specificity = (if (id != null) 100 else 0) + classes.size * 10 + if (tag.isNotEmpty() && tag != "*") 1 else 0
        fun matches(node: Element): Boolean = (tag.isEmpty() || tag == "*" || tag == node.localName) &&
            (id == null || id == node.attr("id")) && node.attr("class").split(space).containsAll(classes)
    }
    private val rules = ArrayList<Rule>()

    init {
        for (link in section.all("link").take(16)) {
            if ("stylesheet" !in link.attr("rel").split(space)) continue
            val css = resolveEpub(path, link.attr("href"))?.path ?: continue
            val source = assets.stylesheet(css) ?: continue
            parse(source)
        }
        for (style in section.all("style").take(16)) parse(style.textContent.take(256 * 1024))
    }

    private fun parse(css: String) {
        val source = buildString {
            var from = 0
            while (from < css.length) {
                val start = css.indexOf("/*", from)
                if (start < 0) { append(css, from, css.length); break }
                append(css, from, start)
                val end = css.indexOf("*/", start + 2)
                if (end < 0) break
                from = end + 2
            }
        }
        var from = 0
        repeat(1024) {
            val open = source.indexOf('{', from)
            if (open < 0) return
            val close = source.indexOf('}', open + 1)
            if (close < 0) return
            val selector = source.substring(from, open).substringAfterLast(';').trim()
            from = close + 1
            if (selector.length > 1024 || close - open > 8192) return@repeat
            val values = declarations(source.substring(open + 1, close))
            if (!selector.startsWith('@') && rules.size < 2048) {
                for (pattern in selector.split(',').take(24)) {
                    val simple = selectorPattern.matchEntire(pattern.trim()) ?: continue
                    val tag = simple.groupValues[1]
                    val qualifiers = qualifier.findAll(simple.groupValues[2]).map { it.value }.toList()
                    rules.add(Rule(tag, qualifiers.firstOrNull { it.startsWith('#') }?.drop(1),
                        qualifiers.filter { it.startsWith('.') }.map { it.drop(1) }.toSet(), values))
                }
            }
        }
    }

    fun style(node: Element, parent: EpubStyle): Pair<EpubStyle, Boolean> {
        val tag = node.localName.lowercase()
        val values = linkedMapOf<String, String>()
        rules.asSequence().filter { it.matches(node) }.sortedBy { it.specificity }.forEach { values.putAll(it.values) }
        values.putAll(declarations(node.attr("style").take(4096)))
        val decoration = values["text-decoration"]
        // 书籍仅提供文字强调和结构，字体、字号及配色由全局偏好决定。
        return EpubStyle(
            italic = parent.italic || tag in italicTags || values["font-style"] in setOf("italic", "oblique"),
            bold = parent.bold || tag in boldTags || values["font-weight"] == "bold" ||
                (values["font-weight"]?.toIntOrNull() ?: 0) >= 600,
            underline = parent.underline || tag == "u" || decoration?.contains("underline") == true,
            strike = parent.strike || tag in strikeTags || decoration?.contains("line-through") == true,
            preformatted = values["white-space"]?.let { it in setOf("pre", "pre-wrap", "break-spaces") }
                ?: (parent.preformatted || tag == "pre")
        ) to (values["display"] == "none" || values["visibility"] == "hidden")
    }

    private companion object {
        val space = Regex("\\s+")
        val selectorPattern = Regex("""([a-zA-Z][\w-]*|\*)?((?:[.#][\w-]+)*)""")
        val qualifier = Regex("""[.#][\w-]+""")
        val italicTags = setOf("em", "i", "cite", "dfn")
        val boldTags = setOf("b", "strong", "h1", "h2", "h3", "h4", "h5", "h6")
        val strikeTags = setOf("s", "del", "strike")
        fun declarations(value: String): Map<String, String> = value.split(';').mapNotNull {
            if (':' !in it) null else it.substringBefore(':').trim().lowercase() to
                it.substringAfter(':').trim().removeSuffix("!important").trim()
        }.toMap()
    }
}
