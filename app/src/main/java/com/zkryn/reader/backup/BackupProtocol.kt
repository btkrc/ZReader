/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import com.zkryn.reader.data.*
import com.zkryn.reader.reader.TxtDocument
import org.json.*
import java.io.File
import java.time.Instant

internal const val MAX_BACKUP_BOOKS = 10_000
internal const val MAX_BACKUP_BOOKMARKS = 100_000
internal const val MAX_BACKUP_IDENTITIES = 200_000

internal fun anchorKind(format: String) = when (format) {
    "TXT" -> "txt-normalized-utf16-v1"
    "EPUB" -> "epub-spine-text-utf16-v1"
    else -> error("未知书籍格式")
}
internal data class PortableBook(val id: String, val aliases: List<String>, val book: Book, val state: String) {
    fun json() = with(book) {
        obj("id" to id, "aliases" to JSONArray(aliases), "title" to title, "author" to author,
            "format" to format, "importedAt" to importedAt, "progress" to progress,
            "source" to obj("digestState" to state, "sha256" to digest, "bytes" to byteSize),
            "anchor" to obj("kind" to anchorKind(format), "offset" to position),
            "encoding" to if (encoding == "自动") "AUTO" else encoding, "chapterRule" to chapterRule)
    }
    companion object {
        fun parse(o: JSONObject): PortableBook {
            val id = uuid(o.str("id"))
            val aliases = if (o.has("aliases")) o.getJSONArray("aliases").strings().map(::uuid) else emptyList()
            val format = o.str("format")
            val a = o.getJSONObject("anchor")
            require(a.str("kind") == anchorKind(format))
            val encoding = o.str("encoding").let { if (it == "AUTO") "自动" else it.also { n -> require(n != "自动") } }
            require(encoding in TxtDocument.encodings)
            val source = o.getJSONObject("source")
            val digest = source.nullStr("sha256")?.also { require(digestPattern.matches(it)) }
            val size = source.get("bytes").takeUnless { it === JSONObject.NULL } as Long?
            val state = source.str("digestState")
            require(size == null || size >= 0)
            require(state in setOf("unknown", "current", "lastVerified") && (state == "unknown") == (digest == null))
            require(digest == null || size != null)
            val rule = o.str("chapterRule").also(::validateRule)
            val book = Book("pending:$id", o.str("title").also { require(it.isNotBlank()) },
                o.num("importedAt").also { require(it >= 0) }, o.int("progress", 0..100),
                a.num("offset").also { require(it >= 0) }, encoding, rule, format, o.str("author"),
                digest = digest, byteSize = size)
            return PortableBook(id, aliases, book, state)
        }
    }
}
internal data class PortableMark(val id: String, val kind: String, val at: Long, val excerpt: String) {
    fun json() = obj("bookId" to id, "anchor" to obj("kind" to kind, "offset" to at), "excerpt" to excerpt)
}
internal data class BackupData(val books: List<PortableBook>, val marks: List<PortableMark>,
    val last: String?, val settings: BackupSettings)

internal object BackupProtocol {
    fun write(file: File, data: BackupData, checkpoint: () -> Unit) {
        require(data.books.size <= MAX_BACKUP_BOOKS && data.marks.size <= MAX_BACKUP_BOOKMARKS)
        file.bufferedWriter().use { out ->
            out.write("{\"books\":[")
            fun row(index: Int, json: JSONObject) {
                checkpoint()
                if (index != 0) out.write(",")
                out.write(json.toString())
                if (index % 128 == 0) require(file.length() <= 24L * MIB)
            }
            data.books.forEachIndexed { i, b -> row(i, b.json()) }
            out.write("],\"bookmarks\":[")
            data.marks.forEachIndexed { i, m -> row(i, m.json()) }
            out.write("],\"lastReadId\":" + (data.last?.let(JSONObject::quote) ?: "null"))
            out.write(",\"settings\":" + data.settings.json() + "}")
        }
        require(file.length() <= 24L * MIB)
    }

    fun read(folder: File, entries: Map<String, Payload>, checkpoint: () -> Unit): BackupData {
        val header = jsonObject(File(folder, "manifest.json"))
        require(header.str("format") == "zreader" && header.num("version") == 1L)
        require(header.str("writerVersionName").isNotEmpty() && header.num("writerVersionCode") >= 0)
        Instant.parse(header.str("createdAt"))
        val listed = header.getJSONArray("entries")
        val names = mutableSetOf<String>()
        for (i in 0 until listed.length()) {
            val e = listed.getJSONObject(i)
            val name = e.str("name")
            val info = requireNotNull(entries[name])
            require(names.add(name) && e.num("bytes") == info.size && e.str("sha256") == info.sha)
        }
        require(names == entries.keys - "manifest.json")
        val data = readData(File(folder, "data.json"), checkpoint)
        val prefs = data.settings
        require(names == setOfNotNull("data.json", prefs.image?.let { "images/$it" }))
        if (prefs.image != null) require(entries.getValue("images/" + prefs.image).sha == prefs.image)
        return data
    }

    private fun readData(file: File, checkpoint: () -> Unit): BackupData {
        val books = mutableListOf<PortableBook>()
        val marks = mutableListOf<PortableMark>()
        var last: String? = null
        var settings: BackupSettings? = null
        val seen = mutableSetOf<String>()
        StrictJson(file, checkpoint).use { input ->
            input.fields { key ->
                seen.add(key)
                when (key) {
                    "books" -> input.rows(MAX_BACKUP_BOOKS) { checkpoint(); books.add(PortableBook.parse(it)) }
                    "bookmarks" -> input.rows(MAX_BACKUP_BOOKMARKS) { o ->
                        checkpoint()
                        val a = o.getJSONObject("anchor")
                        marks.add(PortableMark(uuid(o.str("bookId")), a.str("kind"),
                            a.num("offset").also { require(it >= 0) }, o.str("excerpt")))
                    }
                    "lastReadId" -> last = input.value().takeUnless { it === JSONObject.NULL }?.let { uuid(it as String) }
                    "settings" -> settings = BackupSettings.parse(input.value() as JSONObject)
                    else -> input.value(keep = false)
                }
            }
            input.end()
        }
        require(seen.containsAll(listOf("books", "bookmarks", "lastReadId", "settings")))
        val ids = HashSet<String>()
        books.forEach { b -> require(ids.add(b.id)); b.aliases.forEach { require(ids.add(it)) } }
        require(ids.size <= MAX_BACKUP_IDENTITIES)
        val formats = books.associate { it.id to it.book.format }
        require(last == null || last in formats)
        val unique = HashSet<Pair<String, Long>>()
        marks.forEach { require(it.kind == anchorKind(formats.getValue(it.id)) && unique.add(it.id to it.at)) }
        return BackupData(books, marks, last, requireNotNull(settings))
    }

    fun checkDataCapacity(file: File, checkpoint: () -> Unit) {
        StrictJson(file, checkpoint).use { input ->
            input.fields { key ->
                when (key) {
                    "books" -> input.rows(MAX_BACKUP_BOOKS) {}
                    "bookmarks" -> input.rows(MAX_BACKUP_BOOKMARKS) {}
                    else -> input.value()
                }
            }
            input.end()
        }
    }
}
