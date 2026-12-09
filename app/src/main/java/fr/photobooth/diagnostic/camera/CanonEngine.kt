package fr.photobooth.diagnostic.camera

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.extremesolution.esptpcamera.Camera
import com.extremesolution.esptpcamera.EosCamera
import com.extremesolution.esptpcamera.PtpUsbConnection
import com.extremesolution.esptpcamera.model.LiveViewData
import com.extremesolution.esptpcamera.model.ObjectInfo
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import fr.photobooth.diagnostic.storage.PhotoStore

/** Owns exactly one EOS session. All state and commands live on one HandlerThread.
 * ES PTP Camera creates its own serial USB worker and binds its callbacks to our looper.
 * No use of PtpService singleton or its internal permission flow. */
class CanonEngine(context: Context, private val ui: Ui) {
    interface Ui {
        fun state(text: String, canCapture: Boolean, canToggle: Boolean, liveWanted: Boolean)
        fun log(text: String)
        fun frame(bitmap: Bitmap?, done: () -> Unit)
        fun stats(text: String)
        fun photo(bitmap: Bitmap?, label: String)
        fun interrupted(reason: String) = Unit
        fun exposureFinished() = Unit
    }
    private val app = context.applicationContext
    private val photoStore = PhotoStore(app)
    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val thread = HandlerThread("CanonEngine").apply { start() }
    private val h = Handler(thread.looper)
    val permissionAction = "${app.packageName}.CANON_PERMISSION"
    private enum class Phase { WAIT, PERMISSION, OPENING, STARTING_LIVE, LIVE, READY, STOPPING_LIVE, CAPTURE, RETRIEVE, CLOSING, BLOCKED }
    private var phase = Phase.WAIT
    private var since = now()
    private var camera: EosCamera? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var device: UsbDevice? = null
    private var generation = 0L
    private var wanted = true
    private var closed = false
    private var pendingPermission: String? = null
    private var denied: String? = null
    private var permissionRequestId = 0
    private var observedName: String? = null
    private var retryAt = 0L
    private var failures = 0
    private var sessions = 0
    private var errors = 0
    private var frames = 0
    private var fpsAt = now()
    private var lastFps = 0.0
    private var lastFrame = 0L
    private var width = 0
    private var height = 0
    private var framePending = false
    private var uiPending = false
    private var captureQueued = false
    private var sessionCapture: ((Result<File>) -> Unit)? = null
    private var captureAt = 0L
    private var retrievalAt = 0L
    private var currentHandle: Int? = null
    private val objects = ArrayDeque<Int>()
    private val seen = LinkedHashSet<Int>()
    private var received = 0
    private var lastPhotoMs = 0L
    private var lastState = ""
    private var lastStatsAt = 0L
    private var readyAt = 0L
    private var captureNotBefore = 0L
    private var liveConfirmed = false
    private var liveCommandSent = false
    private var afterCloseDelay = 1000L
    private var afterCloseBlocked = false
    private var nextBusyLog = 0L
    // Recovery is only run after a failed opening, with no active library worker.
    private var resetBeforeOpen = false
    private var recoveryStage = 0
    private var exitCallback: (() -> Unit)? = null
    private val captureCooldownMs = 1500L
    private fun now() = SystemClock.elapsedRealtime()
    private fun transition(p: Phase, message: String) {
        phase = p; since = now(); status(message)
    }
    private fun status(message: String) {
        val canToggle = (phase == Phase.LIVE || phase == Phase.READY) && !captureQueued && objects.isEmpty()
        val canCapture = canToggle && now() >= captureNotBefore && (phase != Phase.LIVE || liveConfirmed)
        val key = "$message|$canCapture|$canToggle|$wanted"
        if (key != lastState) {
            lastState = key
            ui.state(message, canCapture, canToggle, wanted)
            ui.log(message)
        }
    }
    private fun canon() = usb.deviceList.values.filter { it.vendorId == 0x04A9 }.sortedBy { it.deviceName }.firstOrNull()
    private fun present(d: UsbDevice?) = d != null && usb.deviceList.containsKey(d.deviceName)
    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            try { tick() } catch (e: Exception) { recover("Surveillance USB : ${e.message}") }
            if (!closed) h.postDelayed(this, 500)
        }
    }
    fun start() { h.post(ticker) }
    fun attached() { h.post { if (!closed) { ui.log("Signal USB : branchement"); tick() } } }
    fun detached(name: String?) { h.post {
        if (!closed) {
            ui.log("Signal USB : débranchement ${name.orEmpty()}")
            if (device != null && (name == device?.deviceName || !present(device))) {
                if (exitCallback != null) { completeClose(false); return@post }
                lost()
            }
            else if (name != null && name == observedName && camera == null) { failures = 0; retryAt = 0; observedName = null }
            if (pendingPermission == name) pendingPermission = null
            if (denied == name) denied = null
            tick()
        }
    } }
    fun permissionResult(requestId: Int) { h.post {
        if (!closed && requestId == permissionRequestId) {
            val requested = pendingPermission
            val d = canon()
            if (requested != null) {
                pendingPermission = null
                if (d != null && d.deviceName == requested && !usb.hasPermission(d)) {
                    denied = requested
                    transition(Phase.BLOCKED, "Autorisation USB refusée. Appuie sur Reconnecter.")
                } else ui.log("Retour de la demande d'autorisation USB")
            }
            tick()
        }
    } }
    fun reconnect() { h.post {
        if (!closed && exitCallback == null) {
            if (pendingPermission != null) { ui.log("Une autorisation USB est déjà en attente"); return@post }
            if (phase == Phase.OPENING && camera != null) {
                ui.log("Initialisation en cours — attendre le résultat de la tentative avant Reconnecter")
                return@post
            }
            denied = null; failures = 0; retryAt = 0; recoveryStage = 0
            if (camera != null && phase != Phase.CLOSING) {
                // Graceful close for explicit restart; watchdog will force-close if needed.
                if (phase == Phase.CAPTURE || phase == Phase.RETRIEVE) ui.log("Interruption manuelle : capture non confirmée ou transfert interrompu, vérifier la carte SD")
                beginClose("Fermeture de la session sur demande", 1500, false)
            } else if (phase != Phase.CLOSING) { transition(Phase.WAIT, "Nouvelle tentative demandée"); tick() }
        }
    } }
    fun toggleLive() { h.post {
        if (phase != Phase.LIVE && phase != Phase.READY || captureQueued) return@post
        wanted = !wanted
        if (wanted) startLive() else {
            transition(Phase.STOPPING_LIVE, "Arrêt du Live View")
            try { camera?.setLiveView(false) } catch (e: Exception) { recover("Arrêt Live View : ${e.message}") }
        }
    } }
    fun capture() { h.post { requestCapture(null) } }
    fun captureForSession(complete: (Result<File>) -> Unit) {
        if (!h.post { requestCapture(complete) }) complete(Result.failure(IllegalStateException("Moteur arrêté")))
    }
    private fun requestCapture(complete: ((Result<File>) -> Unit)?) {
        if (closed || exitCallback != null || (phase != Phase.READY && phase != Phase.LIVE) || captureQueued || objects.isNotEmpty() || now() < captureNotBefore || (phase == Phase.LIVE && !liveConfirmed) || sessionCapture != null || (complete != null && phase != Phase.LIVE)) {
            complete?.invoke(Result.failure(IllegalStateException("Canon pas prêt")))
            return
        }
        sessionCapture = complete
        captureQueued = true; captureAt = now()
        transition(Phase.CAPTURE, "Déclenchement demandé")
        // Finish the one outstanding frame before enqueueing the shutter command.
        if (!framePending) sendCapture()
    }
    private fun completeSessionCapture(result: Result<File>) {
        val callback = sessionCapture
        sessionCapture = null
        callback?.invoke(result)
    }
    private fun failSessionCapture(reason: String) = completeSessionCapture(Result.failure(IllegalStateException(reason)))
    private fun sendCapture() {
        if (!captureQueued || phase != Phase.CAPTURE) return
        captureQueued = false
        try { (camera ?: error("Session absente")).capture(); ui.log("Commande capture mise en file (pas encore de confirmation photo)") }
        catch (e: Exception) { recover("Capture : ${e.message}") }
    }
    private fun tick() {
        val t = now()
        if (exitCallback != null) {
            if (!present(device) || t-since > 5000) {
                ui.log("Fermeture de sortie non confirmée — libération USB")
                completeClose(false)
            }
            return
        }
        val d = canon()
        if (observedName != d?.deviceName) {
            observedName = d?.deviceName; failures = 0; retryAt = 0; resetBeforeOpen = false; recoveryStage = 0
        }
        if (device != null && !present(device)) lost()
        if (pendingPermission != null && pendingPermission != d?.deviceName) pendingPermission = null
        if (denied != null && denied != d?.deviceName) denied = null
        if (d == null) {
            if (phase != Phase.WAIT) transition(Phase.WAIT, "Canon absent — branche ou allume l'appareil")
        } else if (camera == null && phase != Phase.CLOSING && t >= retryAt) {
            if (usb.hasPermission(d)) {
                pendingPermission = null; denied = null
                if (failures < 3) connect(d) else status("Trois tentatives en échec. Appuie sur Reconnecter.")
            } else if (denied == d.deviceName) {
                status("Autorisation USB nécessaire — appuie sur Reconnecter")
            } else if (pendingPermission == null) {
                pendingPermission = d.deviceName
                transition(Phase.PERMISSION, "Autorise l'accès au Canon sur Android")
                try {
                    val pi = PendingIntent.getBroadcast(app, ++permissionRequestId,
                        Intent(permissionAction).setPackage(app.packageName).putExtra("requestId",permissionRequestId), PendingIntent.FLAG_IMMUTABLE)
                    usb.requestPermission(d, pi)
                } catch (e: Exception) {
                    pendingPermission = null; denied = d.deviceName
                    transition(Phase.BLOCKED, "Demande USB impossible : ${e.message}")
                }
            }
        } else if (camera != null && phase != Phase.CLOSING && device?.let { !usb.hasPermission(it) } == true) {
            recover("Autorisation USB perdue", true)
        }
        when (phase) {
            Phase.OPENING -> if (t-since > 12000) recover("Initialisation PTP : délai dépassé")
            Phase.STARTING_LIVE -> if (t-since > 12000) recover("Démarrage Live View : délai dépassé (commande=$liveCommandSent, confirmation=$liveConfirmed, image absente)")
            Phase.STOPPING_LIVE -> if (t-since > 8000) recover("Arrêt Live View : délai dépassé")
            Phase.LIVE -> {
                if (t-lastFrame > 5000) recover("Watchdog : aucune nouvelle image depuis 5 s")
                else {
                    if (t-readyAt > 10000) failures = 0
                    status(if (t < captureNotBefore) "Live View actif — stabilisation après capture" else "Live View actif")
                }
            }
            Phase.CAPTURE -> if (t-since > 20000) recover("Capture non confirmée après 20 s — vérifier la carte SD, aucun nouveau déclenchement automatique")
            Phase.RETRIEVE -> if (t-since > 30000) recover("Transfert/sauvegarde JPEG : délai dépassé")
            Phase.CLOSING -> if (t-since > 5000) {
                ui.log("Fermeture propre non confirmée : fermeture USB forcée")
                completeClose(false)
            }
            Phase.READY -> {
                if (t-since > 10000) failures = 0
                status(if (t < captureNotBefore) "Canon prêt — stabilisation après capture" else "Canon prêt — Live View inactif")
            }
            else -> Unit
        }
        if (t-lastStatsAt >= 1000) {
            val elapsed = t-fpsAt
            lastFps = if (elapsed > 0) frames*1000.0/elapsed else 0.0
            frames = 0; fpsAt = t; lastStatsAt = t
            val ram = Runtime.getRuntime().let { (it.totalMemory()-it.freeMemory())/1048576 }
            ui.stats(String.format(Locale.FRANCE, "%.1f FPS reçues · %d × %d · RAM Java %d Mo\nSessions %d · erreurs %d · JPEG sauvegardés (session) %d · dernière réception/sauvegarde %d ms", lastFps,width,height,ram,sessions,errors,received,lastPhotoMs))
        }
    }
    private data class Endpoints(val intf: UsbInterface, val input: UsbEndpoint, val output: UsbEndpoint)
    private fun endpoints(d: UsbDevice): Endpoints? {
        for (i in 0 until d.interfaceCount) {
            val intf = d.getInterface(i)
            if (intf.interfaceClass != UsbConstants.USB_CLASS_STILL_IMAGE) continue
            var input: UsbEndpoint? = null; var output: UsbEndpoint? = null
            for (j in 0 until intf.endpointCount) {
                val e = intf.getEndpoint(j)
                if (e.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (e.direction == UsbConstants.USB_DIR_IN) input = e else if (e.direction == UsbConstants.USB_DIR_OUT) output = e
                }
            }
            if (input != null && output != null) return Endpoints(intf,input,output)
        }
        return null
    }
    private fun connect(d: UsbDevice) {
        val token = ++generation
        device = d
        transition(Phase.OPENING, "Ouverture PTP : VID 04A9, PID ${d.productId.toString(16)}")
        try {
            val ep = endpoints(d) ?: error("Interface USB PTP introuvable")
            val connection = usb.openDevice(d) ?: error("openDevice a échoué")
            usbConnection = connection
            val recovering = resetBeforeOpen
            resetBeforeOpen = false
            // Attempt 1: consume a possible orphaned data phase. Attempt 2: reapply
            // the active USB configuration, BEFORE claiming the interface.
            // DeviceReset 0x66 alone was already shown ineffective on this M50.
            if (recovering) recoveryStage++
            if (recovering && recoveryStage >= 2) {
                ui.log("Récupération USB 2 : réapplication de la configuration active")
                reapplyUsbConfiguration(d, connection)
                check(present(d) && usb.hasPermission(d)) { "Canon redétecté ou autorisation perdue pendant la reconfiguration" }
            } else if (recovering) ui.log("Récupération USB 1 : lecture des données IN résiduelles, sans DeviceReset")
            check(connection.claimInterface(ep.intf, true)) { "Interface USB non disponible (ferme la démo PTP)" }
            ui.log("Interface USB PTP réservée : ${ep.intf.id}, IN=0x${ep.input.address.toString(16)}, OUT=0x${ep.output.address.toString(16)}")
            if (recovering) {
                val drained = ResidualUsbDrain.run(
                    read = { bytes, timeout -> connection.bulkTransfer(ep.input, bytes, bytes.size, timeout) },
                    clock = { now() }, log = { ui.log(it) }
                )
                if (drained.bytes > 0) ui.log("Données d'une ancienne transaction éliminées ; si une capture était interrompue, vérifier la carte SD")
                check(present(d) && usb.hasPermission(d)) { "Canon déconnecté pendant récupération" }
                PtpRecoveryProbe(
                    write = { bytes, timeout -> connection.bulkTransfer(ep.output, bytes, bytes.size, timeout) },
                    read = { bytes, timeout -> connection.bulkTransfer(ep.input, bytes, bytes.size, timeout) },
                    clock = { now() }, log = { ui.log(it) }
                ).run()
                // The independent probe closes its PTP session before the library starts.
                Thread.sleep(500)
                check(present(d) && usb.hasPermission(d)) { "Canon déconnecté après la sonde" }
                since = now()
            }
            // Exactly one USB open; EosCamera owns this same connection, never the PtpService singleton.
            ui.log("Démarrage du moteur ES PTP Camera — attente du callback onCameraStarted")
            camera = DiagnosticCamera(PtpUsbConnection(connection,ep.input,ep.output,d.vendorId,d.productId), Listener(token), token)
            sessions++
        } catch (e: Exception) { recover("Ouverture : ${e.message}") }
    }
    /** Public Android API. No hidden API, root, PTP worker or interface claim.
     * Reapply only the current configuration; never guess on a multi-config device. */
    private fun reapplyUsbConfiguration(d: UsbDevice, connection: UsbDeviceConnection) {
        val current = ByteArray(1)
        val n = connection.controlTransfer(0x80, 0x08, 0, 0, current, 1, 1000)
        val id = if (n == 1) current[0].toInt() and 0xff else -1
        ui.log("USB GET_CONFIGURATION : retour $n, configuration $id, ${d.configurationCount} disponible(s)")
        val configs = (0 until d.configurationCount).map { d.getConfiguration(it) }
        val config = configs.firstOrNull { it.id == id }
            ?: configs.singleOrNull()?.takeIf { id == -1 }
        if (config == null) {
            ui.log("USB SET_CONFIGURATION : configuration active non identifiée — étape ignorée")
            return
        }
        val ok = connection.setConfiguration(config)
        ui.log("USB SET_CONFIGURATION ${config.id} : $ok (réinitialisation de configuration, pas une coupure électrique)")
        Thread.sleep(750)
        val after = ByteArray(1)
        val result = connection.controlTransfer(0x80, 0x08, 0, 0, after, 1, 1000)
        ui.log("USB GET_CONFIGURATION après : retour $result, configuration ${if (result == 1) after[0].toInt() and 0xff else -1}")
    }
    private fun clearPreview() {
        framePending = false; uiPending = false; frames = 0; width = 0; height = 0
        liveConfirmed = false; liveCommandSent = false
        ui.frame(null) {}
    }
    private fun resetSession(alreadyClosed: Boolean = false) {
        failSessionCapture("Session PTP interrompue — vérifier la carte SD")
        generation++
        val old = camera; camera = null
        // Library has no public join. Hard shutdown closes USB; old callbacks are generation-filtered.
        if (!alreadyClosed) {
            try { old?.shutdownHard() } catch (e: Exception) { ui.log("Fermeture PTP : ${e.message}") }
            try { usbConnection?.close() } catch (_: Exception) {}
        }
        // Also release our own connection after a graceful library shutdown.
        if (alreadyClosed) try { usbConnection?.close() } catch (_: Exception) {}
        usbConnection = null; device = null; captureQueued = false; captureAt = 0
        objects.clear(); seen.clear(); currentHandle = null
        captureNotBefore = 0; nextBusyLog = 0
        clearPreview()
    }
    private fun lost() {
        ui.interrupted("Canon déconnecté")
        resetSession(); resetBeforeOpen = false; recoveryStage = 0; failures = 0; denied = null; pendingPermission = null; retryAt = now()+500
        transition(Phase.WAIT,"Canon déconnecté — attente du retour USB")
    }
    private fun beginClose(message: String, delay: Long, block: Boolean) {
        failSessionCapture("Session fermée avant confirmation photo")
        afterCloseDelay = delay; afterCloseBlocked = block
        captureQueued = false; objects.clear(); currentHandle = null
        clearPreview()
        transition(Phase.CLOSING, message)
        try { (camera ?: error("Session absente")).shutdown() }
        catch (e: Exception) { ui.log("Fermeture propre impossible : ${e.message}"); completeClose(false) }
    }
    private fun completeClose(alreadyClosed: Boolean) {
        resetSession(alreadyClosed)
        exitCallback?.let { finishExit(it); return }
        retryAt = now() + afterCloseDelay
        transition(if (afterCloseBlocked) Phase.BLOCKED else Phase.WAIT,
            if (afterCloseBlocked) "Reconnexion suspendue après 3 échecs — Reconnecter" else "Session fermée — attente avant réouverture")
    }
    private fun recover(reason: String, transportBroken: Boolean = false) {
        if (closed) return
        errors++
        ui.interrupted(reason)
        ui.log("ERREUR [${phase.name}] : $reason")
        if (phase == Phase.CLOSING) { completeClose(false); return }
        if (phase == Phase.OPENING && usbConnection != null && present(device)) {
            // Repeating OpenSession alone cannot repair a stale device-side transaction.
            resetBeforeOpen = true
            ui.log("Prochaine ouverture : récupération USB indépendante avant la session")
        }
        if (!present(device)) { lost(); return }
        failures++
        val delay = when(failures){1->1500L;2->3000L;else->5000L}
        val block = failures >= 3
        ui.log("Récupération automatique ($failures/3)")
        if (!transportBroken && camera != null && phase != Phase.OPENING && device?.let { usb.hasPermission(it) } == true) {
            beginClose("Fermeture PTP avant récupération", delay, block)
        } else {
            resetSession(); retryAt = now()+delay
            transition(if(block) Phase.BLOCKED else Phase.WAIT, if(block) "Reconnexion suspendue après 3 échecs — Reconnecter" else "Attente avant réouverture USB")
        }
    }
    private fun startLive(settleMs: Long = 0) {
        val c = camera ?: return
        if (!wanted || !c.isLiveViewSupported) { transition(Phase.READY,"Canon prêt — Live View inactif"); return }
        liveConfirmed = false; liveCommandSent = false
        lastFrame = now()
        transition(Phase.STARTING_LIVE,"Démarrage du Live View — attente d'une image")
        val token = generation
        val start = Runnable {
            if (closed || token != generation || phase != Phase.STARTING_LIVE || liveCommandSent) return@Runnable
            liveCommandSent = true
            try {
                if (c.isLiveViewOpen) liveStarted() else {
                    ui.log("Commande Live View ON mise en file")
                    c.setLiveView(true)
                }
            } catch (e: Exception) { recover("Démarrage Live View : ${e.message}") }
        }
        if (settleMs > 0) h.postDelayed(start, settleMs) else start.run()
    }
    private fun liveStarted() {
        if (!wanted || (phase != Phase.STARTING_LIVE && phase != Phase.LIVE)) return
        if (phase == Phase.STARTING_LIVE && !liveConfirmed) ui.log("Live View confirmé par la bibliothèque — attente de la première image")
        liveConfirmed = true
        requestFrame()
    }
    private fun requestFrame() {
        if ((phase != Phase.LIVE && phase != Phase.STARTING_LIVE) || !liveConfirmed || framePending || uiPending) return
        val c = camera ?: return
        if (!c.isLiveViewOpen) {
            if (phase == Phase.LIVE) startLive()
            return
        }
        framePending = true
        try { c.getLiveViewPicture(null) } catch (e: Exception) { framePending = false; recover("Image Live View : ${e.message}") }
    }
    private fun frame(data: LiveViewData?) {
        framePending = false
        if (phase == Phase.CAPTURE) { sendCapture(); return }
        if (phase != Phase.LIVE && phase != Phase.STARTING_LIVE) return
        val image = data?.bitmap
        if (image == null) {
            val token = generation
            h.postDelayed({ if (token == generation) requestFrame() },60)
            return
        }
        lastFrame = now(); width = image.width; height = image.height; frames++
        if (phase == Phase.STARTING_LIVE) {
            readyAt = lastFrame
            liveConfirmed = true
            ui.log("Première image Live View reçue : $width × $height")
            transition(Phase.LIVE, if (now() < captureNotBefore) "Live View actif — stabilisation après capture" else "Live View actif")
        }
        val token = generation
        uiPending = true
        ui.frame(image) { h.post {
            if (token == generation) { uiPending = false; requestFrame() }
        } }
    }
    private fun nextObject() {
        val c = camera ?: return
        if (currentHandle != null || objects.isEmpty()) return
        val handle = objects.removeFirst(); currentHandle = handle; retrievalAt = now()
        if (captureQueued) { captureQueued = false; captureAt = 0; failSessionCapture("Objet externe reçu avant déclenchement"); ui.log("Capture locale annulée : objet externe reçu avant envoi") }
        val token = generation
        val expectedSessionPhoto = phase == Phase.CAPTURE && !captureQueued && sessionCapture != null && captureAt != 0L
        transition(Phase.RETRIEVE,"Lecture de la photo $handle")
        try {
            c.retrieveImageInfo(object : Camera.RetrieveImageInfoListener {
                override fun onImageInfoRetrieved(objectHandle: Int, objectInfo: ObjectInfo?, thumbnail: Bitmap?) {
                    h.post {
                        if (token != generation || currentHandle != handle || phase != Phase.RETRIEVE) return@post
                        val name = objectInfo?.filename ?: "handle $handle"
                        ui.log("Objet reçu : $name")
                        // A new JPEG object is evidence the exposure is over. Only notify presentation;
                        // capture completion still requires full transfer, durable save and readiness.
                        if (expectedSessionPhoto && (name.endsWith(".jpg",true) || name.endsWith(".jpeg",true))) ui.exposureFinished()
                        val startedAt = retrievalAt
                        val expected = objectInfo?.objectCompressedSize?.toLong()?.and(0xffffffffL)
                            ?.takeIf { it != 0L && it != 0xffffffffL }
                        try {
                            (c as DiagnosticCamera).retrieveOriginal(handle) { result ->
                                // Callback on USB worker, not UI or engine. Persist even if USB disconnects after success.
                                val bytes = result.getOrNull()
                                if (bytes == null) {
                                    h.post { if (token == generation && currentHandle == handle && phase == Phase.RETRIEVE) {
                                        finishObject(null, name, result.exceptionOrNull()?.message ?: "Transfert JPEG impossible")
                                    } }
                                } else {
                                    val transferMs = now() - startedAt
                                    PhotoStore.io.execute {
                                        val saved = try { Result.success(photoStore.save(name, bytes, expected)) }
                                            catch (e: Exception) { Result.failure(e) }
                                            catch (e: OutOfMemoryError) { Result.failure(e) }
                                        h.post {
                                            if (closed) return@post
                                            if (token == generation && currentHandle == handle && phase == Phase.RETRIEVE) {
                                                finishObject(saved.getOrNull(), name, saved.exceptionOrNull()?.message, transferMs)
                                            } else if (saved.isSuccess) {
                                                ui.log("JPEG sauvegardé après interruption : ${saved.getOrThrow().file.name}")
                                            } else ui.log("Échec de sauvegarde après interruption : $name — ${saved.exceptionOrNull()?.message}")
                                        }
                                    }
                                }
                            }
                        } catch(e: Exception) { recover("Lecture JPEG : ${e.message}") }
                    }
                }
            },handle)
        } catch(e: Exception) { recover("Lecture métadonnées : ${e.message}") }
    }
    private fun finishObject(saved: PhotoStore.Saved?, name: String, error: String? = null, transferMs: Long = 0) {
        currentHandle = null
        if (saved != null) {
            received++; lastPhotoMs = now()-retrievalAt
            val total = if(captureAt != 0L) " · déclenchement → sauvegarde ${now()-captureAt} ms" else ""
            val label = "$name · ${saved.width} × ${saved.height} · ${saved.file.length()} octets · transfert $transferMs ms · total lecture/écriture $lastPhotoMs ms$total"
            ui.log(label); ui.log("Original : ${saved.file.name} · SHA-256 ${saved.sha}")
            ui.photo(saved.preview,label)
            if (saved.preview == null) ui.log("Original sauvegardé, aperçu non disponible")
            completeSessionCapture(Result.success(saved.file))
        } else {
            errors++
            ui.log("ÉCHEC JPEG : $name — ${error ?: "inconnu"}. Vérifier la carte SD.")
            ui.photo(null,"JPEG NON SAUVEGARDÉ : $name — ${error ?: "inconnu"}")
            failSessionCapture(error ?: "JPEG non sauvegardé")
        }
        captureAt = 0; captureQueued = false
        captureNotBefore = now()+captureCooldownMs
        if(objects.isNotEmpty()) nextObject() else {
            ui.log("Réception terminée — délai de sécurité ${captureCooldownMs} ms avant une nouvelle capture")
            startLive()
        }
    }
    // The upstream library normally sends these warnings only to Logcat. Make them visible in the report.
    private inner class DiagnosticCamera(connection: PtpUsbConnection, listener: Camera.CameraListener, private val token: Long) : EosCamera(connection, listener) {
        fun retrieveOriginal(handle: Int, complete: (Result<ByteArray>) -> Unit) {
            queue.add(OriginalJpegCommand(this, handle, complete))
        }
        override fun onPtpWarning(message: String) {
            super.onPtpWarning(message)
            h.post { if (!closed && token == generation) ui.log("PTP warning [${phase.name}] : $message") }
        }
        override fun onDeviceBusy(action: com.extremesolution.esptpcamera.PtpAction, requeue: Boolean) {
            h.post {
                if (!closed && token == generation && now() >= nextBusyLog) {
                    nextBusyLog = now()+1000
                    ui.log("Canon occupé [${phase.name}] : ${action.javaClass.simpleName}, requeue=$requeue")
                }
            }
            super.onDeviceBusy(action,requeue)
        }
    }
    private inner class Listener(private val token: Long): Camera.CameraListener {
        private fun dispatch(block: () -> Unit) { h.post { if (!closed && token == generation) block() } }
        override fun onCameraStarted(c: Camera) = dispatch {
            if(phase != Phase.OPENING) return@dispatch
            c.setCapturedPictureSampleSize(50)
            resetBeforeOpen = false; recoveryStage = 0
            ui.log("Session ouverte : ${c.deviceName}")
            captureNotBefore = now()+1000
            ui.log("Canon prêt : ${c.deviceName}")
            startLive(750)
        }
        override fun onCameraStopped(c: Camera) = dispatch {
            if(phase == Phase.CLOSING) {
                ui.log("Session fermée proprement")
                completeClose(true)
            } else recover("Session PTP arrêtée", true)
        }
        override fun onError(message: String) = dispatch { recover(message, true) }
        override fun onNoCameraFound() = Unit
        override fun onCameraFound(device: UsbDevice) = Unit
        override fun onPropertyChanged(property: Int, value: Int) = Unit
        override fun onPropertyStateChanged(property: Int, enabled: Boolean) = Unit
        override fun onPropertyDescChanged(property: Int, values: IntArray) = Unit
        override fun onLiveViewStarted() = dispatch { if (phase == Phase.STARTING_LIVE || phase == Phase.LIVE) liveStarted() }
        override fun onLiveViewData(data: LiveViewData?) = dispatch { frame(data) }
        override fun onLiveViewStopped() = dispatch {
            if(phase == Phase.STOPPING_LIVE) { clearPreview(); transition(Phase.READY,"Live View arrêté") }
            else if(phase == Phase.LIVE) { clearPreview(); startLive() }
        }
        override fun onObjectAdded(handle: Int, format: Int) = dispatch {
            if(phase == Phase.CLOSING || phase == Phase.OPENING || !seen.add(handle)) return@dispatch
            if(seen.size > 256) seen.remove(seen.first())
            // JPEG (0x3801) or unspecified (some Canon events report undefined). Use JPEG-only camera mode for test.
            if(format != 0x3801 && format != 0x3000 && format != 0) { ui.log("Objet ignoré, format 0x${format.toString(16)}"); return@dispatch }
            if(objects.size >= 8) { ui.log("File de diagnostic pleine, objet $handle ignoré (carte SD)"); return@dispatch }
            objects.add(handle)
            if(phase != Phase.RETRIEVE) nextObject()
        }
        override fun onCapturedPictureReceived(objectHandle: Int, filename: String?, thumbnail: Bitmap?, bitmap: Bitmap?, orientation: Int) = dispatch {
            ui.log("Événement photo supplémentaire : ${filename ?: objectHandle}")
        }
        override fun onPictureRetrievalFailed(objectHandle: Int, reason: String) = dispatch { ui.log("Échec photo $objectHandle : $reason") }
        override fun onBulbStarted() = dispatch { ui.log("Pose Bulb démarrée — ne pas utiliser ce mode pendant les tests") }
        override fun onBulbStopped() = dispatch { ui.log("Pose Bulb terminée") }
    }
    /** Explicit normal exit. Do not interrupt a photo or leave a new session scheduled. */
    fun quitGracefully(onFinished: () -> Unit) { h.post {
        if (closed || exitCallback != null) return@post
        if (phase == Phase.CAPTURE || phase == Phase.RETRIEVE || currentHandle != null || objects.isNotEmpty()) {
            ui.log("Sortie refusée : attendre la fin de la capture/sauvegarde, puis réessayer")
            return@post
        }
        exitCallback = onFinished
        if (camera == null) { resetSession(); finishExit(onFinished) }
        else if (phase != Phase.CLOSING) beginClose("Fermeture propre avant de quitter", 0, false)
    } }
    private fun finishExit(onFinished: () -> Unit) {
        exitCallback = null
        closed = true
        h.removeCallbacks(ticker)
        thread.quitSafely()
        onFinished()
    }
    fun close() { h.post {
        if (!closed) {
            closed = true; h.removeCallbacks(ticker); resetSession(); thread.quitSafely()
        }
    } }
}
