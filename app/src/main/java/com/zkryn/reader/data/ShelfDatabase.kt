/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.data

import android.net.Uri
import androidx.room.*

@Entity(tableName = "books")
data class Book(
    @PrimaryKey val uri: String,
    val title: String,
    val importedAt: Long,
    val progress: Int = 0,
    @ColumnInfo(defaultValue = "0") val position: Long = 0,
    @ColumnInfo(defaultValue = "'自动'") val encoding: String = "自动",
    @ColumnInfo(defaultValue = "''") val chapterRule: String = "",
    @ColumnInfo(defaultValue = "'TXT'") val format: String = "TXT",
    @ColumnInfo(defaultValue = "''") val author: String = "",
    val coverFile: String? = null,
    @ColumnInfo(defaultValue = "0") val shelfOrder: Long = 0,
    val sourceUri: String? = null,
    val digest: String? = null,
    val byteSize: Long? = null
) {
    val fileUri: Uri? get() = (sourceUri ?: uri.takeUnless { it.startsWith("pending:") })?.let(Uri::parse)
}

@Entity(tableName = "last_read_book")
data class LastReadBook(val uri: String, @PrimaryKey val id: Int = 0)

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY shelfOrder DESC, importedAt DESC, uri")
    fun list(): List<Book>

    @Query("SELECT * FROM books WHERE uri = :uri")
    fun find(uri: String): Book?

    @Query("SELECT books.* FROM last_read_book JOIN books ON books.uri = last_read_book.uri WHERE last_read_book.id = 0")
    fun lastRead(): Book?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun storeLastRead(book: LastReadBook)

    @Transaction
    fun markOpened(uri: String) {
        moveToTop(uri)
        storeLastRead(LastReadBook(uri))
    }

    @Query("UPDATE books SET position = :offset, progress = :percent, encoding = :encoding, chapterRule = :rule WHERE uri = :uri")
    fun saveReading(uri: String, offset: Long, percent: Int, encoding: String, rule: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertRow(book: Book): Long

    @Transaction
    fun addWithId(book: Book, id: String): Long {
        val row = insertRow(book)
        if (row != -1L) addIdentity(BookIdentity(id, book.uri))
        return row
    }

    @Transaction
    fun add(book: Book): Long = addWithId(book, java.util.UUID.randomUUID().toString())

    @Insert fun addIdentity(value: BookIdentity)

    @Transaction
    fun addImported(book: Book): Long {
        val row = add(book)
        if (row != -1L) moveToTop(book.uri)
        return row
    }

    @Query("UPDATE books SET shelfOrder = (SELECT COALESCE(MAX(shelfOrder), 0) + 1 FROM books) WHERE uri = :uri")
    fun moveToTop(uri: String)

    @Query("UPDATE books SET title = :title WHERE uri = :uri")
    fun rename(uri: String, title: String)

    @Query("UPDATE books SET sourceUri = :sourceUri WHERE uri = :uri")
    fun relink(uri: String, sourceUri: String?): Int

    @Query("UPDATE books SET coverFile = :file WHERE uri = :key AND coverFile IS NULL")
    fun attachCover(key: String, file: String): Int

    @Query("DELETE FROM books WHERE uri = :uri")
    fun deleteBook(uri: String)

    @Query("DELETE FROM last_read_book WHERE uri = :uri")
    fun deleteLastRead(uri: String)

    @Transaction
    fun remove(uri: String) {
        deleteBook(uri)
        deleteLastRead(uri)
    }
}

@Entity(
    tableName = "bookmarks", primaryKeys = ["bookUri", "position"],
    foreignKeys = [ForeignKey(entity = Book::class, parentColumns = ["uri"],
        childColumns = ["bookUri"], onDelete = ForeignKey.CASCADE)]
)
data class Bookmark(val bookUri: String, val position: Long, val excerpt: String)

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE bookUri = :uri ORDER BY position")
    fun list(uri: String): kotlinx.coroutines.flow.Flow<List<Bookmark>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(bookmark: Bookmark)

    @Delete
    suspend fun remove(bookmark: Bookmark)
}

@Database(entities = [Book::class, Bookmark::class, LastReadBook::class, BookIdentity::class, RestoreCommit::class], version = 8, exportSchema = false)
abstract class ShelfDatabase : RoomDatabase() {
    companion object {
        fun open(context: android.content.Context): ShelfDatabase =
            Room.databaseBuilder(context, ShelfDatabase::class.java, "shelf.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                    MIGRATION_6_7, MIGRATION_7_8).build()

        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN digest TEXT")
                db.execSQL("ALTER TABLE books ADD COLUMN byteSize INTEGER")
                db.execSQL("CREATE TABLE book_ids (id TEXT NOT NULL PRIMARY KEY, bookUri TEXT NOT NULL, canonical INTEGER NOT NULL, FOREIGN KEY(bookUri) REFERENCES books(uri) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_book_ids_bookUri ON book_ids(bookUri)")
                db.execSQL("CREATE TABLE restore_commits (id TEXT NOT NULL PRIMARY KEY)")
                db.query("SELECT uri FROM books").use { cursor ->
                    while (cursor.moveToNext()) db.execSQL("INSERT INTO book_ids VALUES(?, ?, 1)",
                        arrayOf(java.util.UUID.randomUUID().toString(), cursor.getString(0)))
                }
            }
        }

        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN sourceUri TEXT")
            }
        }

        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE last_read_book (uri TEXT NOT NULL, id INTEGER NOT NULL PRIMARY KEY)")
                // 旧书架只为有位置或进度的书籍恢复续读记录。
                db.execSQL("""
                    INSERT INTO last_read_book (uri, id)
                    SELECT uri, 0 FROM books WHERE position > 0 OR progress > 0
                    ORDER BY shelfOrder DESC, importedAt DESC, uri LIMIT 1
                """.trimIndent())
            }
        }

        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN shelfOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE books SET shelfOrder = importedAt")
            }
        }

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN format TEXT NOT NULL DEFAULT 'TXT'")
                db.execSQL("ALTER TABLE books ADD COLUMN author TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN coverFile TEXT")
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE bookmarks (
                        bookUri TEXT NOT NULL, position INTEGER NOT NULL, excerpt TEXT NOT NULL,
                        PRIMARY KEY(bookUri, position),
                        FOREIGN KEY(bookUri) REFERENCES books(uri) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN encoding TEXT NOT NULL DEFAULT '自动'")
                db.execSQL("ALTER TABLE books ADD COLUMN chapterRule TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    abstract fun backup(): BackupDao
    abstract fun books(): BookDao
    abstract fun bookmarks(): BookmarkDao
}
