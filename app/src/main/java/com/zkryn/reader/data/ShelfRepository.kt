package com.zkryn.reader.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns

import java.io.FileNotFoundException
import java.io.IOException

data class ShelfEntry(val book: Book, val problem: String?)

class ShelfRepository(private val context: Context) {
    private val resolver = context.contentResolver
    private val database = ShelfDatabase.open(context)
    private val books = database.books()
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION

    fun close() = database.close()

    private fun readable(uri: Uri) {
        resolver.openFileDescriptor(uri, "r")?.use { } ?: throw IOException("文件提供方无响应")
    }

    internal fun startupBook(): Book? {
        val book = books.lastRead() ?: return null
        val uri = Uri.parse(book.uri)
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) return null
        readable(uri)
        return book
    }

    fun list(): List<ShelfEntry> {
        val grants = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        return books.list().map { book ->
            val uri = Uri.parse(book.uri)
            val problem = if (uri !in grants) "读取授权已失效" else try {
                readable(uri)
                null
            } catch (_: SecurityException) {
                "读取授权已失效"
            } catch (_: FileNotFoundException) {
                "文件已移动或丢失"
            } catch (_: IOException) {
                "文件暂时无法读取"
            } catch (_: IllegalArgumentException) {
                "文件提供方不可用"
            }
            ShelfEntry(book, problem)
        }
    }

    fun importFiles(uris: List<Uri>): String {
        var added = 0
        var duplicate = 0
        var failed = 0
        var firstError = ""
        for (uri in uris) {
            var newGrant = false
            var newCover: java.io.File? = null
            try {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    ?: throw IOException("无法取得文件名")
                val epub = name.endsWith(".epub", ignoreCase = true)
                require(epub || name.endsWith(".txt", ignoreCase = true)) { "仅支持 TXT 和 EPUB 文件" }
                readable(uri)
                val hadGrant = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                resolver.takePersistableUriPermission(uri, read)
                newGrant = !hadGrant
                if (books.find(uri.toString()) != null) {
                    duplicate++
                    newGrant = false
                    continue
                }
                val title = name.substringBeforeLast('.').trim().ifBlank { name }
                val book = if (!epub) Book(uri.toString(), title, System.currentTimeMillis()) else {
                    val input = resolver.openInputStream(uri) ?: throw IOException("无法打开 EPUB")
                    input.use { stream ->
                        com.zkryn.reader.reader.EpubArchive.open(stream, context.cacheDir).use { archive ->
                            val meta = archive.metadata
                            newCover = meta.cover?.let { path ->
                                val image = runCatching {
                                    com.zkryn.reader.reader.decodeEpubImage(archive.bytes(path, 8 * 1024 * 1024), 384)
                                }.getOrNull()
                                image?.let {
                                    val file = java.io.File.createTempFile("cover-", ".jpg", context.filesDir)
                                    newCover = file
                                    try {
                                        file.outputStream().use { out ->
                                            if (!it.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)) throw IOException("无法保存封面")
                                        }
                                    } finally { it.recycle() }
                                    file
                                }
                            }
                            Book(uri.toString(), meta.title.ifBlank { title }, System.currentTimeMillis(),
                                format = "EPUB", author = meta.author, coverFile = newCover?.name)
                        }
                    }
                }
                val row = books.addImported(book)
                newGrant = false
                if (row == -1L) duplicate++ else {
                    newCover = null
                    added++
                }
            } catch (error: Exception) {
                failed++
                if (firstError.isEmpty()) firstError = when (error) {
                    is SecurityException -> "无法取得读取授权"
                    is FileNotFoundException -> "文件不存在"
                    else -> error.localizedMessage ?: "无法读取文件"
                }
            } finally {
                if (newGrant) release(uri)
                newCover?.delete()
            }
        }
        return "新增 $added 本，已有 $duplicate 本，失败 $failed 本" +
            if (firstError.isEmpty()) "" else "（$firstError）"
    }

    private fun release(uri: Uri) {
        try {
            resolver.releasePersistableUriPermission(uri, read)
        } catch (_: SecurityException) {
            // 授权已失效时无需再次释放。
        }
    }

    fun rename(book: Book, title: String) {
        require(title.isNotBlank()) { "书名不能为空" }
        books.rename(book.uri, title.trim())
    }

    fun remove(book: Book) {
        books.remove(book.uri)
        book.coverFile?.takeIf { it.matches(Regex("cover-[0-9]+\\.jpg")) }
            ?.let { java.io.File(context.filesDir, it).delete() }
        release(Uri.parse(book.uri))
    }
}

