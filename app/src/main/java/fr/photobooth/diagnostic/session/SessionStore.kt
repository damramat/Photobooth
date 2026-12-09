package fr.photobooth.diagnostic.session

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stores ordered references, never duplicates or recompresses original JPEGs. */
internal class SessionStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "sessions")
    fun save(id: String, photos: List<File>) {
        require(id.matches(Regex("[0-9a-f-]{36}")))
        check(dir.isDirectory || dir.mkdirs()) { "Dossier sessions inaccessible" }
        val json = JSONObject().put("id", id).put("photos", JSONArray(photos.map { it.name }))
        val atomic = AtomicFile(File(dir, "$id.json"))
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Throwable) {
            atomic.failWrite(stream); throw e
        }
    }
}
