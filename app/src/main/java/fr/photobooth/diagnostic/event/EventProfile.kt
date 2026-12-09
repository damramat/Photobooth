package fr.photobooth.diagnostic.event

import java.util.UUID

/** Stable IDs are never derived from user-visible names. Legacy files keep their original paths. */
internal object EventProfile {
    const val INITIAL = "initial"
    fun valid(id: String) = id == INITIAL || runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    fun key(base: String, id: String): String {
        require(valid(id))
        return if (id == INITIAL) base else "${base}_$id"
    }
    fun name(value: String): String = value.trim().also { require(it.isNotBlank() && it.length <= 80) { "Nom de 1 à 80 caractères requis" } }
}
