package fr.photobooth.diagnostic.event

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipInputStream

class EventProfileTest {
    @Test fun initialRetainsLegacyNames() {
        assertEquals("guest_settings",EventProfile.key("guest_settings",EventProfile.INITIAL))
        assertEquals("montage_templates",EventProfile.key("montage_templates",EventProfile.INITIAL))
        assertEquals("guest_background_HOME",EventProfile.key("guest_background_HOME",EventProfile.INITIAL))
    }
    @Test fun independentNamespaces() {
        val a=UUID.randomUUID().toString(); val b=UUID.randomUUID().toString()
        for(base in listOf("guest_settings","montage_templates","guest_background_HOME","guest_background_REVIEW","guest_background_RESULT")) {
            assertTrue(EventProfile.key(base,a)!=EventProfile.key(base,b))
            assertTrue(EventProfile.key(base,a)!=EventProfile.key(base,EventProfile.INITIAL))
        }
    }
    @Test fun rejectsUnsafeIdsAndEmptyNames() {
        assertFalse(EventProfile.valid("../../photos")); assertFalse(EventProfile.valid("not-a-uuid"))
        assertTrue(runCatching { EventProfile.key("x","../x") }.isFailure)
        assertTrue(runCatching { EventProfile.name("   ") }.isFailure)
        assertTrue(runCatching { EventProfile.name("x".repeat(81)) }.isFailure)
        assertEquals("Mariage A",EventProfile.name(" Mariage A "))
    }
    @Test fun archivePreservesOriginalBytes() {
        val root=Files.createTempDirectory("booth-test").toFile()
        try {
            val a=root.resolve("original.jpg").apply { writeBytes(ByteArray(8192) { (it%253).toByte() }) }
            val b=root.resolve("montage.jpg").apply { writeBytes(byteArrayOf(1,2,3,4)) }
            val bytes=ByteArrayOutputStream(); EventArchive.write(bytes,listOf(EventArchive.Entry("photos/a.jpg",a),EventArchive.Entry("planches/b.jpg",b)))
            val result=mutableMapOf<String,ByteArray>()
            ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
                while(true) { val entry=zip.nextEntry ?: break; result[entry.name]=zip.readBytes(); zip.closeEntry() }
            }
            assertEquals(2,result.size); assertTrue(a.readBytes().contentEquals(result.getValue("photos/a.jpg"))); assertTrue(b.readBytes().contentEquals(result.getValue("planches/b.jpg")))
        } finally { root.deleteRecursively() }
    }
    @Test fun archiveRejectsUnsafeOrDuplicatePaths() {
        val f=Files.createTempFile("booth-test",".jpg").toFile()
        try {
            assertTrue(runCatching { EventArchive.write(ByteArrayOutputStream(),listOf(EventArchive.Entry("../a.jpg",f))) }.isFailure)
            assertTrue(runCatching { EventArchive.write(ByteArrayOutputStream(),listOf(EventArchive.Entry("/a.jpg",f))) }.isFailure)
            assertTrue(runCatching { EventArchive.write(ByteArrayOutputStream(),List(2) { EventArchive.Entry("photos/a.jpg",f) }) }.isFailure)
        } finally { f.delete() }
    }
}
