package fr.photobooth.diagnostic.sync

import android.content.Context
import fr.photobooth.diagnostic.event.EventStore
import fr.photobooth.diagnostic.session.SessionStore
import fr.photobooth.diagnostic.storage.JpegFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Queue is reconstructed from durable session indexes + JPEGs + receipts on every process start. */
internal class SyncWorker(context:Context,private val settings:SyncSettings,private val notify:(State)->Unit) {
    private val app=context.applicationContext
    private val sessions=SessionStore(app)
    private val events=EventStore(app)
    private val io=Executors.newSingleThreadScheduledExecutor { r -> Thread(r,"Photobooth-sync") }
    private val watchdog=Executors.newSingleThreadScheduledExecutor { r -> Thread(r,"Photobooth-sync-timeout") }
    @Volatile private var closed=false
    @Volatile private var pausedForCapture=false
    data class State(val message:String,val pending:Int=0,val sent:Int=0,val incomplete:Int=0,val removed:Int=0)
    @Volatile var state=State("Synchronisation en attente")
        private set
    private data class Job(val record:SessionStore.Record,val files:List<File>)
    private val retries=mutableMapOf<String,Pair<Int,Long>>()
    private var lastConfig:SyncSettings.Config?=null
    private fun publish(s:State) { state=s; if(!closed) notify(s) }
    fun start() { io.scheduleWithFixedDelay({ safeRun() },2,8,TimeUnit.SECONDS) }
    fun pauseForCapture(value:Boolean) { pausedForCapture=value }
    fun wake() { if(!closed) runCatching { io.execute { retries.clear(); safeRun() } } }
    fun test(done:(String)->Unit) { if(!closed) io.execute {
        val message=runCatching { val c=settings.get(); check(c.configured()) { "Serveur non configuré" }; SyncHttp(c.url,c.key,watchdog).health(); "Connexion au serveur OK" }.getOrElse { describe(it) }
        if(!closed) done(message)
    } }
    fun resetReceipts(done:(String)->Unit) { if(!closed) io.execute {
        val message=runCatching { settings.clearReceipts(); retries.clear(); "Accusés de réception effacés : nouvelle vérification au prochain envoi" }.getOrElse { "Impossible de réinitialiser" }
        if(!closed) done(message)
        safeRun()
    } }
    fun admin(event:String,session:String?=null,action:String?=null,json:JSONObject?=null,done:(JSONObject?,String?)->Unit) {
        val c=settings.get()
        if(!closed) io.execute {
            val result=runCatching {
                check(settings.get()==c && c.configured() && !pausedForCapture)
                require(SyncProtocol.event(event))
                val base="/api/v1/admin/devices/${c.device}/events/$event"
                val path=if(session==null) "$base/storage" else {
                    require(java.util.UUID.fromString(session).toString()==session)
                    "$base/sessions/$session"+(action?.let { "/$it" } ?: "")
                }
                require(action==null || action in listOf("revoke","delete"))
                val reply=SyncHttp(c.url,c.key,watchdog).admin(path,json)
                if(session!=null && reply.optString("status")=="deleted") settings.markRemoved(c,event,session)
                if(session!=null && reply.optString("status")=="revoked") settings.markRevoked(c,event,session)
                reply
            }
            if(!closed) done(result.getOrNull(),result.exceptionOrNull()?.let { describe(it) })
        }
    }
    private fun safeRun() { if(!closed) try { runOnce() } catch(e:Exception) { if(!closed) publish(State(describe(e),state.pending,state.sent,state.incomplete,state.removed)) } }
    private fun current(c:SyncSettings.Config,event:String)=!closed && !pausedForCapture && settings.get()==c && event in c.events
    private fun runOnce() {
        val c=settings.get(); if(c!=lastConfig) { retries.clear(); lastConfig=c }
        if(!c.configured() || !c.enabled) { publish(State("Synchronisation désactivée")); return }
        if(c.events.isEmpty()) { publish(State("Aucun événement autorisé")); return }
        val records=sessions.all().filter { it.eventId in c.events }
        val removed=records.count { settings.removed(c,it.eventId,it.id) }
        val eligible=records.filterNot { settings.removed(c,it.eventId,it.id) }
        val jobs=eligible.mapNotNull { r -> SyncProtocol.files(app.filesDir,r.id,r.photos)?.let { Job(r,it) } }
        val incomplete=eligible.size-jobs.size
        val waiting=jobs.filterNot { settings.sent(c,it.record.eventId,it.record.id) }.sortedBy { it.record.modified }
        val sent=jobs.size-waiting.size
        if(waiting.isEmpty()) { publish(State("À jour",0,sent,incomplete,removed)); return }
        if(pausedForCapture) { publish(State("Pause pendant la prise de vue",waiting.size,sent,incomplete,removed)); return }
        val now=android.os.SystemClock.elapsedRealtime()
        val job=waiting.firstOrNull { (retries[it.record.id]?.second ?: 0L)<=now }
        if(job==null) { publish(State("Nouvelle tentative automatique en attente",waiting.size,sent,incomplete,removed)); return }
        val r=job.record
        val http=SyncHttp(c.url,c.key,watchdog)
        val base=SyncProtocol.path(c.device,r.eventId,r.id)
        try {
            http.health()
            val assets=JSONArray()
            for((i,file) in job.files.withIndex()) {
                if(!current(c,r.eventId)) return
                val role=SyncProtocol.roles[i]; val sha=JpegFiles.sha256(file)
                if(!current(c,r.eventId)) return
                publish(State("Envoi ${i+1}/4 · ${role}",waiting.size,sent,incomplete,removed))
                http.put("$base/assets/$role",file,sha)
                assets.put(JSONObject().put("role",role).put("bytes",file.length()).put("sha256",sha))
            }
            if(!current(c,r.eventId)) return
            val eventName=events.all().firstOrNull { it.id==r.eventId }?.name ?: r.eventId
            http.complete("$base/complete",JSONObject().put("eventName",eventName).put("assets",assets).put("shareHash",ShareLink.hash(settings.shareToken(c,r.eventId,r.id))).toString().toByteArray(Charsets.UTF_8))
            settings.mark(c,r.eventId,r.id); retries.remove(r.id)
            publish(State("Séance confirmée par le serveur",waiting.size-1,sent+1,incomplete,removed))
        } catch(e:Exception) {
            if(e is SyncHttp.Failure && e.status==410) {
                settings.markRemoved(c,r.eventId,r.id); retries.remove(r.id)
                publish(State("Séance retirée du VPS · originaux conservés",waiting.size-1,sent,incomplete,removed+1)); return
            }
            val attempt=(retries[r.id]?.first ?: 0)+1
            // Auth/service failures delay the entire queue; other failures do not starve later sessions.
            val delay=SyncProtocol.retryMillis(attempt)
            val targets=if(e is SyncHttp.Failure && e.status in listOf(401,403,429,500,502,503,504) || e !is SyncHttp.Failure) waiting else listOf(job)
            targets.forEach { retries[it.record.id]=attempt to (android.os.SystemClock.elapsedRealtime()+delay) }
            publish(State(describe(e)+" · nouvelle tentative automatique",waiting.size,sent,incomplete,removed))
        }
    }
    private fun describe(e:Throwable):String = when(e) {
        is SyncHttp.UnsupportedShare -> "Mettre à jour le serveur vers V0.11"
        is SyncHttp.Failure -> when(e.status) { 401,403 -> "Clé API refusée"; 409 -> "Conflit de fichier : aucun écrasement"; 410 -> "Séance retirée du VPS"; 507 -> "Quota ou réserve disque du VPS atteint"; 404 -> "Séance inconnue du serveur ou API à mettre à jour"; 413 -> "Fichier trop volumineux"; 422 -> "Contrôle du JPEG refusé"; else -> "Serveur HTTP ${e.status}" }
        is javax.net.ssl.SSLException -> "Certificat HTTPS ou connexion TLS invalide"
        is java.net.UnknownHostException -> "Serveur inaccessible (DNS)"
        is java.io.IOException -> "Connexion ou fichier inaccessible"
        else -> "Opération impossible (${e.javaClass.simpleName})"
    }
    fun close() { closed=true; io.shutdownNow(); watchdog.shutdown() }
}
