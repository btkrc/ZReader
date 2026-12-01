/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.data

import androidx.room.*

@Entity(tableName = "book_ids", foreignKeys = [ForeignKey(entity = Book::class,
    parentColumns = ["uri"], childColumns = ["bookUri"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bookUri")])
data class BookIdentity(@PrimaryKey val id: String, val bookUri: String, val canonical: Boolean = true)

@Entity(tableName = "restore_commits")
data class RestoreCommit(@PrimaryKey val id: String)

@Dao
interface BackupDao {
    @Query("SELECT COUNT(*) FROM books") fun bookCount(): Long
    @Query("SELECT COUNT(*) FROM bookmarks") fun markCount(): Long
    @Query("SELECT COUNT(*) FROM book_ids") fun identityCount(): Long
    @Query("""SELECT (SELECT COALESCE(SUM(length(CAST(title AS BLOB)) + length(CAST(author AS BLOB)) +
        length(CAST(chapterRule AS BLOB))), 0) FROM books) +
        (SELECT COALESCE(SUM(length(CAST(excerpt AS BLOB))), 0) FROM bookmarks)""")
    fun textBytes(): Long
    @Query("SELECT * FROM book_ids ORDER BY id") fun identities(): List<BookIdentity>
    @Insert fun identify(value: BookIdentity)
    @Insert fun insertIdentities(values: List<BookIdentity>)
    @Insert fun insertBooks(values: List<Book>)
    @Query("SELECT * FROM bookmarks ORDER BY bookUri, position") fun bookmarks(): List<Bookmark>
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun insertBookmark(value: Bookmark): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun insertBookmarks(values: List<Bookmark>)
    @Insert fun commit(value: RestoreCommit)
    @Query("SELECT EXISTS(SELECT 1 FROM restore_commits WHERE id=:id)") fun committed(id: String): Boolean
    @Query("DELETE FROM restore_commits") fun clearCommits()
    @Query("UPDATE books SET digest=:digest, byteSize=:size WHERE uri=:key AND sourceUri IS :source")
    fun fingerprint(key: String, source: String?, digest: String, size: Long): Int
}
