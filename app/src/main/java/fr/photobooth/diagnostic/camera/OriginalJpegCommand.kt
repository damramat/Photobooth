package fr.photobooth.diagnostic.camera

import com.extremesolution.esptpcamera.PtpCamera
import com.extremesolution.esptpcamera.commands.Command
import java.nio.ByteBuffer

/** Same PTP GetObject (0x1009) as ES PTP Camera 1.0.3, on its existing serial worker.
 * Capture the data payload before any bitmap decoding. No additional USB connection. */
internal class OriginalJpegCommand(
    camera: PtpCamera,
    private val handle: Int,
    private val complete: (Result<ByteArray>) -> Unit
) : Command(camera) {
    private var payload: ByteArray? = null
    private var problem: String? = null

    override fun encodeCommand(buffer: ByteBuffer) = encodeCommand(buffer, 0x1009, handle)

    override fun decodeData(buffer: ByteBuffer, length: Int) {
        if (payload != null || problem != null) { problem = "Plusieurs paquets de données inattendus"; return }
        val size = length - 12
        if (length < 12 || length > buffer.limit() || size !in 4..(32 * 1024 * 1024)) {
            problem = "Taille JPEG hors limites : $size octets"; return
        }
        try {
            payload = ByteArray(size).also { bytes ->
                buffer.duplicate().apply { position(12); limit(length) }.get(bytes)
            }
        } catch (_: OutOfMemoryError) { problem = "Mémoire insuffisante pour le JPEG" }
    }

    override fun exec(io: PtpCamera.IO) {
        io.handleCommand(this)
        val bytes = payload
        payload = null
        val error = problem ?: when {
            !hasResponseReceived() -> "Réponse GetObject absente"
            getResponseCode() != 0x2001 -> "GetObject refusé : 0x${getResponseCode().toString(16)}"
            bytes == null -> "GetObject sans données JPEG"
            else -> null
        }
        if (error != null) complete(Result.failure(IllegalStateException(error)))
        else complete(Result.success(checkNotNull(bytes)))
    }

    override fun reset() { super.reset(); payload = null; problem = null }
}
