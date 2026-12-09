package fr.photobooth.diagnostic.session

import java.io.File
import java.util.UUID

/** Main-thread state machine; clock is monotonic. A capture is never repeated automatically. */
internal class SessionSequence(
    private val now: () -> Long,
    private val capture: ((Result<File>) -> Unit) -> Unit,
    private val persist: (String, List<File>, (Result<Unit>) -> Unit) -> Unit,
    private val render: (View) -> Unit,
    private val log: (String) -> Unit
) {
    enum class Phase { IDLE, COUNTDOWN, CAPTURING, SAVING, REVIEW, WAIT_READY, FINISHED }
    data class View(val active: Boolean, val text: String, val countdown: Int?, val count: Int, val phase: Phase, val target: Int, val sessionId: String,
                    val successful: Boolean, val stopping: Boolean)
    private var phase = Phase.IDLE
    val active get() = phase != Phase.IDLE && phase != Phase.FINISHED
    private var ready = false
    private var id = ""
    private var target = 3
    private var delays = listOf(5, 5, 5)
    private val seconds get() = delays[photos.size.coerceAtMost(delays.lastIndex)]
    private var reviewMillis = 0L
    private var successful = false
    private var deadline = 0L
    private var stopReason: String? = null
    private val photos = mutableListOf<File>()
    private var terminal = "Séance automatique : 3 photos"
    private var lastView: View? = null

    fun resultFiles(): List<File> = photos.toList()

    fun readiness(value: Boolean) {
        ready = value
        if (!value && phase == Phase.COUNTDOWN) finish("Canon indisponible — séance interrompue")
        else if (value && phase == Phase.WAIT_READY) countdown()
        publish()
    }
    fun start(count: Int = 3, delaySeconds: Int = 5, reviewMillis: Long = 0) {
        require(count in 1..4)
        start(List(count) { delaySeconds }, reviewMillis)
    }

    fun start(delays: List<Int>, reviewMillis: Long = 0) {
        if (active || !ready) return
        require(delays.size in 1..4 && delays.all { it in 0..30 } && reviewMillis in 0..5000)
        this.reviewMillis = reviewMillis; successful = false
        id = UUID.randomUUID().toString(); target = delays.size; this.delays = delays.toList()
        photos.clear(); stopReason = null
        log("Séance $id : $target photos, comptes à rebours ${delays.joinToString("/")} s")
        countdown()
    }
    private fun countdown() {
        phase = Phase.COUNTDOWN; deadline = now() + seconds * 1000L
        publish()
    }
    fun tick() {
        when (phase) {
            Phase.COUNTDOWN -> if (now() >= deadline) {
                if (!ready) finish("Canon indisponible — séance interrompue")
                else {
                    phase = Phase.CAPTURING
                    val token = id
                    val index = photos.size + 1
                    publish()
                    capture { result ->
                        if (id == token && phase == Phase.CAPTURING && photos.size + 1 == index) onCapture(result)
                    }
                }
            }
            Phase.REVIEW -> if (now() >= deadline) nextWhenReady()
            Phase.WAIT_READY -> if (now() >= deadline) finish("Canon non prêt — séance interrompue")
            else -> Unit
        }
        publish()
    }
    private fun onCapture(result: Result<File>) {
        val file = result.getOrElse { finish("Capture non confirmée : ${it.message}"); return }
        photos.add(file)
        phase = Phase.SAVING
        publish()
        val token = id
        val snapshot = photos.toList()
        persist(token, snapshot) { saved ->
            if (id != token || phase != Phase.SAVING || photos.size != snapshot.size) return@persist
            if (saved.isFailure) finish("Index séance non sauvegardé — JPEG conservés dans la galerie")
            else if (stopReason != null) finish(stopReason!!)
            else if (photos.size >= target) finish("Séance terminée", success = true)
            else if (reviewMillis > 0) { phase = Phase.REVIEW; deadline = now() + reviewMillis; publish() }
            else nextWhenReady()
        }
    }
    private fun nextWhenReady() {
        if (ready) countdown()
        else { phase = Phase.WAIT_READY; deadline = now() + 20000L; publish() }
    }
    fun stop(reason: String = "Séance arrêtée") {
        if (!active) return
        if (phase == Phase.CAPTURING || phase == Phase.SAVING) {
            stopReason = reason; publish() // let the in-flight capture/save settle
        } else finish(reason)
    }
    private fun finish(reason: String, success: Boolean = false) {
        successful = success
        phase = Phase.FINISHED
        terminal = "$reason · ${photos.size}/$target JPEG sauvegardés"
        log("Séance $id : $terminal")
        publish()
    }
    private fun publish() {
        val remaining = if (phase == Phase.COUNTDOWN && seconds > 0) ((deadline - now() + 999) / 1000).toInt().coerceIn(1, seconds) else null
        val text = when (phase) {
            Phase.IDLE, Phase.FINISHED -> terminal
            Phase.COUNTDOWN -> "Photo ${photos.size+1}/$target — préparez-vous !"
            Phase.CAPTURING -> "Photo ${photos.size+1}/$target — prise de vue et sauvegarde…"
            Phase.SAVING -> "Photo ${photos.size}/$target — enregistrement de la séance…"
            Phase.REVIEW -> "Photo ${photos.size}/$target — aperçu"
            Phase.WAIT_READY -> "${photos.size}/$target — attente du Canon et du Live View"
        } + if (active && stopReason != null) " · arrêt demandé" else ""
        val view = View(active, text, remaining, photos.size, phase, target, id, successful, stopReason != null)
        if (view != lastView) { lastView = view; render(view) }
    }
}
