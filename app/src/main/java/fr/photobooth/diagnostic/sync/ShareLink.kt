package fr.photobooth.diagnostic.sync

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Pure local capability; the server receives only its SHA-256 hash. */
internal object ShareLink {
    fun hex(bytes:ByteArray)=bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun token(secret:ByteArray,url:String,device:String,event:String,session:String):String {
        require(secret.size==32)
        val input=SyncProtocol.url(url)+SyncProtocol.path(device,event,session)
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret,"HmacSHA256"))
        return hex(mac.doFinal(input.toByteArray(Charsets.UTF_8)))
    }
    fun hash(token:String):String {
        require(token.matches(Regex("[0-9a-f]{64}")))
        return hex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.US_ASCII)))
    }
}
