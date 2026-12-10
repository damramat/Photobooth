package fr.photobooth.diagnostic.sync

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Pure JVM rules; no Android or network dependency. */
internal object SyncProtocol {
    const val MAX_BYTES = 64L * 1024 * 1024
    val roles = listOf("photo1", "photo2", "photo3", "montage")
    fun url(raw: String): String {
        val u = URI(raw.trim())
        require(u.scheme.equals("https", true) && u.host != null && u.userInfo == null && u.query == null && u.fragment == null && (u.path.isNullOrEmpty() || u.path == "/") && (u.port == -1 || u.port in 1..65535)) { "Adresse HTTPS du serveur uniquement, sans chemin" }
        return URI("https", null, u.host.lowercase(java.util.Locale.ROOT), if(u.port == 443) -1 else u.port, null, null, null).toASCIIString()
    }
    fun validKey(value:String) = value.matches(Regex("[A-Za-z0-9_-]{32,128}"))
    fun uuid(value:String) = runCatching { UUID.fromString(value).toString()==value }.getOrDefault(false)
    fun event(value:String) = value=="initial" || uuid(value)
    fun path(device:String,event:String,session:String):String {
        require(uuid(device) && event(event) && uuid(session)); return "/api/v1/devices/$device/events/$event/sessions/$session"
    }
    fun receiptKey(url:String,device:String,event:String,session:String):String {
        val d=MessageDigest.getInstance("SHA-256").digest((url+path(device,event,session)).toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun files(root:File, id:String, names:List<String>):List<File>? {
        if(!uuid(id) || names.size!=3 || names.distinct().size!=3 || names.any { it.isBlank() || it!=File(it).name || it.contains('\\') || !it.endsWith(".jpg",true) }) return null
        val paths=names.map { File(File(root,"photos"),it) }+File(File(root,"montages"),"$id.jpg")
        return paths.takeIf { files -> files.all { it.isFile && it.length() in 4..MAX_BYTES } }
    }
    fun retryMillis(attempt:Int):Long = (5000L * (1L shl attempt.coerceIn(0,6))).coerceAtMost(300000L)
}
