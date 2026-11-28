package com.zkryn.reader.data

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
    val coverFile: String? = null
)

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY importedAt DESC, uri")
    fun list(): List<Book>

    @Query("SELECT * FROM books WHERE uri = :uri")
    fun find(uri: String): Book?

    @Query("UPDATE books SET position = :offset, progress = :percent, encoding = :encoding, chapterRule = :rule WHERE uri = :uri")
    fun saveReading(uri: String, offset: Long, percent: Int, encoding: String, rule: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun add(book: Book): Long

    @Query("UPDATE books SET title = :title WHERE uri = :uri")
    fun rename(uri: String, title: String)

    @Query("DELETE FROM books WHERE uri = :uri")
    fun remove(uri: String)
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

@Database(entities = [Book::class, Bookmark::class], version = 4, exportSchema = false)
abstract class ShelfDatabase : RoomDatabase() {
    companion object {
        fun open(context: android.content.Context): ShelfDatabase =
            Room.databaseBuilder(context, ShelfDatabase::class.java, "shelf.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()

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

    abstract fun books(): BookDao
    abstract fun bookmarks(): BookmarkDao
}
