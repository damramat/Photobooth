package fr.photobooth.diagnostic.storage

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/** JVM-only persistence, independently testable. Never recompress or replace an existing photo. */
internal object JpegFiles {
    fun check(bytes: ByteArray, expectedSize: Long?) {
        require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()) { "Signature JPEG SOI absente" }
        require(bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()) { "Fin JPEG EOI absente (fichier potentiellement incomplet)" }
        require(expectedSize == null || expectedSize == bytes.size.toLong()) { "Taille PTP attendue $expectedSize, reçue ${bytes.size}" }
    }
    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return hex(digest.digest())
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    data class Saved(val file: File, val sha: String)
    fun save(directory: File, name: String, bytes: ByteArray, expectedSize: Long?): Saved {
        check(bytes, expectedSize)
        check(directory.isDirectory || directory.mkdirs()) { "Dossier photos inaccessible" }
        val safe = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(80).ifBlank { "photo.jpg" }
        val stem = safe.substringBeforeLast('.', safe).ifBlank { "photo" }
        val target = File(directory, "${System.currentTimeMillis()}_${UUID.randomUUID()}_${stem}.jpg")
        val temp = File.createTempFile(".photo-", ".part", directory)
        try {
            val hash = sha256(bytes)
            FileOutputStream(temp).use { output -> output.write(bytes); output.fd.sync() }
            check(temp.length() == bytes.size.toLong() && sha256(temp) == hash) { "Vérification après écriture échouée" }
            check(!target.exists() && temp.renameTo(target)) { "Publication du JPEG impossible" }
            return Saved(target, hash)
        } finally { if (temp.exists()) temp.delete() }
    }
}
