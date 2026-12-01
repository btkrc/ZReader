/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupZipTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun knownFullDigestAndRoundTrip() {
        val manifest = temp.newFile().apply { writeText("abc") }
        val digest = manifest.inputStream().use { it.transfer(3) }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest.sha)
        val zip = temp.newFile()
        BackupZip.pack(zip, mapOf("manifest.json" to manifest, "data.json" to manifest,
            "images/" + digest.sha to manifest)) {}
        val dest = temp.newFolder()
        val entries = BackupZip.unpack(zip, dest) {}
        assertEquals(3, entries.size)
        assertEquals(digest, entries.getValue("data.json"))
        assertEquals("abc", File(dest, "background").readText())
    }
    @Test fun contradictoryLocalHeaderRejected() {
        val data = temp.newFile().apply { writeText("{}") }
        val zip = temp.newFile()
        BackupZip.pack(zip, mapOf("manifest.json" to data, "data.json" to data)) {}
        RandomAccessFile(zip, "rw").use { it.seek(30); it.writeByte(65) }
        assertTrue(runCatching { BackupZip.unpack(zip, temp.newFolder()) {} }.isFailure)
    }

    @Test fun traversalEntryRejectedBeforeExtraction() {
        val root = temp.newFolder()
        val destination = File(root, "restore").apply { mkdir() }
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { archive ->
            for (name in listOf("manifest.json", "data.json", "../outside")) {
                archive.putNextEntry(ZipEntry(name))
                archive.write(byteArrayOf(1))
                archive.closeEntry()
            }
        }

        assertThrows(IOException::class.java) { BackupZip.unpack(zip, destination) {} }
        assertFalse(File(root, "outside").exists())
        assertTrue(destination.listFiles().orEmpty().isEmpty())
    }

    @Test fun compressedDataOverDeclaredLimitRejectedBeforeExtraction() {
        val destination = temp.newFolder()
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { archive ->
            archive.putNextEntry(ZipEntry("manifest.json"))
            archive.write(byteArrayOf(1))
            archive.closeEntry()
            archive.putNextEntry(ZipEntry("data.json"))
            val block = ByteArray(64 * 1024)
            repeat(24 * MIB / block.size) { archive.write(block) }
            archive.write(0)
            archive.closeEntry()
        }

        assertTrue(zip.length() < MIB)
        assertThrows(IllegalArgumentException::class.java) { BackupZip.unpack(zip, destination) {} }
        assertTrue(destination.listFiles().orEmpty().isEmpty())
    }
}
