package fr.photobooth.diagnostic.event

import android.content.Context
import java.util.UUID

internal class EventStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("event_catalog_v09", Context.MODE_PRIVATE)
    data class Event(val id: String, val name: String)
    fun all(): List<Event> = (setOf(EventProfile.INITIAL) + prefs.getStringSet("ids", emptySet()).orEmpty())
        .filter(EventProfile::valid).map { id -> Event(id, prefs.getString("name_$id", null) ?: if(id == EventProfile.INITIAL) "Événement initial" else id) }
        .sortedWith(compareBy<Event> { it.id != EventProfile.INITIAL }.thenBy { it.name.lowercase() })
    fun active(): Event = all().let { events -> events.firstOrNull { it.id == prefs.getString("active", EventProfile.INITIAL) } ?: events.first() }
    fun create(name: String): Event {
        val clean = EventProfile.name(name)
        val id = UUID.randomUUID().toString()
        val ids = prefs.getStringSet("ids", emptySet()).orEmpty().toSet() + id
        check(prefs.edit().putStringSet("ids",ids).putString("name_$id",clean).commit()) { "Création impossible" }
        return Event(id,clean)
    }
    fun rename(id: String, name: String) {
        require(all().any { it.id == id }); check(prefs.edit().putString("name_$id",EventProfile.name(name)).commit()) { "Enregistrement impossible" }
    }
    fun activate(id: String) {
        require(all().any { it.id == id }); check(prefs.edit().putString("active",id).commit()) { "Activation impossible" }
    }
}
