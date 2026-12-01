/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.os.Debug
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.reader.EpubArchive
import com.zkryn.reader.reader.decodeEpubImage
import com.zkryn.reader.ui.bookshelf.decodeShelfBackground
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class ExtremeResourceTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest><item id="body" href="body.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="body"/></spine></package>"""

    private fun <T> measured(label: String, block: () -> T): T {
        val initial = Debug.getPss()
        val peak = AtomicLong(initial)
        val sampling = AtomicBoolean(true)
        val worker = thread(name = "audit-memory", isDaemon = true) {
            while (sampling.get()) {
                peak.accumulateAndGet(Debug.getPss(), ::maxOf)
                Thread.sleep(20)
            }
        }
        val start = android.os.SystemClock.elapsedRealtime()
        try { return block() } finally {
            sampling.set(false)
            worker.join()
            val end = Debug.getPss()
            println("RESOURCE_AUDIT $label elapsedMs=${android.os.SystemClock.elapsedRealtime() - start} pssKiB=$initial/${maxOf(peak.get(), end)}/$end")
        }
    }

    private fun fixture(packageXml: String = opf, body: String = "<html><body>正文</body></html>",
        resource: ByteArray? = null): File {
        val file = File.createTempFile("audit-epub-", ".epub", cache)
        ZipOutputStream(file.outputStream()).use { out ->
            val entries = linkedMapOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
                "book.opf" to packageXml.toByteArray(), "body.xhtml" to body.toByteArray()
            )
            if (resource != null) entries["image.png"] = resource
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    @Test fun deepOpfAndXhtmlAreRejectedBeforeDomTraversal() {
        val nested = "<n>".repeat(16_000) + "内容" + "</n>".repeat(16_000)
        for ((label, file) in listOf("opf" to fixture(opf.replace("<metadata/>", "<metadata>$nested</metadata>")),
            "xhtml" to fixture(body = "<html><body>$nested</body></html>"))) {
            try {
                val problem = measured("deep-$label") {
                    runCatching { EpubArchive.openLocal(file, file.length(), "audit").use { it.xml("body.xhtml") } }.exceptionOrNull()
                }
                assertTrue("$label 实际结果 ${problem?.javaClass?.simpleName ?: "接受"}", problem is UserMessage)
                assertEquals(R.string.epub_xml_depth, (problem as UserMessage).resource)
            } finally { file.delete() }
        }
    }

    @Test fun hugeImagesAreRejectedAndValidHighRatioImageIsSampled() {
        val huge = png(11_000, 9_500)
        val safe = png(4_000, 4_000)
        val file = File.createTempFile("audit-image-", ".png", cache)
        try {
            assertTrue(huge.size < 256 * 1024)
            file.writeBytes(huge)
            val result = measured("105mp-background") { runCatching { decodeShelfBackground(file) } }
            result.getOrNull()?.recycle()
            assertTrue("超限背景实际结果 ${result.exceptionOrNull()?.javaClass?.simpleName ?: "接受"}",
                result.exceptionOrNull() is UserMessage)
            assertEquals(R.string.image_pixel_limit, (result.exceptionOrNull() as UserMessage).resource)
            assertNull(measured("105mp-epub") { decodeEpubImage(huge, 1024) })
            file.writeBytes(safe)
            measured("16mp-background") { decodeShelfBackground(file) }.let {
                try { assertTrue(maxOf(it.width, it.height) <= 2048) } finally { it.recycle() }
            }
            measured("16mp-epub") { checkNotNull(decodeEpubImage(safe, 1024)) }.let {
                try { assertTrue(maxOf(it.width, it.height) <= 2048) } finally { it.recycle() }
            }
        } finally { file.delete() }
    }

    @Test fun excessiveZipCompressionIsRejected() {
        val file = fixture(resource = ByteArray(2 * 1024 * 1024))
        try {
            val failure = measured("zip-ratio") {
                assertThrows(UserMessage::class.java) { EpubArchive.openLocal(file, file.length(), "audit").close() }
            }
            assertEquals(R.string.epub_compression_limit, failure.resource)
        } finally { file.delete() }
    }

    private fun png(width: Int, height: Int): ByteArray {
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(width)
            writeInt(height)
            write(byteArrayOf(8, 0, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { stream ->
            val row = ByteArray(width + 1)
            repeat(height) { stream.write(row) }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { out ->
            out.writeLong(0x89504e470d0a1a0aUL.toLong())
            fun chunk(name: String, bytes: ByteArray) {
                val type = name.toByteArray(Charsets.US_ASCII)
                val crc = CRC32().apply { update(type); update(bytes) }
                out.writeInt(bytes.size)
                out.write(type)
                out.write(bytes)
                out.writeInt(crc.value.toInt())
            }
            chunk("IHDR", header.toByteArray())
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", byteArrayOf())
        }
        return png.toByteArray()
    }
}
