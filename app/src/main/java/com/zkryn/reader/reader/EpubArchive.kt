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
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xmlpull.v1.XmlPullParser

internal data class EpubMetadata(val title: String, val author: String, val cover: String?)
internal data class EpubTarget(val path: String, val fragment: String?)
internal data class EpubToc(val name: String, val target: EpubTarget)
internal data class EpubItem(val target: String, val type: String, val properties: Set<String>)

internal class EpubArchive private constructor(private val zip: ZipFile, private val copy: File?, val sourceKey: String) : Closeable {
    private val entries = zip.entries().asSequence().filterNot { it.isDirectory }.associateBy { it.name }
    lateinit var metadata: EpubMetadata
        private set
    lateinit var spine: List<EpubItem>
        private set
    var toc: List<EpubToc> = emptyList()
        private set
    private var readTotal = 0L
    private val readEntries = HashSet<String>()
    private var images = emptySet<String>()
    val contentKey: String by lazy {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        for (entry in entries.values) {
            hash.update("${entry.name}\u0000${entry.size}\u0000${entry.crc}\u0000".encodeToByteArray())
        }
        hash.digest().joinToString("") { "%02x".format(it) }
    }

    private fun inspect() {
        requireEpub(entries.size <= 4096 && entries.size == zip.entries().asSequence().count { !it.isDirectory }, R.string.epub_duplicate_entry)
        var expanded = 0L
        for (entry in zip.entries().asSequence()) {
            requireEpub(safePath(entry.name.removeSuffix("/")), R.string.epub_unsafe_path)
            if (entry.isDirectory) continue
            requireEpub(entry.size in 0..MAX_ENTRY && entry.compressedSize >= 0, R.string.epub_entry_limit)
            requireEpub(entry.size < 1_048_576L || entry.size <= entry.compressedSize * 300, R.string.epub_compression_limit)
            expanded += entry.size
            requireEpub(expanded <= 128 * MIB, R.string.epub_expansion_limit)
        }
        requireEpub(bytes("mimetype", 64).decodeToString() == "application/epub+zip", R.string.epub_invalid_type)
        val obfuscatedFonts = if ("META-INF/encryption.xml" in entries) {
            val encrypted = xml("META-INF/encryption.xml").all("EncryptedData")
            requireEpub(encrypted.isNotEmpty(), R.string.epub_encryption_invalid)
            encrypted.map { node ->
                val method = node.all("EncryptionMethod").singleOrNull()?.attr("Algorithm")
                val path = node.all("CipherReference").singleOrNull()?.attr("URI")?.let { resolveEpub("package.opf", it)?.path }
                requireEpub(path != null && method in FONT_ALGORITHMS, R.string.epub_drm)
                checkNotNull(path)
            }
        } else emptyList()
        val container = xml("META-INF/container.xml")
        val root = container.all("rootfile").firstOrNull { it.attr("media-type") == "application/oebps-package+xml" }
            ?: throw UserMessage(R.string.epub_opf_missing)
        val opf = root.attr("full-path")
        requireEpub(safePath(opf), R.string.epub_opf_invalid)
        val pkg = xml(opf)
        requireEpub(pkg.localName == "package" && pkg.attr("version").substringBefore('.') in setOf("2", "3"), R.string.epub_version)
        requireEpub(pkg.all("meta").none { it.attr("property") == "rendition:layout" && it.textContent.trim() == "pre-paginated" } &&
            pkg.all("meta").none { it.attr("name") in setOf("fixed-layout", "original-resolution") && it.attr("content") != "false" },
            R.string.epub_fixed_layout)
        val manifest = pkg.all("item").mapNotNull { node ->
            val path = resolveEpub(opf, node.attr("href")) ?: return@mapNotNull null
            node.attr("id") to EpubItem(path.path, node.attr("media-type"), node.attr("properties").split(Regex("\\s+")).toSet())
        }.toMap()
        images = manifest.values.filter { it.type in IMAGE_TYPES }.mapTo(hashSetOf()) { it.target }
        requireEpub(obfuscatedFonts.all { path -> manifest.values.any {
            it.target == path && (it.type.startsWith("font/") || it.type.startsWith("application/font") ||
                it.type in setOf("application/vnd.ms-opentype", "application/x-font-ttf", "application/x-font-opentype"))
        } }, R.string.epub_drm)
        val spineElement = pkg.all("spine").firstOrNull() ?: throw UserMessage(R.string.epub_spine_missing)
        spine = spineElement.all("itemref").mapNotNull {
            requireEpub("rendition:layout-pre-paginated" !in it.attr("properties").split(Regex("\\s+")), R.string.epub_fixed_layout)
            if (it.attr("linear") == "no") null else manifest[it.attr("idref")]
                ?: throw UserMessage(R.string.epub_spine_invalid)
        }
        requireEpub(spine.isNotEmpty() && spine.all { it.type == "application/xhtml+xml" && it.target in entries }, R.string.epub_spine_unsupported)
        val coverId = pkg.all("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val cover = manifest.values.firstOrNull { "cover-image" in it.properties } ?: manifest[coverId]
        metadata = EpubMetadata(pkg.all("title").firstOrNull()?.textContent?.trim().orEmpty().take(256),
            pkg.all("creator").joinToString("、") { it.textContent.trim() }.take(256), cover?.target)
        val nav = manifest.values.firstOrNull { "nav" in it.properties }?.target
        val ncx = manifest[spineElement.attr("toc")]?.target
        toc = nav?.let { path ->
            val section = xml(path).all("nav").firstOrNull {
                "toc" in it.getAttributeNS("http://www.idpf.org/2007/ops", "type").split(Regex("\\s+"))
            }
            section?.all("a")?.mapNotNull { tocEntry(it.textContent, path, it.attr("href")) }
        }.orEmpty().ifEmpty {
            ncx?.let { path -> xml(path).all("navPoint").mapNotNull { point ->
                val href = point.children().firstOrNull { it.localName == "content" }?.attr("src") ?: return@mapNotNull null
                val label = point.children().firstOrNull { it.localName == "navLabel" }?.textContent.orEmpty()
                tocEntry(label, path, href)
            } }.orEmpty()
        }
    }

    private fun tocEntry(label: String, base: String, href: String): EpubToc? =
        resolveEpub(base, href)?.let { EpubToc(label.trim().take(256), it) }

    fun hasRasterImage(path: String): Boolean =
        entries[path]?.let { it.size in 1..8 * MIB && (path in images ||
            path.substringAfterLast('.').lowercase() in IMAGE_EXTENSIONS) } == true

    @Synchronized fun bytes(path: String, limit: Int): ByteArray {
        val entry = entries[path] ?: throw UserMessage(R.string.epub_resource_missing)
        val newBytes = if (path in readEntries) 0L else entry.size
        requireEpub(entry.size <= limit && readTotal + newBytes <= 160 * MIB, R.string.epub_read_limit)
        val content = zip.getInputStream(entry).use { input ->
            ByteArrayOutputStream(minOf(entry.size.toInt(), 65536)).apply { copyBounded(input, limit.toLong(), this) }.toByteArray()
        }
        requireEpub(content.size.toLong() == entry.size && CRC32().apply { update(content) }.value == entry.crc, R.string.epub_resource_invalid)
        readTotal += newBytes
        readEntries.add(path)
        return content
    }

    fun xml(path: String): Element {
        val data = bytes(path, 4 * MIB.toInt())
        val charset = when {
            data.size >= 2 && (data[0] == 0.toByte() || data[1] == 0.toByte()) ->
                if (data[0] == 0.toByte()) Charsets.UTF_16BE else Charsets.UTF_16LE
            data.size >= 2 && ((data[0] == 0xff.toByte() && data[1] == 0xfe.toByte()) ||
                (data[0] == 0xfe.toByte() && data[1] == 0xff.toByte())) -> Charsets.UTF_16
            else -> Charsets.UTF_8
        }
        val source = String(data, charset).removePrefix("\uFEFF")
        requireEpub(!source.contains("<!ENTITY", ignoreCase = true), R.string.epub_xml_entity)
        val sanitized = source.replace(Regex("""<!DOCTYPE\s+[^><\[\]]{1,1024}>"""), "")
        requireEpub(!sanitized.contains("<!DOCTYPE", ignoreCase = true), R.string.epub_xml_doctype)
        try {
            val builder = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
            }.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> throw UserMessage(R.string.epub_xml_external) }
            val compatible = XHTML_ENTITIES.replace(sanitized) { match ->
                when (match.value) {
                    "&nbsp;" -> "&#160;"
                    "&mdash;" -> "&#8212;"
                    "&ndash;" -> "&#8211;"
                    "&hellip;" -> "&#8230;"
                    "&copy;" -> "&#169;"
                    "&middot;" -> "&#183;"
                    else -> match.value
                }
            }
            if (compatible.length > MAX_XML_DEPTH * 3) {
                val pull = android.util.Xml.newPullParser()
                pull.setInput(StringReader(compatible))
                while (pull.next() != XmlPullParser.END_DOCUMENT) {
                    requireEpub(pull.depth <= MAX_XML_DEPTH, R.string.epub_xml_depth)
                }
            }
            return builder.parse(InputSource(StringReader(compatible))).documentElement
        } catch (failure: UserMessage) {
            throw failure
        } catch (failure: Exception) {
            throw UserMessage(R.string.epub_xml_invalid, failure)
        }
    }

    override fun close() {
        try { zip.close() } finally { copy?.delete() }
    }

    companion object {
        private const val MIB = 1024L * 1024
        private const val MAX_ENTRY = 24 * MIB
        private const val MAX_XML_DEPTH = 128
        private const val IDPF = "http://www.idpf.org/2008/embedding"
        private val FONT_ALGORITHMS = setOf(IDPF, "http://ns.adobe.com/pdf/enc#RC")
        private val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp", "image/x-ms-bmp")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
        private val XHTML_ENTITIES = Regex("""<!\[CDATA\[[\s\S]*?]]>|&(?:nbsp|mdash|ndash|hellip|copy|middot);""")

        fun open(input: InputStream, cache: File, checkpoint: () -> Unit = {}): EpubArchive {
            val file = ReadingTemporaryFiles.epub(cache)
            try {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                java.security.DigestOutputStream(file.outputStream(), digest).use { copyBounded(input, 96 * MIB, it, checkpoint) }
                return inspect(ZipFile(file), file, digest.digest().joinToString("") { "%02x".format(it) })
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }

        fun openLocal(file: File, size: Long, sourceKey: String): EpubArchive {
            requireEpub(size in 1..96 * MIB, R.string.epub_size_limit)
            return inspect(ZipFile(file), null, sourceKey)
        }

        private fun inspect(zip: ZipFile, copy: File?, sourceKey: String): EpubArchive {
            try {
                requireEpub(zip.size() <= 8192, R.string.epub_entry_count)
                return EpubArchive(zip, copy, sourceKey).also { it.inspect() }
            } catch (failure: Throwable) {
                zip.close()
                throw failure
            }
        }
    }
}

internal fun requireEpub(condition: Boolean, message: Int) { if (!condition) throw UserMessage(message) }

private fun copyBounded(input: InputStream, limit: Long, output: java.io.OutputStream, checkpoint: () -> Unit = {}) {
    val buffer = ByteArray(16384)
    var total = 0L
    while (true) {
        checkpoint()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        requireEpub(total <= limit, R.string.epub_size_limit)
        output.write(buffer, 0, count)
    }
}

private fun safePath(path: String): Boolean =
    path.isNotEmpty() && path.length <= 1024 && path.none { it == '\\' || it == ':' || it.code < 32 } &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun resolveEpub(base: String, href: String): EpubTarget? {
    if (href.isBlank() || href.any { it == '\\' || it.code < 32 }) return null
    val uri = runCatching { URI(href.replace(" ", "%20")) }.getOrNull() ?: return null
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null) return null
    val path = uri.path ?: return null
    if (path.startsWith('/')) return null
    if (path.isEmpty()) return EpubTarget(base, uri.fragment)
    val parts = ArrayDeque(base.split('/').dropLast(1))
    for (part in path.split('/')) when (part) {
        "." -> Unit
        ".." -> if (parts.isEmpty()) return null else parts.removeLast()
        else -> parts.addLast(part)
    }
    return parts.joinToString("/").takeIf(::safePath)?.let { EpubTarget(it, uri.fragment) }
}

internal fun Element.attr(name: String): String = getAttribute(name)
internal fun Element.all(local: String): List<Element> =
    getElementsByTagNameNS("*", local).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }
internal fun Element.children(): Sequence<Element> =
    generateSequence(firstChild) { it.nextSibling }.filterIsInstance<Element>()
