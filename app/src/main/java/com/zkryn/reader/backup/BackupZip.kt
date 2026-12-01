/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import java.io.*
import java.security.MessageDigest
import java.util.zip.*

internal const val MIB = 1024 * 1024
internal val digestPattern = Regex("[0-9a-f]{64}")
internal data class Payload(val size: Long, val sha: String, val crc: Long)

internal fun InputStream.transfer(limit: Long, out: OutputStream? = null, checkpoint: () -> Unit = {},
    onBytes: (Int) -> Unit = {}): Payload {
    val hash = MessageDigest.getInstance("SHA-256")
    val crc = CRC32()
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    while (true) {
        checkpoint()
        val n = read(buffer)
        if (n < 0) break
        onBytes(n)
        count = Math.addExact(count, n.toLong())
        require(count <= limit)
        out?.write(buffer, 0, n)
        hash.update(buffer, 0, n)
        crc.update(buffer, 0, n)
    }
    return Payload(count, hash.digest().joinToString("") { "%02x".format(it) }, crc.value)
}

internal object BackupZip {
    private fun limit(name: String): Long = when {
        name == "manifest.json" -> 65536L
        name == "data.json" -> 24L * MIB
        name.startsWith("images/") && digestPattern.matches(name.substringAfter('/')) -> 32L * MIB
        else -> throw IOException("未知归档条目")
    }

    private fun RandomAccessFile.u16() = java.lang.Short.reverseBytes(readShort()).toInt() and 65535
    private fun RandomAccessFile.u32() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL

    private fun RandomAccessFile.extra(length: Int) {
        val end = filePointer + length
        while (filePointer < end) {
            require(end - filePointer >= 4)
            val type = u16()
            val bytes = u16()
            require(type !in setOf(1, 0x7075, 0x9901) && filePointer + bytes <= end)
            seek(filePointer + bytes)
        }
    }

    // 先验证中央目录和本地头的对应关系，才允许 ZipFile 分配索引或解压。
    private fun inspect(file: File): List<String> = RandomAccessFile(file, "r").use { f ->
        require(f.length() in 22..64L * MIB)
        f.seek(f.length() - 22)
        require(f.u32() == 0x06054b50L && f.u16() == 0 && f.u16() == 0)
        val count = f.u16()
        require(count in 2..3 && count == f.u16())
        val directorySize = f.u32()
        val directory = f.u32()
        require(directory + directorySize == f.length() - 22 && f.u16() == 0)
        f.seek(directory)
        val names = mutableSetOf<String>()
        val sections = mutableListOf<LongRange>()
        repeat(count) {
            require(f.u32() == 0x02014b50L)
            f.skipBytes(4)
            val flags = f.u16()
            require(flags and 0x808.inv() == 0)
            val method = f.u16()
            require(method == 0 || method == 8)
            f.skipBytes(4)
            val crc = f.u32()
            val compressed = f.u32()
            val size = f.u32()
            val n = f.u16()
            val extra = f.u16()
            val comment = f.u16()
            require(f.u16() == 0 && n in 1..80)
            f.skipBytes(6)
            val local = f.u32()
            val nameBytes = ByteArray(n).also(f::readFully)
            val name = String(nameBytes, Charsets.US_ASCII)
            require(names.add(name) && size <= limit(name))
            if (name.startsWith("images/")) require(method == 0)
            if (method == 0) require(size == compressed)
            f.extra(extra)
            val next = f.filePointer + comment
            require(next <= directory + directorySize && local < directory)
            f.seek(local)
            require(f.u32() == 0x04034b50L)
            f.skipBytes(2)
            require(f.u16() == flags && f.u16() == method)
            f.skipBytes(4)
            val localValues = listOf(f.u32(), f.u32(), f.u32())
            val expected = listOf(crc, compressed, size)
            val descriptor = flags and 8 != 0
            require(localValues == expected || descriptor && localValues.all { it == 0L })
            require(f.u16() == n)
            val localExtra = f.u16()
            require(ByteArray(n).also(f::readFully).contentEquals(nameBytes))
            f.extra(localExtra)
            val end = f.filePointer + compressed
            require(end <= directory)
            f.seek(end)
            if (descriptor) {
                val first = f.u32()
                require((if (first == 0x08074b50L) f.u32() else first) == crc)
                require(f.u32() == compressed && f.u32() == size)
            }
            sections.add(local until f.filePointer)
            f.seek(next)
        }
        require(f.filePointer == directory + directorySize)
        var end = 0L
        for (section in sections.sortedBy { it.first }) {
            require(section.first == end)
            end = section.last + 1
        }
        require(end == directory && names.containsAll(listOf("manifest.json", "data.json")))
        names.toList()
    }

    fun unpack(zip: File, folder: File, checkpoint: () -> Unit): Map<String, Payload> {
        val names = inspect(zip)
        return ZipFile(zip).use { archive ->
            names.associateWith { name ->
                val entry = requireNotNull(archive.getEntry(name))
                val output = File(folder, if (name.startsWith("images/")) "background" else name)
                val value = output.outputStream().use { sink ->
                    archive.getInputStream(entry).use { it.transfer(entry.size, sink, checkpoint) }
                }
                require(value.size == entry.size && value.crc == entry.crc)
                value
            }
        }
    }

    fun pack(zip: File, files: Map<String, File>, checkpoint: () -> Unit) {
        ZipOutputStream(zip.outputStream().buffered()).use { output ->
            for ((name, file) in files) {
                val entry = ZipEntry(name)
                if (name.startsWith("images/")) {
                    val info = file.inputStream().use { it.transfer(limit(name), checkpoint = checkpoint) }
                    entry.method = ZipEntry.STORED
                    entry.size = info.size
                    entry.crc = info.crc
                }
                output.putNextEntry(entry)
                file.inputStream().use { it.transfer(limit(name), output, checkpoint) }
                output.closeEntry()
            }
        }
    }
}
