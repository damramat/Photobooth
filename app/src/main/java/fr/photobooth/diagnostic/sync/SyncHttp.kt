package fr.photobooth.diagnostic.sync

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Standard HTTPS validation; redirects disabled so credentials cannot be forwarded. */
internal class SyncHttp(private val url:String,private val key:String,private val watchdog:ScheduledExecutorService) {
    data class Reply(val status:Int,val sha:String?,val bytes:String?,val protocol:String?,val sharing:String?=null,val body:String?=null)
    class Failure(val status:Int):IOException("HTTP $status")
    class UnsupportedShare:IOException("Serveur V0.11 requis")
    fun request(method:String,path:String,type:String?=null,length:Long?=null,sha:String?=null,readJson:Boolean=false,write:((OutputStream)->Unit)?=null):Reply {
        check(!Thread.currentThread().isInterrupted)
        require(path.startsWith("/api/v1/") && !path.contains(".."))
        val connection=java.net.URI(url+path).toURL().openConnection() as HttpURLConnection
        connection.requestMethod=method; connection.instanceFollowRedirects=false; connection.connectTimeout=10000; connection.readTimeout=20000
        connection.setRequestProperty("Authorization","Bearer $key"); connection.setRequestProperty("Accept","application/json")
        if(type!=null) connection.setRequestProperty("Content-Type",type)
        if(sha!=null) connection.setRequestProperty("X-Content-SHA256",sha)
        if(write!=null) { connection.doOutput=true; connection.setFixedLengthStreamingMode(requireNotNull(length)) }
        val deadline=watchdog.schedule({ connection.disconnect() },120,TimeUnit.SECONDS)
        try {
            if(write!=null) connection.outputStream.use(write)
            val status=connection.responseCode
            val reply=Reply(status,connection.getHeaderField("X-Content-SHA256"),connection.getHeaderField("X-Asset-Length"),connection.getHeaderField("X-Photobooth-Protocol"),connection.getHeaderField("X-Photobooth-Share"))
            // Only authenticated admin calls read a bounded JSON body; error bodies never reach UI/logs.
            val body=if(status>=400) { connection.errorStream?.close(); null } else connection.inputStream?.use { input ->
                if(!readJson) null else {
                    val buffer=java.io.ByteArrayOutputStream(); val chunk=ByteArray(4096)
                    while(true) { val n=input.read(chunk); if(n<0) break; if(buffer.size()+n>65536) throw IOException("Réponse trop longue"); buffer.write(chunk,0,n) }
                    buffer.toString("UTF-8")
                }
            }
            if(status in 200..299 && reply.protocol!="1") throw IOException("Unexpected protocol")
            return reply.copy(body=body)
        } finally { deadline.cancel(false); connection.disconnect() }
    }
    fun admin(path:String,json:org.json.JSONObject?=null):org.json.JSONObject {
        val r=if(json==null) request("GET",path,readJson=true) else {
            val bytes=json.toString().toByteArray(Charsets.UTF_8)
            request("POST",path,"application/json",bytes.size.toLong(),readJson=true) { it.write(bytes) }
        }
        if(r.status!=200) throw Failure(r.status)
        return org.json.JSONObject(requireNotNull(r.body))
    }
    fun health() { val r=request("GET","/api/v1/health"); if(r.status!=200) throw Failure(r.status); if(r.sharing!="1") throw UnsupportedShare() }
    fun put(path:String,file:File,sha:String) {
        val info=request("HEAD",path)
        if(info.status==200) {
            if(info.sha!=sha || info.bytes!=file.length().toString()) throw Failure(409)
            return
        }
        if(info.status!=404) throw Failure(info.status)
        val r=request("PUT",path,"image/jpeg",file.length(),sha) { out -> file.inputStream().use { input -> input.copyTo(out,65536) } }
        if(r.status!=204) throw Failure(r.status)
    }
    fun complete(path:String,json:ByteArray) {
        val r=request("POST",path,"application/json",json.size.toLong()) { it.write(json) }
        if(r.status!=204) throw Failure(r.status)
        if(r.sharing!="1") throw UnsupportedShare()
    }
}
