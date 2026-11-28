package com.zkryn.reader

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.data.Bookmark
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfDatabase
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ShelfDatabaseTest {
    @Test
    fun migrationPreservesVersionOneBooks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-${UUID.randomUUID()}.db"
        val uri = "content://books/old"
        try {
            context.openOrCreateDatabase(name, 0, null).use { legacy ->
                legacy.execSQL("CREATE TABLE books (uri TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, importedAt INTEGER NOT NULL, progress INTEGER NOT NULL)")
                legacy.execSQL("INSERT INTO books (uri, title, importedAt, progress) VALUES (?, ?, ?, ?)",
                    arrayOf<Any>(uri, "旧书架记录", 17, 42))
                legacy.version = 1
            }
            val migrated = Room.databaseBuilder(context, ShelfDatabase::class.java, name)
                .addMigrations(ShelfDatabase.MIGRATION_1_2, ShelfDatabase.MIGRATION_2_3, ShelfDatabase.MIGRATION_3_4).build()
            try {
                assertEquals(Book(uri, "旧书架记录", 17, 42), migrated.books().find(uri))
                runBlocking {
                    val bookmark = Bookmark(uri, 60, "测试正文")
                    migrated.bookmarks().add(bookmark)
                    migrated.bookmarks().add(bookmark)
                    assertEquals(listOf(bookmark), migrated.bookmarks().list(uri).first())
                    migrated.bookmarks().remove(bookmark)
                    assertTrue(migrated.bookmarks().list(uri).first().isEmpty())
                    migrated.bookmarks().add(bookmark)
                    migrated.books().remove(uri)
                    assertTrue(migrated.bookmarks().list(uri).first().isEmpty())
                }
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun duplicateRenameReopenAndRemove() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}.db"
        val first = Book("content://books/1", "原名", 1, 42)
        val second = Book("content://books/2", "原名", 2)
        fun withDatabase(block: (ShelfDatabase) -> Unit) {
            val db = Room.databaseBuilder(context, ShelfDatabase::class.java, name).build()
            try {
                block(db)
            } finally {
                db.close()
            }
        }
        try {
            withDatabase { db ->
                val dao = db.books()
                dao.add(first)
                dao.rename(first.uri, "新书名")
                assertEquals(-1L, dao.add(first))
                dao.add(second)
            }
            withDatabase { db ->
                val dao = db.books()
                assertEquals(listOf(second, first.copy(title = "新书名")), dao.list())
                dao.remove(first.uri)
                assertEquals(listOf(second), dao.list())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
