package fr.photobooth.diagnostic

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** V0.1: USB discovery, temporary permission, open and release PTP interface. No PTP commands. */
class MainActivity : Activity() {
    private lateinit var usb: UsbManager
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var history: TextView
    private lateinit var permissionButton: Button
    private lateinit var testButton: Button
    private val worker = Executors.newSingleThreadExecutor()
    private val log = mutableListOf<String>()
    private var pendingDevice: String? = null
    private var testing = false
    private var permissionRegistered = false
    private var detachRegistered = false
    private val permissionAction get() = "$packageName.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val name = pendingDevice
            pendingDevice = null
            val device = name?.let { usb.deviceList[it] }
            // Read actual permission from UsbManager, even if the PendingIntent has no extras.
            when {
                device == null -> append("Autorisation : périphérique absent ou débranché.")
                usb.hasPermission(device) -> append("Autorisation USB accordée.")
                else -> append("Autorisation USB non accordée.")
            }
            refresh()
        }
    }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val pending = pendingDevice
                if (pending != null && !usb.deviceList.containsKey(pending)) {
                    pendingDevice = null
                }
                append("Déconnexion USB signalée par Android.")
                refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, IntentFilter(permissionAction), Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(detachReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED), Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(permissionReceiver, IntentFilter(permissionAction))
            @Suppress("DEPRECATION")
            registerReceiver(detachReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED))
        }
        permissionRegistered = true
        detachRegistered = true
        append("Diagnostic V0.1 démarré. Aucun ordre de prise de vue envoyé.")
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::usb.isInitialized && ::details.isInitialized) refresh()
    }

    override fun onDestroy() {
        if (permissionRegistered) unregisterReceiver(permissionReceiver)
        if (detachRegistered) unregisterReceiver(detachReceiver)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildUi() {
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Color.rgb(17, 24, 39)) }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(22))
        }
        scroll.addView(body)
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        fun text(value: String, size: Float, color: Int = Color.WHITE): TextView = TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(7), 0, dp(7))
            body.addView(this)
        }
        fun button(label: String, action: () -> Unit): Button = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
            body.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        text("PHOTOBOOTH · V0.1", 14f, Color.rgb(147, 197, 253))
        text("Diagnostic USB Canon", 28f)
        text("Branche le Canon allumé au hub, puis actualise.", 16f)
        status = text("Initialisation…", 19f)
        button("Actualiser les périphériques") { append("Actualisation manuelle."); refresh() }
        permissionButton = button("Autoriser l'accès au Canon") { requestCanonPermission() }
        testButton = button("Tester l'ouverture USB / interface PTP") { testConnection() }
        button("Copier le rapport complet") {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Photobooth V0.1", "${status.text}\n\n${details.text}\n\n${history.text}"))
            Toast.makeText(this, "Rapport copié", Toast.LENGTH_SHORT).show()
        }
        text("Périphériques et interfaces", 21f)
        details = text("", 14f, Color.rgb(226, 232, 240)).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        text("Journal des tests", 21f)
        history = text("", 14f, Color.rgb(203, 213, 225)).apply { setTextIsSelectable(true) }
        setContentView(scroll)
        scroll.requestApplyInsets()
    }

    private fun devices(): List<UsbDevice> = usb.deviceList.values.sortedWith(compareBy({ it.vendorId }, { it.productId }, { it.deviceName }))
    private fun canon(): UsbDevice? = devices().firstOrNull { it.vendorId == CANON_VID }
    private fun hex(value: Int, digits: Int = 4) = String.format(Locale.ROOT, "0x%0${digits}X", value)
    private fun append(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        log.add("[$time] $message")
        if (log.size > 200) log.removeAt(0)
        if (::history.isInitialized) history.text = log.joinToString("\n")
    }

    private fun refresh() {
        val devices = devices()
        val camera = devices.firstOrNull { it.vendorId == CANON_VID }
        val allowed = camera?.let { usb.hasPermission(it) } == true
        val host = packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        status.text = when {
            !host -> "Android ne déclare pas USB Host."
            camera == null -> "Aucun Canon détecté (${devices.size} périphérique(s) USB)."
            !allowed -> "Canon détecté · autorisation requise"
            else -> "Canon détecté · accès USB autorisé"
        }
        status.setTextColor(if (camera != null && allowed) Color.rgb(134, 239, 172) else Color.rgb(253, 224, 153))
        permissionButton.isEnabled = camera != null && !allowed && pendingDevice == null && !testing
        testButton.isEnabled = camera != null && allowed && !testing && pendingDevice == null
        details.text = buildString {
            appendLine("Tablette : ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("USB Host : $host")
            appendLine("Périphériques USB : ${devices.size}")
            if (devices.count { it.vendorId == CANON_VID } > 1) appendLine("Plusieurs Canon : premier périphérique sélectionné.")
            for (device in devices) {
                appendLine("\n${if (device.vendorId == CANON_VID) "[CANON]" else "[USB]"} ${device.productName ?: "Nom inconnu"}")
                appendLine("Fabricant : ${device.manufacturerName ?: "inconnu"}")
                appendLine("VID : ${hex(device.vendorId)} | PID : ${hex(device.productId)}")
                appendLine("Classe : ${hex(device.deviceClass, 2)}")
                appendLine("Autorisation : ${usb.hasPermission(device)}")
                appendLine("Interfaces : ${device.interfaceCount}")
                for (i in 0 until device.interfaceCount) {
                    val iface = device.getInterface(i)
                    appendLine("  Interface ${iface.id} (alt ${iface.alternateSetting})")
                    appendLine("  Class/Sub/Proto : ${hex(iface.interfaceClass, 2)}/${hex(iface.interfaceSubclass, 2)}/${hex(iface.interfaceProtocol, 2)}")
                    if (iface.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE) appendLine("  -> Interface image/PTP candidate")
                    for (j in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(j)
                        val direction = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                        val type = when (ep.type) {
                            UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
                            UsbConstants.USB_ENDPOINT_XFER_INT -> "INTERRUPT"
                            UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "CONTROL"
                            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOCHRONOUS"
                            else -> "UNKNOWN"
                        }
                        appendLine("    EP ${hex(ep.address, 2)} $direction $type max=${ep.maxPacketSize}")
                    }
                }
            }
        }
    }

    private fun requestCanonPermission() {
        val device = canon() ?: return
        if (usb.hasPermission(device)) { refresh(); return }
        pendingDevice = device.deviceName
        append("Demande d'autorisation Android pour VID ${hex(device.vendorId)}, PID ${hex(device.productId)}.")
        try {
            val intent = Intent(permissionAction).setPackage(packageName)
            val pi = PendingIntent.getBroadcast(this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            usb.requestPermission(device, pi)
        } catch (e: Exception) {
            pendingDevice = null
            append("Échec de la demande : ${e.javaClass.simpleName}: ${e.message}")
        }
        refresh()
    }

    private fun testConnection() {
        val device = canon() ?: return
        if (testing || !usb.hasPermission(device)) { refresh(); return }
        testing = true
        append("Test d'ouverture USB (sans transfert ni déclenchement)…")
        refresh()
        worker.execute {
            val messages = mutableListOf<String>()
            try {
                val connection = usb.openDevice(device)
                if (connection == null) {
                    messages.add("ÉCHEC : UsbManager.openDevice() a renvoyé null.")
                } else {
                    try {
                        messages.add("OK : connexion USB ouverte.")
                        val ptp = (0 until device.interfaceCount).map { device.getInterface(it) }
                            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE && (0 until it.endpointCount).any { j ->
                                val ep = it.getEndpoint(j); ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN
                            } && (0 until it.endpointCount).any { j ->
                                val ep = it.getEndpoint(j); ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT
                            } }
                        if (ptp == null) {
                            messages.add("ATTENTION : aucune interface image avec BULK IN et OUT. Examiner le rapport.")
                        } else {
                            // Do not forcibly detach a system driver in this initial diagnostic.
                            val claimed = connection.claimInterface(ptp, false)
                            if (claimed) {
                                try {
                                    messages.add("OK : interface PTP candidate ${ptp.id} réservée.")
                                } finally {
                                    val released = connection.releaseInterface(ptp)
                                    messages.add("Interface libérée : $released")
                                }
                            } else {
                                messages.add("ATTENTION : interface PTP non réservée (peut être utilisée par Android ou une autre app).")
                            }
                        }
                    } finally {
                        connection.close()
                        messages.add("Connexion USB fermée.")
                    }
                }
            } catch (e: Exception) {
                messages.add("ERREUR : ${e.javaClass.simpleName}: ${e.message}")
            }
            runOnUiThread {
                if (!isDestroyed) {
                    testing = false
                    messages.forEach { append(it) }
                    refresh()
                }
            }
        }
    }

    companion object { private const val CANON_VID = 0x04A9 }
}
