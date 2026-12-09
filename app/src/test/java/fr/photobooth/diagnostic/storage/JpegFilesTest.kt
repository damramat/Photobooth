package fr.photobooth.diagnostic.storage

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class JpegFilesTest {
    // Minimal envelope for the byte-preservation layer; full decode is Android's job.
    private val payload = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0x12, 0x34, 0xff.toByte(), 0xd9.toByte())
    @Test fun exactBytesAndUniqueNames() {
        val dir = Files.createTempDirectory("photobooth-test").toFile()
        try {
            val a = JpegFiles.save(dir, "IMG_1234.JPG", payload, payload.size.toLong())
            val b = JpegFiles.save(dir, "IMG_1234.JPG", payload, payload.size.toLong())
            assertNotEquals(a.file, b.file)
            assertArrayEquals(payload, a.file.readBytes())
            assertEquals(JpegFiles.sha256(payload), JpegFiles.sha256(a.file))
            assertEquals(a.sha, b.sha)
            assertEquals(2, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }
    @Test fun rejectsIncompleteOrWrongSize() {
        val dir = Files.createTempDirectory("photobooth-test").toFile()
        try {
            assertTrue(runCatching { JpegFiles.save(dir, "truncated.jpg", payload.copyOf(4), null) }.isFailure)
            assertTrue(runCatching { JpegFiles.save(dir, "wrong.jpg", payload, 100) }.isFailure)
            assertTrue(runCatching { JpegFiles.save(dir, "invalid.jpg", byteArrayOf(1,2,3,4), null) }.isFailure)
            assertEquals(0, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }
}
