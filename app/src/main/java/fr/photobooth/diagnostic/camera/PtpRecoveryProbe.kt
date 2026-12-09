package fr.photobooth.diagnostic.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Small bounded PTP probe. Invoked only with exclusive USB ownership, before ES PTP starts.
 * No capture, property changes, object reads or deletion. */
internal class PtpRecoveryProbe(
    private val write: (ByteArray, Int) -> Int,
    private val read: (ByteArray, Int) -> Int,
    private val clock: () -> Long,
    private val log: (String) -> Unit
) {
    private data class Header(val length: Int, val type: Int, val code: Int, val tid: Int)
    private fun hex(n: Int) = String.format(Locale.ROOT, "0x%04X", n)
    private fun transaction(code: Int, tid: Int, vararg args: Int): Int {
        val packet = ByteBuffer.allocate(12 + args.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(12 + args.size * 4).putShort(1.toShort()).putShort(code.toShort()).putInt(tid)
        args.forEach { packet.putInt(it) }
        val tx = packet.array()
        log("Sonde TX ${hex(code)} TID=$tid (${tx.size} octets)")
        val sent = write(tx, 1500)
        log("Sonde USB OUT : $sent/${tx.size}")
        check(sent == tx.size) { "Sonde ${hex(code)} : écriture USB incomplète ($sent)" }
        val deadline = clock() + 3500
        val chunk = ByteArray(16384)
        // Maximum one data container and one response; bounded even if malformed.
        val headerBytes = ByteArray(12)
        var headerUsed = 0
        var header: Header? = null
        var remaining = 0
        var dataSeen = false
        var total = 0
        while (clock() < deadline) {
            val timeout = (deadline - clock()).coerceIn(1L, 1200L).toInt()
            val n = read(chunk, timeout)
            if (n <= 0) {
                log("Sonde USB IN : $n pour ${hex(code)} (aucune donnée dans ce transfert)")
                continue
            }
            check(n <= chunk.size) { "Sonde : taille de lecture invalide" }
            total += n
            check(total <= 262144) { "Sonde : réponse trop grande" }
            var pos = 0
            while (pos < n) {
                if (header == null) {
                    val take = minOf(12 - headerUsed, n - pos)
                    chunk.copyInto(headerBytes, headerUsed, pos, pos + take)
                    pos += take; headerUsed += take
                    if (headerUsed < 12) continue
                    val b = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
                    val h = Header(b.int, b.short.toInt() and 0xffff, b.short.toInt() and 0xffff, b.int)
                    log("Sonde RX type=${h.type} code=${hex(h.code)} TID=${h.tid} longueur=${h.length}")
                    check(h.length in 12..262144 && h.tid == tid) { "Sonde : conteneur invalide ou transaction résiduelle (TID attendu $tid)" }
                    check((h.type == 2 && code == 0x1001 && h.code == code && !dataSeen) || (h.type == 3 && h.length <= 32 && (h.length - 12) % 4 == 0)) { "Sonde : type/code inattendu" }
                    header = h; remaining = h.length - 12; headerUsed = 0
                }
                val h = checkNotNull(header)
                val take = minOf(remaining, n - pos)
                pos += take; remaining -= take
                if (remaining == 0) {
                    header = null
                    if (h.type == 2) dataSeen = true
                    else {
                        check(pos == n) { "Sonde : données supplémentaires après la réponse" }
                        check(h.code != 0x2001 || code != 0x1001 || dataSeen) { "Sonde GetDeviceInfo : réponse OK sans données" }
                        return h.code
                    }
                }
            }
        }
        error("Sonde ${hex(code)} : aucune réponse PTP complète avant délai ($total octets reçus)")
    }

    /** Test normal standard session handshake and leave it closed before handing over USB. */
    fun run() {
        val info = transaction(0x1001, 0)
        check(info == 0x2001) { "GetDeviceInfo : ${hex(info)}" }
        val open = transaction(0x1002, 0, 1)
        if (open == 0x201e) {
            // Camera reports an existing session. One bounded attempt to close it; never guess TIDs in a loop.
            log("Sonde : session déjà ouverte (0x201E), tentative CloseSession TID=1")
            val close = transaction(0x1003, 1)
            check(close == 0x2001 || close == 0x2003) { "Fermeture de session résiduelle : ${hex(close)}" }
            val reopen = transaction(0x1002, 0, 1)
            check(reopen == 0x2001) { "Réouverture standard : ${hex(reopen)}" }
        } else check(open == 0x2001) { "OpenSession : ${hex(open)}" }
        val close = transaction(0x1003, 1)
        check(close == 0x2001) { "CloseSession : ${hex(close)}" }
        log("Sonde OK : GetDeviceInfo / OpenSession / CloseSession — passage à ES PTP Camera")
    }
}
