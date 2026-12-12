package fr.photobooth.diagnostic.sync

import android.content.Context
import java.util.UUID

internal class SyncSettings(context:Context) {
    private val prefs=context.applicationContext.getSharedPreferences("sync_v010",Context.MODE_PRIVATE)
    private val receipts=context.applicationContext.getSharedPreferences("sync_receipts_v011",Context.MODE_PRIVATE)
    private val deleted=context.applicationContext.getSharedPreferences("sync_deleted_v0112",Context.MODE_PRIVATE)
    private val revoked=context.applicationContext.getSharedPreferences("sync_revoked_v0112",Context.MODE_PRIVATE)
    companion object { private val lock=Any() }
    data class Config(val url:String,val key:String,val enabled:Boolean,val events:Set<String>,val device:String) {
        fun configured()=url.isNotBlank() && SyncProtocol.validKey(key)
    }
    fun get():Config = synchronized(lock) {
        val device=prefs.getString("device",null) ?: UUID.randomUUID().toString().also { check(prefs.edit().putString("device",it).commit()) }
        Config(prefs.getString("url","").orEmpty(),prefs.getString("key","").orEmpty(),prefs.getBoolean("enabled",false),prefs.getStringSet("events",emptySet()).orEmpty().toSet(),device)
    }
    /** On URL changes, previous opt-ins never implicitly apply to a new destination. */
    fun save(rawUrl:String,rawKey:String,enabled:Boolean,eventId:String,eventEnabled:Boolean) = synchronized(lock) {
        val old=get(); val url=if(rawUrl.isBlank()) "" else SyncProtocol.url(rawUrl); val key=rawKey.trim()
        require(key.isBlank() || SyncProtocol.validKey(key)) { "Clé de 32 à 128 caractères (lettres, chiffres, _ ou -)" }
        require(!enabled || (url.isNotBlank() && SyncProtocol.validKey(key))) { "Configurez le serveur et sa clé avant d’activer" }
        require(SyncProtocol.event(eventId))
        val selected=(if(old.url==url) old.events else emptySet()).toMutableSet()
        if(eventEnabled) selected.add(eventId) else selected.remove(eventId)
        check(prefs.edit().putString("url",url).putString("key",key).putBoolean("enabled",enabled).putStringSet("events",selected).commit()) { "Réglages non enregistrés" }
    }
    fun shareToken(c:Config,event:String,id:String):String = synchronized(lock) {
        val saved=prefs.getString("share_secret_v011",null)
        val secret=if(saved==null) ByteArray(32).also {
            java.security.SecureRandom().nextBytes(it)
            check(prefs.edit().putString("share_secret_v011",ShareLink.hex(it)).commit()) { "Secret de partage non enregistré" }
        } else {
            require(saved.matches(Regex("[0-9a-f]{64}")))
            ByteArray(32) { i -> saved.substring(i*2,i*2+2).toInt(16).toByte() }
        }
        ShareLink.token(secret,c.url,c.device,event,id)
    }
    fun shareUrl(c:Config,event:String,id:String):String? =
        if(c.enabled && c.configured() && event in c.events && !removed(c,event,id) && !revoked.getBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),false)) c.url+"/s#"+shareToken(c,event,id) else null
    fun sent(c:Config,event:String,id:String)=receipts.getBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),false)
    fun mark(c:Config,event:String,id:String) { check(receipts.edit().putBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),true).commit()) { "Accusé de réception local non enregistré" } }
    fun removed(c:Config,event:String,id:String)=deleted.getBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),false)
    fun markRemoved(c:Config,event:String,id:String) { check(deleted.edit().putBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),true).commit()) }
    fun markRevoked(c:Config,event:String,id:String) { check(revoked.edit().putBoolean(SyncProtocol.receiptKey(c.url,c.device,event,id),true).commit()) }
    fun clearReceipts() { check(receipts.edit().clear().commit()) }
}
