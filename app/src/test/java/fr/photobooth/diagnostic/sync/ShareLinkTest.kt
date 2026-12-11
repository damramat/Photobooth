package fr.photobooth.diagnostic.sync
import org.junit.Test
import org.junit.Assert.*
class ShareLinkTest {
    private val secret=ByteArray(32){it.toByte()}
    private val device="11111111-1111-4111-8111-111111111111"
    private val id="22222222-2222-4222-8222-222222222222"
    private val host="https://photobooth.example.fr"
    @Test fun stableAcrossRestart() {
        val first=ShareLink.token(secret,host,device,"initial",id)
        assertEquals(first,ShareLink.token(secret.copyOf(),host+"/",device,"initial",id))
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertEquals("4d094fb0f56255a5ebc7a62627665e495ef14c4f9996c7eab19fa6c87297bd0b",first)
        assertEquals("80e335e971d0afef92d480cb6f665b34843a606a5803ed35b456775299c04090",ShareLink.hash(first))
    }
    @Test fun scopedToServerDeviceEventSessionAndSecret() {
        val first=ShareLink.token(secret,host,device,"initial",id)
        assertNotEquals(first,ShareLink.token(secret,"https://other.example.fr",device,"initial",id))
        assertNotEquals(first,ShareLink.token(secret,host,id,"initial",id))
        assertNotEquals(first,ShareLink.token(secret,host,device,device,id))
        assertNotEquals(first,ShareLink.token(secret,host,device,"initial",device))
        assertNotEquals(first,ShareLink.token(ByteArray(32),host,device,"initial",id))
    }
    @Test fun invalidInputRefused() {
        assertTrue(runCatching { ShareLink.hash("../") }.isFailure)
        assertTrue(runCatching { ShareLink.token(ByteArray(31),host,device,"initial",id) }.isFailure)
        assertTrue(runCatching { ShareLink.token(secret,host,device,"../",id) }.isFailure)
    }
}
