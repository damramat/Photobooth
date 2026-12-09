package fr.photobooth.diagnostic.camera

/** Best-effort drain of a previous process's interrupted PTP data phase.
 * Run only during recovery, before a new PTP worker is started. Never write commands.
 * A negative Android bulkTransfer result is ambiguous (timeout/error). */
internal object ResidualUsbDrain {
    data class Result(val bytes: Long, val transfers: Int, val reason: String)
    fun run(
        read: (ByteArray, Int) -> Int,
        clock: () -> Long,
        log: (String) -> Unit,
        maxMs: Long = 2500,
        maxBytes: Long = 32L * 1024 * 1024
    ): Result {
        require(maxMs > 0 && maxBytes > 0)
        val deadline = clock() + maxMs
        val buffer = ByteArray(16384)
        var total = 0L
        var transfers = 0
        var empty = 0
        var reason = "limite atteinte"
        while (clock() < deadline && total < maxBytes && transfers < 2048) {
            val timeout = (deadline-clock()).coerceIn(1L, 200L).toInt()
            val n = read(buffer, timeout)
            transfers++
            check(n <= buffer.size) { "Drain USB IN : longueur invalide $n" }
            if (n <= 0) {
                empty++
                if (empty >= 2) { reason = "deux lectures sans données (dernier retour $n)"; break }
            } else {
                if (total == 0L) log("Drain USB IN : premier bloc résiduel $n octets")
                total += n
                empty = 0
            }
        }
        log("Drain USB IN : $total octets reçus, $transfers lectures — $reason")
        return Result(total, transfers, reason)
    }
}
