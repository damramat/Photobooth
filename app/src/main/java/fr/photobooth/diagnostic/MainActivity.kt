package fr.photobooth.diagnostic

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import fr.photobooth.diagnostic.camera.CanonEngine
import fr.photobooth.diagnostic.storage.PhotoStore
import fr.photobooth.diagnostic.session.SessionSequence
import fr.photobooth.diagnostic.session.SessionStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** Development console, not the final guest-facing UI. */
class MainActivity : Activity() {
    private lateinit var engine: CanonEngine
    private lateinit var store: PhotoStore
    private var exportFile: File? = null
    private lateinit var status: TextView
    private lateinit var metrics: TextView
    private lateinit var preview: ImageView
    private lateinit var photo: ImageView
    private lateinit var photoLabel: TextView
    private lateinit var history: TextView
    private lateinit var historyScroll: ScrollView
    private lateinit var capture: Button
    private lateinit var live: Button
    private lateinit var reconnect: Button
    private lateinit var quit: Button
    private lateinit var gallery: Button
    private lateinit var sessionStart: Button
    private lateinit var sessionStop: Button
    private lateinit var sessionResult: Button
    private lateinit var sessionStatus: TextView
    private lateinit var countdownOverlay: TextView
    private lateinit var sequence: SessionSequence
    private var engineCanCapture = false
    private var engineCanToggle = false
    private var engineLiveWanted = false
    private val sessionHandler = Handler(Looper.getMainLooper())
    private val sessionTicker = object : Runnable {
        override fun run() {
            if (!alive) return
            sequence.tick()
            sessionHandler.postDelayed(this, 100)
        }
    }
    private var alive = true
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.FRANCE)
    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == engine.permissionAction) engine.permissionResult(intent.getIntExtra("requestId",-1))
        }
    }
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE,UsbDevice::class.java)
                else intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (device != null && device.vendorId != 0x04A9) return
            when(intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> engine.attached()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> engine.detached(device?.deviceName)
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = PhotoStore(this)
        exportFile = savedInstanceState?.getString("exportFile")?.let { File(it) }
        buildUi()
        val sessions = SessionStore(this)
        sequence = SessionSequence(
            now = { SystemClock.elapsedRealtime() },
            capture = { done -> engine.captureForSession { result -> onUi { done(result) } } },
            persist = { id, files, done ->
                PhotoStore.io.execute {
                    val result = runCatching { sessions.save(id, files) }
                    onUi { done(result) }
                }
            },
            render = { view ->
                sessionStatus.text = view.text
                countdownOverlay.text = view.countdown?.toString().orEmpty()
                countdownOverlay.visibility = if (view.countdown != null) View.VISIBLE else View.GONE
                updateControls()
            },
            log = { append(it) }
        )
        engine = CanonEngine(this,object : CanonEngine.Ui {
            override fun state(text: String, canCapture: Boolean, canToggle: Boolean, liveWanted: Boolean) = onUi {
                status.text = text
                engineCanCapture = canCapture; engineCanToggle = canToggle; engineLiveWanted = liveWanted
                live.text = if(liveWanted) "Arrêter Live View" else "Démarrer Live View"
                sequence.readiness(canCapture && liveWanted)
                updateControls()
            }
            override fun log(text: String) = onUi { append(text) }
            override fun interrupted(reason: String) = onUi { sequence.stop("Séance interrompue : $reason") }
            override fun frame(bitmap: Bitmap?, done: () -> Unit) {
                runOnUiThread {
                    try { if(alive) preview.setImageBitmap(bitmap) } finally { done() }
                }
            }
            override fun stats(text: String) = onUi { metrics.text = text }
            override fun photo(bitmap: Bitmap?, label: String) = onUi { photo.setImageBitmap(bitmap); photoLabel.text = label }
        })
        registerPrivate(permissionReceiver, IntentFilter(engine.permissionAction))
        registerPrivate(usbReceiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
        capture.setOnClickListener { if (!sequence.active) engine.capture() }
        live.setOnClickListener { if (!sequence.active) engine.toggleLive() }
        sessionStart.setOnClickListener { sequence.start() }
        sessionStop.setOnClickListener { sequence.stop() }
        updateControls()
        sessionHandler.post(sessionTicker)
        append("Photobooth 0.4 · ES PTP Camera 1.0.3 · diagnostic + séances")
        engine.start()
    }
    private fun updateControls() {
        val active = sequence.active
        capture.isEnabled = engineCanCapture && !active
        live.isEnabled = engineCanToggle && !active
        reconnect.isEnabled = !active
        quit.isEnabled = !active
        gallery.isEnabled = !active
        sessionStart.isEnabled = engineCanCapture && engineLiveWanted && !active
        sessionStop.isEnabled = active
        sessionResult.isEnabled = !active && sequence.resultFiles().isNotEmpty()
    }
    private fun onUi(block: () -> Unit) { runOnUiThread { if(alive) block() } }
    private fun registerPrivate(receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver,filter)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && ::engine.isInitialized) engine.attached()
    }
    private fun dp(value: Int) = (value*resources.displayMetrics.density+0.5f).toInt()
    private fun text(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(dp(6),dp(3),dp(6),dp(3))
    }
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(17,24,39))
        }
        // Respect navigation/status bar insets even with target SDK 37.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if(Build.VERSION.SDK_INT>=30) {
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left+dp(8),bars.top+dp(6),bars.right+dp(8),bars.bottom+dp(6))
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft+dp(8),insets.systemWindowInsetTop+dp(6),insets.systemWindowInsetRight+dp(8),insets.systemWindowInsetBottom+dp(6))
            }
            insets
        }
        root.addView(text("PHOTOBOOTH V0.4 — Canon USB / PTP",20f))
        status = text("Recherche du Canon…",16f,Color.rgb(145,220,180)); root.addView(status)
        metrics = text("Statistiques en attente",12f,Color.LTGRAY); root.addView(metrics)
        val controls=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        fun button(label:String) = Button(this).apply { text=label; isAllCaps=false; textSize=13f }
        capture=button("Prendre une photo").apply { isEnabled=false }
        live=button("Arrêter Live View").apply { isEnabled=false }
        reconnect=button("Reconnecter")
        quit=button("Quitter proprement")
        quit.setOnClickListener { engine.quitGracefully { onUi { finish() } } }
        for(b in listOf(capture,live,reconnect,quit)) controls.addView(b,LinearLayout.LayoutParams(0,dp(54),1f))
        reconnect.setOnClickListener { engine.reconnect() }; root.addView(controls)
        val sessionControls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sessionStart = button("Séance 3 photos").apply { isEnabled = false }
        sessionStop = button("Arrêter séance").apply { isEnabled = false }
        sessionResult = button("Résultat séance").apply { isEnabled = false }
        sessionResult.setOnClickListener { showSessionResult() }
        sessionControls.addView(sessionStart); sessionControls.addView(sessionStop); sessionControls.addView(sessionResult)
        sessionStatus = text("Séance automatique : 3 photos · 5 s", 13f, Color.rgb(145,220,180))
        sessionControls.addView(sessionStatus, LinearLayout.LayoutParams(0,-2,1f))
        root.addView(sessionControls)
        val images=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        fun image() = ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
        val lv=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        lv.addView(text("Live View",14f)); preview=image(); preview.contentDescription="Aperçu en direct"
        val previewStack = FrameLayout(this)
        previewStack.addView(preview, FrameLayout.LayoutParams(-1,-1))
        countdownOverlay = text("", 80f).apply {
            gravity = Gravity.CENTER; setBackgroundColor(Color.argb(110,0,0,0))
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        previewStack.addView(countdownOverlay, FrameLayout.LayoutParams(-1,-1))
        lv.addView(previewStack,LinearLayout.LayoutParams(-1,0,1f))
        val result=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        result.addView(text("Dernier JPEG sauvegardé (aperçu)",14f)); photo=image(); photo.contentDescription="Dernière photo reçue"
        result.addView(photo,LinearLayout.LayoutParams(-1,0,1f))
        photoLabel=text("Aucune photo reçue",12f); photoLabel.maxLines=4; result.addView(photoLabel)
        images.addView(lv,LinearLayout.LayoutParams(0,-1,2f)); images.addView(result,LinearLayout.LayoutParams(0,-1,1f).apply { leftMargin=dp(6) })
        root.addView(images,LinearLayout.LayoutParams(-1,0,1f))
        val logHeader=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        logHeader.addView(text("Journal technique",14f),LinearLayout.LayoutParams(0,-2,1f))
        val copy=button("Copier le rapport")
        gallery=button("Galerie locale")
        gallery.setOnClickListener { showGallery() }
        logHeader.addView(gallery); logHeader.addView(copy); root.addView(logHeader)
        history=text("",11f,Color.LTGRAY).apply { typeface=android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
        historyScroll=ScrollView(this).apply { setBackgroundColor(Color.rgb(9,15,28)); addView(history) }
        root.addView(historyScroll,LinearLayout.LayoutParams(-1,dp(120)))
        copy.setOnClickListener {
            val report="Photobooth V0.4 | Android ${Build.VERSION.RELEASE} | ${Build.MODEL}\n${status.text}\n${metrics.text}\n${lines.joinToString("\n")}" 
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Photobooth diagnostic",report))
            Toast.makeText(this,"Rapport copié",Toast.LENGTH_SHORT).show()
        }
        setContentView(root); root.requestApplyInsets()
    }
    private fun displayName(file: File): String = file.name.split('_', limit=3).getOrElse(2) { file.name }
    private fun showSessionResult() {
        val files = sequence.resultFiles()
        if (sequence.active || files.isEmpty()) return
        PhotoStore.io.execute {
            val previews = files.map { file ->
                try { store.preview(file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            }
            onUi {
                // Ignore an obsolete result if a new session started during loading.
                if (!sequence.active && sequence.resultFiles() == files) {
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    files.forEachIndexed { index, file ->
                        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        val image = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setBackgroundColor(Color.BLACK)
                            setImageBitmap(previews[index])
                            contentDescription = "Photo ${index+1}"
                        }
                        column.addView(image, LinearLayout.LayoutParams(-1, dp(160)))
                        val label = text("Photo ${index+1} · ${displayName(file)}", 12f, Color.GRAY)
                        column.addView(label)
                        row.addView(column, LinearLayout.LayoutParams(0,-2,1f))
                    }
                    AlertDialog.Builder(this).setTitle("Résultat de la séance — ${files.size} JPEG")
                        .setView(row).setPositiveButton("Fermer",null).show()
                }
            }
        }
    }
    private fun showGallery() {
        PhotoStore.io.execute {
            val files = store.files()
            onUi {
                if (files.isEmpty()) {
                    AlertDialog.Builder(this).setTitle("Galerie locale").setMessage("Aucun JPEG sauvegardé.")
                        .setPositiveButton("Fermer",null).show()
                } else {
                    val names = files.map { "${displayName(it)} — ${it.length()} octets — ${clock.format(Date(it.lastModified()))}" }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Galerie locale : ${files.size} JPEG")
                        .setItems(names) { _, i -> showStoredPhoto(files[i]) }.setNegativeButton("Fermer",null).show()
                }
            }
        }
    }
    private fun showStoredPhoto(file: File) {
        PhotoStore.io.execute {
            val bitmap = try { store.preview(file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            onUi {
                val view = ImageView(this).apply {
                    setImageBitmap(bitmap); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.BLACK); maxHeight = dp(320)
                }
                AlertDialog.Builder(this).setTitle(displayName(file)).setView(view)
                    .setMessage(if (bitmap == null) "Aperçu indisponible — original conservé." else "${file.length()} octets · JPEG original")
                    .setPositiveButton("Exporter le JPEG") { _, _ ->
                        exportFile = file
                        try {
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE); type = "image/jpeg"; putExtra(Intent.EXTRA_TITLE, file.name)
                            }, 301)
                        } catch (e: Exception) { exportFile = null; append("Export impossible : ${e.message}") }
                    }.setNeutralButton("Galerie") { _, _ -> showGallery() }.setNegativeButton("Fermer",null).show()
            }
        }
    }
    @Deprecated("Uses Android's document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode != 301) return
        val file = exportFile; exportFile = null
        val uri = data?.data
        if (resultCode != RESULT_OK || file == null || uri == null) return
        PhotoStore.io.execute {
            val result = runCatching {
                val output = contentResolver.openOutputStream(uri,"w") ?: error("Destination inaccessible")
                output.use { out -> file.inputStream().use { input -> input.copyTo(out) } }
            }
            onUi {
                val msg = if (result.isSuccess) "JPEG exporté sans recompression" else "Échec export : ${result.exceptionOrNull()?.message}"
                append(msg); Toast.makeText(this,msg,Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun append(message: String) {
        lines.addLast("${clock.format(Date())} $message")
        while(lines.size>250) lines.removeFirst()
        history.text=lines.joinToString("\n")
        historyScroll.post { if(alive) historyScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState); exportFile?.let { outState.putString("exportFile", it.path) }
    }
    override fun onStop() {
        if (::sequence.isInitialized) sequence.stop("Application passée en arrière-plan — séance arrêtée")
        super.onStop()
    }
    override fun onDestroy() {
        alive=false
        sessionHandler.removeCallbacks(sessionTicker)
        if(::engine.isInitialized) {
            unregisterReceiver(permissionReceiver); unregisterReceiver(usbReceiver); engine.close()
        }
        super.onDestroy()
    }
}
