package fr.photobooth.diagnostic.sync
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class SyncProtocolTest {
    private val id=UUID.randomUUID().toString()
    private val device=UUID.randomUUID().toString()
    @Test fun canonicalHttps() { assertEquals("https://photos.example.fr",SyncProtocol.url(" HTTPS://Photos.EXAMPLE.fr:443/ ")); assertEquals("https://example.fr:8443",SyncProtocol.url("https://example.fr:8443")) }
    @Test fun rejectUnsafeEndpoints() {
        listOf("http://example.fr","https://foo@example.fr","https://example.fr/api","https://example.fr?x=1","https://example.fr#x","https://example.fr:99999","not-an-address").forEach { assertTrue(it,runCatching { SyncProtocol.url(it) }.isFailure) }
    }
    @Test fun keyFormat() { assertTrue(SyncProtocol.validKey("a".repeat(32))); assertFalse(SyncProtocol.validKey("1234")); assertFalse(SyncProtocol.validKey("a".repeat(32)+" ")) }
    @Test fun safePath() { assertEquals("/api/v1/devices/$device/events/initial/sessions/$id",SyncProtocol.path(device,"initial",id)); assertTrue(runCatching { SyncProtocol.path(device,"../../",id) }.isFailure) }
    @Test fun receiptsScopedToDestinationAndEvent() {
        val a=SyncProtocol.receiptKey("https://one.fr",device,"initial",id)
        assertEquals(64,a.length); assertEquals(a,SyncProtocol.receiptKey("https://one.fr",device,"initial",id)); assertNotEquals(a,SyncProtocol.receiptKey("https://two.fr",device,"initial",id)); assertNotEquals(a,SyncProtocol.receiptKey("https://one.fr",device,UUID.randomUUID().toString(),id))
    }
    @Test fun queueRequiresFourFiles() {
        val root=kotlin.io.path.createTempDirectory().toFile()
        try {
            val photos=File(root,"photos").apply { mkdir() }; val montages=File(root,"montages").apply { mkdir() }
            val names=listOf("1.jpg","2.jpg","3.jpg"); names.forEach { File(photos,it).writeBytes(byteArrayOf(1,2,3,4)) }
            assertNull(SyncProtocol.files(root,id,names)); val m=File(montages,"$id.jpg"); m.writeBytes(byteArrayOf(1,2,3,4))
            assertEquals(names+"$id.jpg",SyncProtocol.files(root,id,names)?.map { it.name })
            assertNull(SyncProtocol.files(root,id,names.take(2))); assertNull(SyncProtocol.files(root,id,listOf("1.jpg","1.jpg","3.jpg"))); assertNull(SyncProtocol.files(root,id,listOf("../1.jpg","2.jpg","3.jpg")))
            m.delete(); assertNull(SyncProtocol.files(root,id,names))
        } finally { root.deleteRecursively() }
    }
    @Test fun boundedBackoff() { assertEquals(5000L,SyncProtocol.retryMillis(0)); assertEquals(10000L,SyncProtocol.retryMillis(1)); assertEquals(300000L,SyncProtocol.retryMillis(100)); assertTrue((0..10).zipWithNext().all { (a,b)->SyncProtocol.retryMillis(a)<=SyncProtocol.retryMillis(b) }) }
}
