package com.zkryn.reader.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns

import java.io.FileNotFoundException
import java.io.IOException

data class ShelfEntry(val book: Book, val problem: String?)

class ShelfRepository(context: Context) {
    private val resolver = context.contentResolver
    private val database = ShelfDatabase.open(context)
    private val books = database.books()
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION

    fun close() = database.close()

    private fun readable(uri: Uri) {
        resolver.openFileDescriptor(uri, "r")?.use { } ?: throw IOException("文件提供方无响应")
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
            try {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    ?: throw IOException("无法取得文件名")
                require(name.endsWith(".txt", ignoreCase = true)) { "仅支持 TXT 文件" }
                readable(uri)
                val hadGrant = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                resolver.takePersistableUriPermission(uri, read)
                newGrant = !hadGrant
                val title = name.dropLast(4).trim().ifBlank { name }
                val row = books.add(Book(uri.toString(), title, System.currentTimeMillis()))
                newGrant = false
                if (row == -1L) duplicate++ else added++
            } catch (error: Exception) {
                failed++
                if (firstError.isEmpty()) firstError = when (error) {
                    is SecurityException -> "无法取得读取授权"
                    is FileNotFoundException -> "文件不存在"
                    else -> error.localizedMessage ?: "无法读取文件"
                }
            } finally {
                if (newGrant) release(uri)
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
        release(Uri.parse(book.uri))
    }
}

