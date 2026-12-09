package fr.photobooth.diagnostic.session

import android.content.Context
import android.util.AtomicFile
import fr.photobooth.diagnostic.event.EventProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Ordered references; existing JPEGs stay in their original locations. */
internal class SessionStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "sessions")
    companion object { private val lock = Any() }
    data class Record(val id:String, val eventId:String, val photos:List<String>, val modified:Long, val index:File)
    fun save(id: String, photos: List<File>, eventId: String = EventProfile.INITIAL) = synchronized(lock) {
        require(id.matches(Regex("[0-9a-f-]{36}")) && EventProfile.valid(eventId))
        check(dir.isDirectory || dir.mkdirs()) { "Dossier sessions inaccessible" }
        val json = JSONObject().put("id", id).put("eventId",eventId).put("photos", JSONArray(photos.map { it.name }))
        val atomic = AtomicFile(File(dir, "$id.json"))
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream)
        } catch (e: Throwable) { atomic.failWrite(stream); throw e }
    }
    fun all(): List<Record> = synchronized(lock) {
        // Include recoverable AtomicFile backups after a process interruption.
        val candidates=dir.listFiles().orEmpty().map { it.name.removeSuffix(".bak") }.distinct()
            .filter { it.matches(Regex("[0-9a-f-]{36}\\.json")) }
        candidates.mapNotNull { name -> runCatching {
            val file=File(dir,name)
            val json=AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val id=json.getString("id"); require("$id.json"==name)
            val eventId=json.optString("eventId",EventProfile.INITIAL); require(EventProfile.valid(eventId))
            val array=json.getJSONArray("photos"); require(array.length() in 1..4)
            val photos=(0 until array.length()).map { array.getString(it) }
            require(photos.all { it==File(it).name && it.endsWith(".jpg",true) && !it.contains('\\') })
            Record(id,eventId,photos,file.lastModified(),file)
        }.getOrNull() }.sortedByDescending { it.modified }
    }
}
