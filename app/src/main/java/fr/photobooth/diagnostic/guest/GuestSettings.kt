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
    val classicDelays get() = readDelays("classic", listOf(5, 3, 3))
    val fastDelays get() = readDelays("fast", listOf(2, 0, 0))
    val animation get() = runCatching { CountdownAnimation.valueOf(prefs.getString("animation", "POP") ?: "POP") }.getOrDefault(CountdownAnimation.POP)
    private fun readDelays(key: String, defaults: List<Int>): List<Int> = defaults.mapIndexed { index, value ->
        prefs.getInt("${key}_$index", value).coerceIn(0, 30)
    }
    val screenFlash get() = prefs.getBoolean("screen_flash", true)
    val legacyPinPossible get() = hasPin && !prefs.contains("pin_length")
    fun save(title: String, subtitle: String, classic: List<Int>, fast: List<Int>, animation: CountdownAnimation, screenFlash: Boolean): Boolean {
        require(classic.size == 3 && fast.size == 3 && (classic + fast).all { it in 0..30 })
        val edit = prefs.edit().putString("title", title.trim().take(80).ifBlank { "Bienvenue au photobooth" })
            .putString("subtitle", subtitle.trim().take(140)).putString("animation", animation.name).putBoolean("screen_flash", screenFlash)
        classic.forEachIndexed { index, value -> edit.putInt("classic_$index", value) }
        fast.forEachIndexed { index, value -> edit.putInt("fast_$index", value) }
        return edit.commit()
    }
    val hasPin get() = prefs.contains("pin_salt") && prefs.contains("pin_hash")
    fun validPin(pin: String) = pin.matches(Regex("[0-9]{4}"))
    fun setPin(pin: String): Boolean {
        require(validPin(pin))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return prefs.edit().putString("pin_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pin_hash", Base64.encodeToString(hash(salt, pin), Base64.NO_WRAP)).putInt("pin_length", 4).commit()
    }
    fun matches(pin: String, legacy: Boolean = false): Boolean {
        if (!hasPin || !(validPin(pin) || (legacy && legacyPinPossible && pin.matches(Regex("[0-9]{5,8}"))))) return false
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

internal enum class GuestMode { CLASSIC, FAST }
internal enum class CountdownAnimation(val label: String) { NONE("Aucune"), POP("Zoom léger"), FADE("Fondu"), BOUNCE("Rebond"), SPIN("Tourbillon"), SLIDE("Glissade"), PULSE("Impact") }
