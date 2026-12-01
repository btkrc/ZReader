/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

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
    @Test fun recentOrderChangesOnlyOnImportAndOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "recent-${UUID.randomUUID()}.db"
        val first = Book("content://books/first", "第一本", 17)
        val second = Book("content://books/second", "第二本", 17)
        val third = Book("content://books/third", "第三本", 17)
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
                for (book in listOf(first, second, third)) dao.addImported(book)
                assertEquals(listOf(third.uri, second.uri, first.uri), dao.list().map { it.uri })
                assertNull(dao.lastRead())
                dao.markOpened(first.uri)
                dao.saveReading(second.uri, 123, 12, "自动", "")
                dao.rename(third.uri, "调整书名")
                assertEquals(-1L, dao.addImported(second))
            }
            withDatabase { db ->
                assertEquals(listOf(first.uri, third.uri, second.uri), db.books().list().map { it.uri })
                assertEquals(123L, db.books().find(second.uri)?.position)
                assertEquals(first.uri, db.books().lastRead()?.uri)
                assertEquals(0L, db.books().lastRead()?.position)
                db.books().markOpened(third.uri)
                db.books().remove(third.uri)
                assertNull(db.books().lastRead())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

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
                .addMigrations(ShelfDatabase.MIGRATION_1_2, ShelfDatabase.MIGRATION_2_3,
                    ShelfDatabase.MIGRATION_3_4, ShelfDatabase.MIGRATION_4_5, ShelfDatabase.MIGRATION_5_6,
                    ShelfDatabase.MIGRATION_6_7, ShelfDatabase.MIGRATION_7_8).build()
            try {
                assertEquals(Book(uri, "旧书架记录", 17, 42, shelfOrder = 17), migrated.books().find(uri))
                assertEquals(uri, migrated.books().lastRead()?.uri)
                assertEquals(uri, migrated.backup().identities().single().bookUri)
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
