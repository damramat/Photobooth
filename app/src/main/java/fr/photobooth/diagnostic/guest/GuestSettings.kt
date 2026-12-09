package fr.photobooth.diagnostic.guest

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64

/** Local access guard for guests, not a remote authentication mechanism. */
internal class GuestSettings(context: Context) {
    private val prefs = context.getSharedPreferences("guest_settings", Context.MODE_PRIVATE)
    val title get() = prefs.getString("title", "Bienvenue au photobooth") ?: "Bienvenue au photobooth"
    val subtitle get() = prefs.getString("subtitle", "Souriez, créez de beaux souvenirs !") ?: ""
    val hasPin get() = prefs.contains("pin_salt") && prefs.contains("pin_hash")
    fun saveWelcome(title: String, subtitle: String): Boolean = prefs.edit()
        .putString("title", title.trim().take(80).ifBlank { "Bienvenue au photobooth" })
        .putString("subtitle", subtitle.trim().take(140)).commit()
    fun validPin(pin: String) = pin.matches(Regex("[0-9]{4,8}"))
    fun setPin(pin: String): Boolean {
        require(validPin(pin))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return prefs.edit().putString("pin_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pin_hash", Base64.encodeToString(hash(salt, pin), Base64.NO_WRAP)).commit()
    }
    fun matches(pin: String): Boolean {
        if (!validPin(pin) || !hasPin) return false
        return runCatching {
            val salt = Base64.decode(prefs.getString("pin_salt", "")!!, Base64.NO_WRAP)
            val expected = Base64.decode(prefs.getString("pin_hash", "")!!, Base64.NO_WRAP)
            MessageDigest.isEqual(expected, hash(salt, pin))
        }.getOrDefault(false)
    }
    private fun hash(salt: ByteArray, pin: String): ByteArray = MessageDigest.getInstance("SHA-256").run {
        update(salt); digest(pin.toByteArray(Charsets.UTF_8))
    }
}
