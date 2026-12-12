package fr.photobooth.diagnostic

import android.app.Activity
import fr.photobooth.diagnostic.admin.AdminUi
import fr.photobooth.diagnostic.sync.SyncSettings
import fr.photobooth.diagnostic.sync.SyncWorker
import fr.photobooth.diagnostic.event.EventStore
import fr.photobooth.diagnostic.event.EventProfile
import fr.photobooth.diagnostic.event.EventArchive
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.text.InputFilter
import android.text.TextWatcher
import android.text.Editable
import android.text.method.DigitsKeyListener
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.text.InputType
import android.view.WindowInsetsController
import android.widget.EditText
import fr.photobooth.diagnostic.guest.GuestScreen
import fr.photobooth.diagnostic.guest.GuestSettings
import fr.photobooth.diagnostic.guest.GuestMode
import fr.photobooth.diagnostic.guest.CountdownAnimation
import fr.photobooth.diagnostic.guest.BackdropPage
import fr.photobooth.diagnostic.guest.BackdropStyle
import fr.photobooth.diagnostic.guest.BackdropStore
import android.widget.AdapterView
import fr.photobooth.diagnostic.session.MontageStore
import fr.photobooth.diagnostic.session.MontageSettings
import fr.photobooth.diagnostic.session.MontageEditor
import android.widget.Spinner
import android.widget.ArrayAdapter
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

/** One activity and one CanonEngine shared by guest and diagnostic modes. */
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
    private lateinit var guest: GuestScreen
    private lateinit var guestSettings: GuestSettings
    private lateinit var events: EventStore
    private lateinit var syncSettings: SyncSettings
    private lateinit var syncWorker: SyncWorker
    private var syncStatus: TextView? = null
    private lateinit var activeEvent: EventStore.Event
    private lateinit var eventLabel: TextView
    private var allGallery = true
    private var exportEventId: String? = null
    private var exportingEvent = false
    private var backdropGeneration = 0L
    private var guestMode = GuestMode.CLASSIC
    private var montageEditor: MontageEditor? = null
    private val backdropBitmaps = mutableMapOf<BackdropPage, Bitmap?>()
    private var backdropBusy = false
    private lateinit var adminRoot: LinearLayout
    private lateinit var adminUi: AdminUi
    private lateinit var adminBody: FrameLayout
    private lateinit var diagnosticPage: LinearLayout
    private val navigation = linkedMapOf<String, Button>()
    private var adminPage = "diagnostic"
    private var adminRequest = 0L
    private var settingsDraftDirty:(()->Boolean)? = null
    private val galleryIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var shell: FrameLayout
    private var adminMode = false
    private var originalBrightness: Float? = null
    private var guestNeedsLive = false
    private lateinit var returnToGuests: Button
    private lateinit var settingsButton: Button
    private var guestResultToken = 0L
    private var pinDialog: AlertDialog? = null
    private var failedPins = 0
    private var pinBlockedUntil = 0L
    private val guestTimeout = Runnable {
        if (alive && !adminMode && guest.page == GuestScreen.Page.RESULT) showGuestHome()
    }
    private var canonDetected = false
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
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    canonDetected = device?.vendorId == 0x04A9 || hasCanonUsb()
                    engine.attached()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    canonDetected = hasCanonUsb(device?.deviceName)
                    engine.detached(device?.deviceName)
                }
            }
            updateControls()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = PhotoStore(this)
        exportFile = savedInstanceState?.getString("exportFile")?.let { File(it) }
        events = EventStore(this); activeEvent = events.active()
        syncSettings = SyncSettings(this)
        syncWorker = SyncWorker(this,syncSettings) { state -> onUi { if(adminPage=="sync") syncStatus?.text=formatSync(state) } }
        guestSettings = GuestSettings(this, activeEvent.id)
        exportEventId = savedInstanceState?.getString("exportEventId")
        canonDetected = hasCanonUsb()
        buildUi()
        loadBackdrops()
        val sessions = SessionStore(this)
        sequence = SessionSequence(
            now = { SystemClock.elapsedRealtime() },
            capture = { done -> engine.captureForSession { result -> onUi { done(result) } } },
            persist = { id, files, done ->
                val eventId = activeEvent.id
                PhotoStore.io.execute {
                    val result = runCatching { sessions.save(id, files, eventId) }
                    onUi { done(result) }
                }
            },
            render = { view ->
                sessionStatus.text = view.text
                countdownOverlay.text = view.countdown?.toString().orEmpty()
                countdownOverlay.visibility = if (view.countdown != null) View.VISIBLE else View.GONE
                updateControls()
                if (!adminMode && guest.page == GuestScreen.Page.LIVE) {
                    if (view.phase == SessionSequence.Phase.FINISHED) showGuestResult(view)
                    else guest.render(view)
                }
            },
            log = { append(it) }
        )
        engine = CanonEngine(this,object : CanonEngine.Ui {
            override fun state(text: String, canCapture: Boolean, canToggle: Boolean, liveWanted: Boolean) = onUi {
                status.text = text
                canonDetected = hasCanonUsb()
                engineCanCapture = canCapture; engineCanToggle = canToggle; engineLiveWanted = liveWanted
                live.text = if(liveWanted) "Arrêter Live View" else "Démarrer Live View"
                sequence.readiness(canCapture && liveWanted)
                if (!adminMode && guestNeedsLive) {
                    if (liveWanted) guestNeedsLive = false
                    else if (canToggle) { guestNeedsLive = false; engine.toggleLive() }
                }
                updateControls()
            }
            override fun log(text: String) = onUi { append(text) }
            override fun exposureFinished() = onUi { if (!adminMode) guest.exposureFinished() }
            override fun interrupted(reason: String) = onUi { sequence.stop("Séance interrompue : $reason") }
            override fun frame(bitmap: Bitmap?, done: () -> Unit) {
                runOnUiThread {
                    try {
                        if (alive) {
                            if (adminMode) preview.setImageBitmap(bitmap)
                            else guest.frame(bitmap)
                        }
                    } finally { done() }
                }
            }
            override fun stats(text: String) = onUi { metrics.text = text }
            override fun photo(bitmap: Bitmap?, label: String) = onUi {
                photo.setImageBitmap(bitmap); photoLabel.text = label
                if (!adminMode) guest.photo(bitmap)
            }
        })
        registerPrivate(permissionReceiver, IntentFilter(engine.permissionAction))
        registerPrivate(usbReceiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
        capture.setOnClickListener { if (!sequence.active && !exportingEvent) engine.capture() }
        live.setOnClickListener { if (!sequence.active) engine.toggleLive() }
        sessionStart.setOnClickListener { if(!exportingEvent) sequence.start(guestSettings.classicDelays) }
        sessionStop.setOnClickListener { sequence.stop() }
        updateControls()
        sessionHandler.post(sessionTicker)
        append("Photobooth 0.9 · ES PTP Camera 1.0.3 · invités + administration")
        engine.start()
        applyWindowMode()
        syncWorker.start()
        // First installation has no default PIN. Owner must set one before guest captures.
        if (!guestSettings.hasPin) shell.post { if (alive && !isFinishing && !guestSettings.hasPin) requestAdmin() }
    }
    private fun updateControls() {
        val active = sequence.active
        if (::syncWorker.isInitialized) syncWorker.pauseForCapture(active || exportingEvent)
        capture.isEnabled = engineCanCapture && !active && !exportingEvent
        live.isEnabled = engineCanToggle && !active
        reconnect.isEnabled = !active
        quit.isEnabled = !active && !exportingEvent
        gallery.isEnabled = !active
        sessionStart.isEnabled = engineCanCapture && engineLiveWanted && !active && !exportingEvent
        sessionStop.isEnabled = active
        sessionResult.isEnabled = !active && sequence.resultFiles().isNotEmpty()
        returnToGuests.isEnabled = !active && !exportingEvent
        settingsButton.isEnabled = !active
        navigation.values.forEach { it.isEnabled = !active }
        val diagnostic = status.text.toString()
        val unavailable = !canonDetected || listOf("Canon absent", "Canon déconnecté", "Autorisation USB refusée", "Autorisation USB nécessaire", "Demande USB impossible", "Trois tentatives", "Reconnexion suspendue").any { diagnostic.startsWith(it) }
        guest.readiness(engineCanCapture && engineLiveWanted && !active && !exportingEvent, guestSettings.hasPin, unavailable)
    }
    private fun hasCanonUsb(excluding: String? = null): Boolean =
        (getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.any { it.vendorId == 0x04A9 && it.deviceName != excluding }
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
        adminUi = AdminUi(this)
        val root = adminUi.column().apply { setBackgroundColor(adminUi.bg) }
        val console = adminUi.column(12)
        diagnosticPage = console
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
        val header = adminUi.row()
        val headerTitle=adminUi.header("Photobooth", "Administration · V0.10")
        eventLabel=adminUi.label("Événement : ${activeEvent.name}",13f,adminUi.accent)
        adminUi.add(headerTitle,eventLabel,3)
        header.addView(headerTitle, LinearLayout.LayoutParams(0,-2,1f))
        returnToGuests = adminUi.button("Mode invités",true) { if (!sequence.active) requestAdminNavigation { leaveAdmin() } }
        header.addView(returnToGuests); root.addView(header,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(12),dp(8),dp(12),dp(12)) })
        val content = adminUi.row().apply { gravity=Gravity.TOP }
        val nav = adminUi.column(8).apply { background=adminUi.rounded(adminUi.surface) }
        fun item(id:String,title:String,action:()->Unit): Button = adminUi.button(title) { requestAdminNavigation(action) }.also {
            navigation[id]=it; adminUi.add(nav,it,6)
        }
        item("diagnostic","Diagnostic") { showDiagnostic() }
        item("events","Événements") { showEvents() }
        settingsButton=item("settings","Prise de vue") { showSettings() }
        item("backgrounds","Fonds interface") { showBackdropSettings() }
        item("montages","Modèles de planche") { showMontageModes() }
        item("gallery","Galerie") { showGallery() }
        item("sync","Synchronisation") { showSyncSettings() }
        item("security","Sécurité / PIN") { showSecurity() }
        adminBody=FrameLayout(this)
        val horizontal = resources.configuration.screenWidthDp >= 700
        if(horizontal) {
            content.addView(adminUi.scroll(nav),LinearLayout.LayoutParams(dp(190),-1).apply { rightMargin=dp(8) })
            content.addView(adminBody,LinearLayout.LayoutParams(0,-1,1f))
            root.addView(content,LinearLayout.LayoutParams(-1,0,1f))
        } else {
            val strip=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
            navigation.values.forEach { nav.removeView(it); strip.addView(it,LinearLayout.LayoutParams(-2,-2).apply { rightMargin=dp(6) }) }
            root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled=false; addView(strip) })
            root.addView(adminBody,LinearLayout.LayoutParams(-1,0,1f))
        }
        val connectionCard=adminUi.card("Connexion Canon", "État et performances en temps réel")
        status = text("Recherche du Canon…",16f,Color.rgb(145,220,180)); connectionCard.addView(status)
        metrics = text("Statistiques en attente",12f,Color.LTGRAY); connectionCard.addView(metrics)
        console.addView(connectionCard)
        val controls=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        fun button(label:String) = adminUi.button(label)
        capture=button("Prendre une photo").apply { isEnabled=false }
        live=button("Arrêter Live View").apply { isEnabled=false }
        reconnect=button("Reconnecter")
        quit=button("Quitter proprement")
        quit.setOnClickListener { engine.quitGracefully { onUi { finish() } } }
        adminUi.pair(controls,capture,live,reconnect,quit)
        reconnect.setOnClickListener { engine.reconnect() }; adminUi.add(console,controls)
        val sessionControls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sessionStart = button("Séance 3 photos").apply { isEnabled = false }
        sessionStop = button("Arrêter séance").apply { isEnabled = false }
        sessionResult = button("Résultat séance").apply { isEnabled = false }
        sessionResult.setOnClickListener { showSessionResult() }
        adminUi.pair(sessionControls,sessionStart,sessionStop,sessionResult)
        sessionStatus = text("Séance de diagnostic · délais classiques", 13f, Color.rgb(145,220,180))
        adminUi.add(console,sessionControls); console.addView(sessionStatus)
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
        console.addView(images,LinearLayout.LayoutParams(-1,0,1f))
        val logHeader=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        logHeader.addView(text("Journal technique",14f),LinearLayout.LayoutParams(0,-2,1f))
        val copy=button("Copier le rapport")
        gallery=button("Galerie locale")
        gallery.setOnClickListener { requestAdminNavigation { showGallery() } }
        logHeader.addView(gallery); logHeader.addView(copy); console.addView(logHeader)
        history=text("",11f,Color.LTGRAY).apply { typeface=android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
        historyScroll=ScrollView(this).apply { background=adminUi.rounded(0xff0d131b.toInt()); addView(history) }
        console.addView(historyScroll,LinearLayout.LayoutParams(-1,dp(120)))
        copy.setOnClickListener {
            val report="Photobooth V0.10 | Android ${Build.VERSION.RELEASE} | ${Build.MODEL}\n${status.text}\n${metrics.text}\n${lines.joinToString("\n")}" 
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Photobooth diagnostic",report))
            Toast.makeText(this,"Rapport copié",Toast.LENGTH_SHORT).show()
        }
        adminRoot = root
        showDiagnostic()
        guest = GuestScreen(this, start = { mode -> startGuestSession(mode) }, stop = { sequence.stop(allowResume = true) },
            admin = { requestAdmin() }, home = { showGuestHome() }, resume = { resumeGuestSession() },
            flashReady = { id, index -> sequence.flashReady(id,index) }, flashBrightness = { setFlashBrightness(it) })
        guest.welcome(guestSettings.title, guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation); guest.mirrorLive(guestSettings.mirror); guest.countdownSound(guestSettings.sound)
        shell = FrameLayout(this).apply {
            addView(adminRoot, FrameLayout.LayoutParams(-1,-1)); addView(guest, FrameLayout.LayoutParams(-1,-1))
        }
        adminRoot.visibility = View.GONE
        setContentView(shell); shell.requestApplyInsets()
    }
    private fun showAdminPage(id:String,view:View) {
        adminRequest++
        settingsDraftDirty=null
        currentFocus?.let { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken,0); it.clearFocus() }
        adminPage=id
        if(id!="sync") syncStatus=null
        adminBody.removeAllViews()
        adminBody.addView(view,FrameLayout.LayoutParams(-1,-1))
        navigation.forEach { (key,b) ->
            b.backgroundTintList=android.content.res.ColorStateList.valueOf(if(key==id) adminUi.accent else adminUi.raised)
            b.setTextColor(if(key==id) adminUi.bg else adminUi.ink)
        }
    }
    private fun showDiagnostic() = showAdminPage("diagnostic",diagnosticPage)
    private fun requestAdminNavigation(action:()->Unit) {
        if(sequence.active || backdropBusy) return
        val editor=montageEditor
        if(editor!=null) editor.requestClose(action)
        else if(settingsDraftDirty?.invoke()==true) AlertDialog.Builder(this).setTitle("Réglages non enregistrés")
            .setMessage("Quitter cette page sans appliquer les modifications ?").setNegativeButton("Rester",null)
            .setPositiveButton("Abandonner") { _,_->action() }.show()
        else action()
    }
    private fun formatSync(s:SyncWorker.State):String = "${s.message}\n${s.pending} en attente · ${s.sent} confirmées · ${s.incomplete} incomplètes ou sans planche (non envoyées) · ${s.removed} retirées du VPS"
    private fun showSyncSettings() {
        val saved=syncSettings.get()
        val eventId=activeEvent.id
        val body=adminUi.column(16)
        body.addView(adminUi.header("Synchronisation", "Le photobooth reste utilisable sans Internet. Les originaux ne sont jamais supprimés après envoi."))
        val stateCard=adminUi.card("État des événements autorisés")
        syncStatus=adminUi.label(formatSync(syncWorker.state),15f,adminUi.accent)
        stateCard.addView(syncStatus!!)
        adminUi.add(stateCard,adminUi.button("Relancer maintenant") { syncWorker.wake() })
        adminUi.add(body,stateCard,12)
        val card=adminUi.card("Connexion au VPS", "Adresse HTTPS sans chemin, avec un certificat reconnu par Android.")
        val url=EditText(this).apply { setSingleLine(true); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; hint="https://photos.exemple.fr"; setText(saved.url) }
        val key=EditText(this).apply { setSingleLine(true); inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; hint="Clé API du serveur"; setText(saved.key) }
        adminUi.add(card,adminUi.label("Adresse du serveur",13f,adminUi.muted)); adminUi.add(card,url)
        adminUi.add(card,adminUi.label("Clé API (différente du PIN)",13f,adminUi.muted)); adminUi.add(card,key)
        val enabled=CheckBox(this).apply { text="Activer les envois automatiques"; isChecked=saved.enabled }
        val event=CheckBox(this).apply { text="Autoriser l’événement : ${activeEvent.name}"; isChecked=eventId in saved.events }
        adminUi.add(card,enabled); adminUi.add(card,event)
        adminUi.add(card,adminUi.label("Attention : toutes les séances complètes déjà enregistrées de cet événement seront éligibles et disposeront d’un lien privé de partage. Pour autoriser un autre événement, activez-le puis revenez ici.",13f,adminUi.muted))
        fun save() {
            val result=runCatching { syncSettings.save(url.text.toString(),key.text.toString(),enabled.isChecked,eventId,event.isChecked) }
            if(result.isSuccess) { Toast.makeText(this,"Réglages enregistrés",Toast.LENGTH_SHORT).show(); syncWorker.wake(); showSyncSettings() }
            else Toast.makeText(this,result.exceptionOrNull()?.message ?: "Réglages invalides",Toast.LENGTH_LONG).show()
        }
        adminUi.add(card,adminUi.button("Enregistrer",true) {
            val changed=runCatching { if(url.text.isBlank()) "" else fr.photobooth.diagnostic.sync.SyncProtocol.url(url.text.toString()) }.getOrNull()!=saved.url
            if((enabled.isChecked && event.isChecked && (!saved.enabled || eventId !in saved.events || changed)) || (changed && saved.events.isNotEmpty())) {
                AlertDialog.Builder(this).setTitle("Confirmer la destination et les envois")
                    .setMessage("Les séances complètes autorisées pourront être transférées. Un changement d’adresse retire les autres autorisations. Aucun JPEG local ne sera effacé.")
                    .setNegativeButton("Annuler",null).setPositiveButton("Confirmer") { _,_->save() }.show()
            } else save()
        })
        adminUi.add(card,adminUi.button("Tester la connexion enregistrée") {
            Toast.makeText(this,"Test HTTPS en cours",Toast.LENGTH_SHORT).show()
            syncWorker.test { message -> onUi { Toast.makeText(this,message,Toast.LENGTH_LONG).show() } }
        })
        adminUi.add(body,card,12)
        val disk=adminUi.card("Stockage et galeries · ${activeEvent.name}","Les quotas concernent les fichiers distants, y compris les envois incomplets. Modifier la durée agit aussi sur les liens déjà publiés.")
        fun gib(bytes:Long)=String.format(Locale.FRANCE,"%.2f Gio",bytes/1073741824.0)
        val local=android.os.StatFs(filesDir.absolutePath)
        adminUi.add(disk,adminUi.label("Tablette (partition interne) : ${gib(local.availableBytes)} disponibles / ${gib(local.totalBytes)}",14f,adminUi.muted))
        val stats=adminUi.label("VPS : cliquez sur Actualiser",14f,adminUi.accent)
        adminUi.add(disk,stats)
        val days=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER; setSingleLine(true); hint="Durée (1–365 jours)"; isEnabled=false }
        val quota=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER; setSingleLine(true); hint="Quota (1–20480 Mio)"; isEnabled=false }
        adminUi.add(disk,adminUi.label("Disponibilité depuis publication (jours)",13f,adminUi.muted)); adminUi.add(disk,days)
        adminUi.add(disk,adminUi.label("Quota de l’événement (Mio)",13f,adminUi.muted)); adminUi.add(disk,quota)
        var busy=false
        var loaded=false
        fun remote(config:org.json.JSONObject?=null) {
            if(busy) return
            busy=true; stats.text="Consultation du VPS…"; days.isEnabled=false; quota.isEnabled=false
            val token=adminRequest
            syncWorker.admin(eventId,json=config) { reply,error -> onUi {
                if(!adminMode || adminRequest!=token) return@onUi
                busy=false
                if(reply==null) { stats.text=error ?: "VPS inaccessible"; loaded=false; return@onUi }
                loaded=true; days.isEnabled=true; quota.isEnabled=true
                days.setText(reply.optInt("retentionDays").toString()); quota.setText(reply.optInt("quotaMib").toString())
                stats.text="VPS : ${gib(reply.optLong("freeBytes"))} libres / ${gib(reply.optLong("totalBytes"))}\nRéserve : ${gib(reply.optLong("reserveBytes"))} · Photobooth : ${gib(reply.optLong("storedBytes"))} / ${gib(reply.optLong("maxBytes"))}\nÉvénement : ${gib(reply.optLong("eventBytes"))} · ${reply.optLong("eventFiles")} fichiers\n${reply.optLong("completed")} séances confirmées · ${reply.optLong("deleted")} retirées"
            } }
        }
        adminUi.add(disk,adminUi.button("Actualiser le stockage VPS") { remote() })
        adminUi.add(disk,adminUi.button("Appliquer durée et quota",true) {
            if(!loaded || busy) return@button
            val d=days.text.toString().toIntOrNull(); val q=quota.text.toString().toIntOrNull()
            if(d==null || d !in 1..365 || q==null || q !in 1..20480) Toast.makeText(this,"Durée ou quota invalide",Toast.LENGTH_LONG).show()
            else AlertDialog.Builder(this).setTitle("Modifier les règles de cet événement ?").setMessage("La durée s’applique aux liens existants non révoqués. Aucun fichier ne sera effacé.").setNegativeButton("Annuler",null).setPositiveButton("Appliquer") { _,_-> remote(org.json.JSONObject().put("retentionDays",d).put("quotaMib",q)) }.show()
        }); adminUi.add(body,disk,12)
        val recovery=adminUi.card("Maintenance", "Si le serveur est restauré ou réinstallé, revérifiez les accusés de réception locaux.")
        adminUi.add(recovery,adminUi.button("Revérifier toutes les séances") {
            AlertDialog.Builder(this).setTitle("Réinitialiser les accusés locaux ?").setMessage("Les fichiers ne seront pas supprimés. Les séances autorisées seront vérifiées à nouveau sur le serveur.")
                .setNegativeButton("Annuler",null).setPositiveButton("Revérifier") { _,_-> syncWorker.resetReceipts { msg -> onUi { Toast.makeText(this,msg,Toast.LENGTH_LONG).show() } } }.show()
        }); adminUi.add(body,recovery,12)
        showAdminPage("sync",adminUi.scroll(body))
        settingsDraftDirty={ url.text.toString()!=saved.url || key.text.toString()!=saved.key || enabled.isChecked!=saved.enabled || event.isChecked!=(eventId in saved.events) }
    }
    private fun showEvents() {
        if(!adminMode || sequence.active) return
        val body=adminUi.column(16)
        body.addView(adminUi.header("Événements", "Préparez vos mariages séparément. La configuration active s’applique aux invités."))
        adminUi.add(body,adminUi.button("Créer un événement",true) { editEvent(null) },12)
        events.all().forEach { event ->
            val selected=event.id==activeEvent.id
            val card=adminUi.card(event.name,if(selected) "ACTIF · les prochaines séances seront associées ici" else "Configuration enregistrée")
            if(!selected) adminUi.add(card,adminUi.button("Activer cet événement",true) {
                AlertDialog.Builder(this).setTitle("Activer ${event.name} ?")
                    .setMessage("Les réglages actuels et les photos des autres événements sont conservés.")
                    .setNegativeButton("Annuler",null).setPositiveButton("Activer") { _,_-> activateEvent(event.id) }.show()
            })
            val actions=adminUi.row()
            adminUi.pair(actions,adminUi.button("Renommer") { editEvent(event) },adminUi.button("Séances") { showEventSessions(event.id,0) })
            adminUi.add(card,actions); adminUi.add(card,adminUi.button("Exporter l’événement (ZIP)") { chooseEventExport(event) })
            adminUi.add(body,card,12)
        }
        adminUi.add(body,adminUi.label("Les anciennes séances indexées appartiennent à l’événement initial. Les JPEG sans séance (tests manuels ou récupération après arrêt brutal) restent dans la galerie globale.",13f,adminUi.muted),16)
        showAdminPage("events",adminUi.scroll(body))
    }
    private fun editEvent(event:EventStore.Event?) {
        val input=EditText(this).apply { setSingleLine(true); hint="Nom de l’événement"; filters=arrayOf(InputFilter.LengthFilter(80)); setText(event?.name.orEmpty()); selectAll() }
        val dialog=AlertDialog.Builder(this).setTitle(if(event==null) "Nouvel événement" else "Renommer l’événement")
            .setView(dialogFields(input)).setNegativeButton("Annuler",null).setPositiveButton("Enregistrer",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val result=runCatching { if(event==null) events.create(input.text.toString()) else { events.rename(event.id,input.text.toString()); event } }
                if(result.isFailure) input.error=result.exceptionOrNull()?.message ?: "Nom invalide"
                else { activeEvent=events.active(); eventLabel.text="Événement : ${activeEvent.name}"; dialog.dismiss(); showEvents() }
            }
        }
        dialog.show()
    }
    private fun activateEvent(id:String) {
        if(!adminMode || sequence.active || backdropBusy || montageEditor!=null) return
        try {
            // Construct settings before committing the change; the PIN always comes from the same global store.
            val next=GuestSettings(this,id)
            events.activate(id); activeEvent=events.active(); guestSettings=next
            eventLabel.text="Événement : ${activeEvent.name}"
            guestResultToken++; sessionHandler.removeCallbacks(guestTimeout); sequence.clearResult()
            guest.showHome(); guest.welcome(next.title,next.subtitle); guest.countdownAnimation(next.animation); guest.mirrorLive(next.mirror); guest.countdownSound(next.sound)
            backdropBitmaps.clear(); applyBackdrops(); loadBackdrops(); allGallery=false
            append("Événement actif : ${activeEvent.name}"); showEvents(); updateControls()
        } catch(e:Exception) { Toast.makeText(this,"Activation impossible : ${e.message}",Toast.LENGTH_LONG).show() }
    }
    private fun showEventSessions(id:String, requestedPage:Int) {
        if(!adminMode || sequence.active) return
        val event=events.all().firstOrNull { it.id==id } ?: return
        val body=adminUi.column(12)
        body.addView(adminUi.header("Séances · ${event.name}","Photos originales et planches conservées par séance."))
        val info=adminUi.label("Chargement…",14f,adminUi.muted); adminUi.add(body,info)
        val list=adminUi.column(); body.addView(adminUi.scroll(list),LinearLayout.LayoutParams(-1,0,1f))
        val footer=adminUi.row(); body.addView(footer)
        adminUi.add(body,adminUi.button("Retour aux événements") { showEvents() })
        showAdminPage("events",body); val token=adminRequest
        galleryIo.execute {
            val records=SessionStore(this).all().filter { it.eventId==id }
            val originals=store.files().associateBy { it.name }; val montages=MontageStore(this).files().associateBy { it.name }
            val pages=maxOf(1,(records.size+7)/8); val page=requestedPage.coerceIn(0,pages-1)
            onUi {
                if(!adminMode || adminRequest!=token) return@onUi
                info.text="${records.size} séances · Page ${page+1}/$pages"
                if(records.isEmpty()) adminUi.add(list,adminUi.card("Aucune séance", "Les prochaines séances de cet événement apparaîtront ici."))
                records.drop(page*8).take(8).forEach { record ->
                    val montage=montages["${record.id}.jpg"]
                    val card=adminUi.card(SimpleDateFormat("dd/MM/yyyy HH:mm:ss",Locale.FRANCE).format(Date(record.modified)),"${record.photos.size} JPEG indexés · ${if(montage!=null) "planche disponible" else "sans planche"}")
                    val row=adminUi.row()
                    record.photos.forEachIndexed { index,name -> originals[name]?.let { file ->
                        row.addView(adminUi.button("Photo ${index+1}") { showStoredPhoto(file,back={showEventSessions(id,page)}) },LinearLayout.LayoutParams(0,-2,1f))
                    } }
                    adminUi.add(card,row)
                    montage?.let { file -> adminUi.add(card,adminUi.button("Voir / exporter la planche",true) { showStoredPhoto(file,true,back={showEventSessions(id,page)}) }) }
                    if(montage!=null && record.photos.size==3) adminUi.add(card,adminUi.button("Copier le lien privé") {
                        val link=runCatching { syncSettings.shareUrl(syncSettings.get(),record.eventId,record.id) }.getOrNull()
                        if(link==null) Toast.makeText(this,"Partage non autorisé pour cet événement",Toast.LENGTH_LONG).show()
                        else {
                            val clip=android.content.ClipData.newPlainText("Lien privé Photobooth",link)
                            clip.description.extras=android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
                            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
                            Toast.makeText(this,"Lien copié (privé)",Toast.LENGTH_SHORT).show()
                        }
                    })
                    if(montage!=null && record.photos.size==3) adminUi.add(card,adminUi.button("Gérer la galerie VPS") {
                        fun command(action:String) {
                            syncWorker.admin(record.eventId,record.id,action,org.json.JSONObject()) { reply,error -> onUi {
                                if(!adminMode || adminRequest!=token) return@onUi
                                Toast.makeText(this,if(reply!=null) "Opération confirmée par le VPS · originaux locaux conservés" else error ?: "Échec",Toast.LENGTH_LONG).show()
                            } }
                        }
                        syncWorker.admin(record.eventId,record.id) { reply,error -> onUi {
                            if(!adminMode || adminRequest!=token) return@onUi
                            if(reply==null) { Toast.makeText(this,error ?: "VPS inaccessible",Toast.LENGTH_LONG).show(); return@onUi }
                            val status=reply.optString("status")
                            if(status=="missing") { Toast.makeText(this,"Séance non confirmée sur le VPS",Toast.LENGTH_LONG).show(); return@onUi }
                            val label=when(status) { "ready"->"Disponible"; "revoked"->"Révoquée"; "expired"->"Expirée"; "deleted"->"Retirée"; else->"Non publiée" }
                            val dialog=AlertDialog.Builder(this).setTitle("Galerie VPS · $label").setMessage("Les originaux et la planche de la tablette restent inchangés.").setNegativeButton("Fermer",null)
                            if(status!="deleted" && status!="revoked") dialog.setNeutralButton("Révoquer le lien") { _,_->
                                AlertDialog.Builder(this).setTitle("Révoquer définitivement ce lien ?").setMessage("Les fichiers restent sur le VPS, mais les invités ne pourront plus les télécharger.").setNegativeButton("Annuler",null).setPositiveButton("Révoquer") { _,_->command("revoke") }.show()
                            }
                            dialog.setPositiveButton(if(status=="deleted") "Vérifier la suppression" else "Supprimer du VPS") { _,_->
                                AlertDialog.Builder(this).setTitle("Supprimer les quatre JPEG du VPS ?").setMessage("Le lien sera révoqué et aucun renvoi automatique ne sera autorisé. Les fichiers déjà téléchargés par les invités ne peuvent pas être retirés.").setNegativeButton("Annuler",null).setPositiveButton("Supprimer") { _,_->command("delete") }.show()
                            }.show()
                        } }
                    })
                    adminUi.add(list,card,8)
                }
                adminUi.pair(footer,adminUi.button("Précédent") { showEventSessions(id,page-1) }.apply { isEnabled=page>0 },adminUi.button("Suivant") { showEventSessions(id,page+1) }.apply { isEnabled=page+1<pages })
            }
        }
    }
    private fun chooseEventExport(event:EventStore.Event) {
        if(exportingEvent || exportEventId!=null || sequence.active) return
        exportEventId=event.id
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type="application/zip"
                putExtra(Intent.EXTRA_TITLE,"photobooth-${event.name.replace(Regex("[^\\p{L}\\p{N} _-]"),"_")}.zip")
            },340)
        } catch(e:Exception) { exportEventId=null; Toast.makeText(this,"Export impossible : ${e.message}",Toast.LENGTH_LONG).show() }
    }
    private fun writeEventArchive(id:String,uri:android.net.Uri) {
        if(exportingEvent || !EventProfile.valid(id)) return
        exportingEvent=true; updateControls()
        Toast.makeText(this,"Export de l’événement en cours…",Toast.LENGTH_SHORT).show()
        // Snapshot behind pending JPEG and montage jobs, then stream on a separate worker.
        PhotoStore.io.execute {
            val snapshot=runCatching {
                val records=SessionStore(this).all().filter { it.eventId==id }
                val photos=store.files().associateBy { it.name }; val montages=MontageStore(this).files().associateBy { it.name }
                val entries=mutableListOf<EventArchive.Entry>(); var missing=0
                records.forEach { record ->
                    entries.add(EventArchive.Entry("sessions/${record.id}.json",record.index))
                    record.photos.distinct().forEach { name ->
                        val file=photos[name]; if(file==null) missing++ else entries.add(EventArchive.Entry("photos/$name",file))
                    }
                    montages["${record.id}.jpg"]?.let { entries.add(EventArchive.Entry("planches/${it.name}",it)) }
                }
                val unique=entries.distinctBy { it.path }
                unique to "Export ZIP : ${records.size} séances, ${unique.size} fichiers${if(missing>0) " · $missing JPEG manquants" else ""}"
            }
            EventArchive.io.execute {
                val result=snapshot.mapCatching { (entries,message) ->
                    contentResolver.openOutputStream(uri,"w")?.use { EventArchive.write(it,entries) } ?: error("Destination inaccessible")
                    message
                }
                onUi { exportingEvent=false; updateControls(); val message=result.getOrElse { "Échec export (archive éventuellement partielle) : ${it.message}" }; append(message); Toast.makeText(this,message,Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun showSecurity() {
        val body=adminUi.column(16)
        body.addView(adminUi.header("Sécurité", "Accès à l’administration de la borne"))
        val card=adminUi.card("Code PIN", "Code de quatre chiffres. Les invités ne peuvent pas accéder aux réglages sans le PIN.")
        adminUi.add(card,adminUi.button("Modifier le PIN",true) { configurePin(false) })
        adminUi.add(body,card,20); showAdminPage("security",adminUi.scroll(body))
    }
    private fun startGuestSession(mode: GuestMode) {
        if (adminMode || exportingEvent || sequence.active || !engineCanCapture || !engineLiveWanted || !guestSettings.hasPin) return
        sessionHandler.removeCallbacks(guestTimeout); guestResultToken++
        guestMode = mode
        guest.showLive(mode)
        val fast = mode == GuestMode.FAST
        sequence.start(if (fast) guestSettings.fastDelays else guestSettings.classicDelays, reviewMillis = (if (fast) guestSettings.fastReview else guestSettings.classicReview) * 1000L, flash = guestSettings.screenFlash)
        // Defensive: the sequence may refuse a start if readiness changed.
        if (!sequence.active) showGuestHome()
        updateControls()
    }
    private fun resumeGuestSession() {
        if (adminMode || exportingEvent || sequence.active || !engineCanCapture || !engineLiveWanted || !guestSettings.hasPin) return
        sessionHandler.removeCallbacks(guestTimeout); guestResultToken++
        guest.showResumedLive()
        if (!sequence.resume()) showGuestHome()
        updateControls()
    }
    private fun setFlashBrightness(enabled: Boolean) {
        if (enabled && originalBrightness == null) {
            originalBrightness = window.attributes.screenBrightness
            window.attributes = window.attributes.apply { screenBrightness = 1f }
        } else if (!enabled) {
            val previous = originalBrightness ?: return
            originalBrightness = null
            window.attributes = window.attributes.apply { screenBrightness = previous }
        }
    }
    private fun showGuestHome() {
        if (sequence.active) return
        guestResultToken++; sessionHandler.removeCallbacks(guestTimeout)
        guest.welcome(guestSettings.title, guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation); guest.mirrorLive(guestSettings.mirror); guest.countdownSound(guestSettings.sound); guest.showHome(); updateControls()
    }
    private fun showGuestResult(view: SessionSequence.View) {
        val files = sequence.resultFiles()
        val token = ++guestResultToken
        guest.showResult(files.size, view.successful, view.resumable)
        armGuestTimeout()
        if (files.isEmpty()) return
        val template = MontageSettings(this,activeEvent.id).load(guestMode, guestSettings.title, guestSettings.subtitle)
        val id = view.sessionId
        val shareEventId=activeEvent.id
        PhotoStore.io.execute {
            val images = files.map { file ->
                try { store.preview(file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            }
            val montage = if (view.successful && images.size == 3 && images.all { it != null }) {
                try { MontageStore(this).save(id, images.filterNotNull(), template) }
                catch (e: Exception) { onUi { append("Planche non enregistrée : ${e.message}") }; null }
                catch (_: OutOfMemoryError) { onUi { append("Mémoire insuffisante pour la planche") }; null }
            } else null
            val qr=if(montage!=null) runCatching {
                syncSettings.shareUrl(syncSettings.get(),shareEventId,id)?.let { fr.photobooth.diagnostic.guest.GuestQr.bitmap(it) }
            }.getOrNull() else null
            onUi {
                if (montage != null) append("Planche enregistrée : $id.jpg (${montage.width} × ${montage.height})")
                if (!adminMode && token == guestResultToken && guest.page == GuestScreen.Page.RESULT) {
                    if (montage != null) { guest.resultMontage(montage); guest.resultShare(qr) } else guest.resultPreviews(images)
                }
            }
        }
    }
    private fun armGuestTimeout() {
        sessionHandler.removeCallbacks(guestTimeout)
        if (!adminMode && guest.page == GuestScreen.Page.RESULT) sessionHandler.postDelayed(guestTimeout, 60000L)
    }
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::guest.isInitialized && !adminMode && guest.page == GuestScreen.Page.RESULT) armGuestTimeout()
    }
    private fun enterAdmin() {
        if (sequence.active) return
        adminMode = true; guestNeedsLive = false; guestResultToken++; sessionHandler.removeCallbacks(guestTimeout)
        guest.showHome(); guest.visibility = View.GONE; adminRoot.visibility = View.VISIBLE
        showDiagnostic()
        applyWindowMode(); updateControls()
    }
    private fun leaveAdmin() {
        if (sequence.active || exportingEvent) { if(exportingEvent) Toast.makeText(this,"Attendez la fin de l’export",Toast.LENGTH_SHORT).show(); return }
        adminMode = false; adminRequest++; showDiagnostic(); preview.setImageDrawable(null)
        adminRoot.visibility = View.GONE; guest.visibility = View.VISIBLE
        showGuestHome(); applyWindowMode()
        // Resume preview if an administrator deliberately paused it in the console.
        guestNeedsLive = !engineLiveWanted
        if (guestNeedsLive && engineCanToggle) { guestNeedsLive = false; engine.toggleLive() }
    }
    @Suppress("DEPRECATION")
    private fun applyWindowMode() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { controller ->
                if (adminMode) controller.show(WindowInsets.Type.systemBars())
                else {
                    controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsets.Type.systemBars())
                }
            }
        } else {
            window.decorView.systemUiVisibility = if (adminMode) 0 else
                (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        }
        shell.requestApplyInsets()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::shell.isInitialized) applyWindowMode()
    }
    @Deprecated("Legacy back callback, enabled in the manifest")
    override fun onBackPressed() {
        if (!::guest.isInitialized) return
        if (sequence.active) { if (!adminMode) sequence.stop(allowResume = true); return }
        if (adminMode) requestAdminNavigation { if(adminPage!="diagnostic") showDiagnostic() else leaveAdmin() }
        else if (guest.page == GuestScreen.Page.RESULT) showGuestHome()
    }
    private fun pinInput(max: Int = 4) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        keyListener = DigitsKeyListener.getInstance("0123456789")
        setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        filters = arrayOf(InputFilter.LengthFilter(max)); hint = if (max == 4) "••••" else "Ancien code PIN"
        setSingleLine(true); gravity = Gravity.CENTER; textSize = 32f; letterSpacing = .25f
        setTextColor(Color.rgb(246,239,226)); setHintTextColor(Color.rgb(126,133,135))
        background = GradientDrawable().apply { setColor(Color.rgb(24,27,29)); cornerRadius = dp(15).toFloat(); setStroke(dp(1),Color.rgb(83,89,91)) }
        setPadding(dp(16),dp(12),dp(16),dp(12))
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    private fun focusPin(dialog: AlertDialog, input: EditText) {
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input.requestFocus()
        input.post { if (dialog.isShowing) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT) }
    }
    private fun dialogFields(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(24),dp(12),dp(24),dp(8))
        views.forEach { addView(it, LinearLayout.LayoutParams(-1,-2)) }
    }
    private fun requestAdmin() {
        if (adminMode || sequence.active || guest.page != GuestScreen.Page.HOME || pinDialog?.isShowing == true) return
        if (!guestSettings.hasPin) { configurePin(initial = true); return }
        if (SystemClock.elapsedRealtime() < pinBlockedUntil) {
            Toast.makeText(this,"Trop de tentatives. Réessayez dans quelques secondes.",Toast.LENGTH_SHORT).show(); return
        }
        val input = pinInput()
        val gold = Color.rgb(222,193,145)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32),dp(20),dp(32),dp(16))
            background = GradientDrawable().apply { setColor(Color.rgb(35,39,41)); cornerRadius = dp(24).toFloat() }
        }
        val symbol = ImageView(this).apply {
            setImageResource(R.drawable.ic_guest_settings); setColorFilter(gold); contentDescription = null
        }
        content.addView(symbol,LinearLayout.LayoutParams(dp(28),dp(28)))
        content.addView(text("Administration",25f,Color.rgb(246,239,226)).apply { gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL) },LinearLayout.LayoutParams(-1,-2))
        content.addView(text("Entrez vos 4 chiffres",15f,Color.LTGRAY).apply { gravity = Gravity.CENTER },LinearLayout.LayoutParams(-1,-2))
        content.addView(input,LinearLayout.LayoutParams(-1,dp(72)).apply { topMargin = dp(16) })
        val cancel = Button(this).apply { text = "Annuler"; isAllCaps = false; setTextColor(Color.LTGRAY); background = ColorDrawable(Color.TRANSPARENT) }
        content.addView(cancel,LinearLayout.LayoutParams(-1,dp(48)))
        val dialog = AlertDialog.Builder(this).setView(content).create()
        pinDialog = dialog
        cancel.setOnClickListener { dialog.dismiss() }
        if (guestSettings.legacyPinPossible) {
            content.addView(Button(this).apply {
                text = "Ancien PIN (5 à 8 chiffres)"; isAllCaps = false; textSize = 12f
                setTextColor(Color.LTGRAY); background = ColorDrawable(Color.TRANSPARENT)
                setOnClickListener { dialog.dismiss(); requestLegacyPin() }
            },LinearLayout.LayoutParams(-1,dp(44)))
        }
        var submitted = false
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val pin = s?.toString() ?: return
                if (pin.length != 4 || submitted) return
                submitted = true
                if (guestSettings.matches(pin)) {
                    failedPins = 0
                    // Record the new four-digit format after verifying a pre-0.6.1 PIN.
                    if (guestSettings.legacyPinPossible) guestSettings.setPin(pin)
                    dialog.dismiss(); enterAdmin()
                } else { dialog.dismiss(); rejectPin() }
            }
        })
        dialog.setOnDismissListener { if (pinDialog === dialog) pinDialog = null }
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(dp(360).coerceAtMost(resources.displayMetrics.widthPixels-dp(32)), WindowManager.LayoutParams.WRAP_CONTENT)
            focusPin(dialog,input)
        }
        dialog.show()
    }
    private fun rejectPin() {
        failedPins++
        if (failedPins >= 5) {
            failedPins = 0; pinBlockedUntil = SystemClock.elapsedRealtime() + 30000L
            Toast.makeText(this,"Attendez 30 secondes avant de réessayer.",Toast.LENGTH_LONG).show()
        } else Toast.makeText(this,"Code incorrect",Toast.LENGTH_SHORT).show()
    }
    private fun requestLegacyPin() {
        if (!guestSettings.legacyPinPossible || SystemClock.elapsedRealtime() < pinBlockedUntil) return
        val input = pinInput(8)
        val dialog = AlertDialog.Builder(this).setTitle("Migration de l’ancien PIN")
            .setMessage("Saisissez votre ancien code de 5 à 8 chiffres, puis choisissez un nouveau code de 4 chiffres.")
            .setView(dialogFields(input)).setPositiveButton("Valider",null).setNegativeButton("Annuler",null).create()
        pinDialog = dialog; dialog.setOnDismissListener { if (pinDialog === dialog) pinDialog = null }
        dialog.setOnShowListener {
            focusPin(dialog,input)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (input.text.length >= 5 && guestSettings.matches(input.text.toString(),legacy = true)) {
                    failedPins = 0; dialog.dismiss(); configurePin(initial = true)
                } else { dialog.dismiss(); rejectPin() }
            }
        }
        dialog.show()
    }
    private fun configurePin(initial: Boolean) {
        val first = pinInput().apply { hint = "Code PIN" }; val second = pinInput().apply { hint = "Confirmer" }
        val builder = AlertDialog.Builder(this).setTitle(if (initial) "Configurer le photobooth" else "Modifier le code PIN")
            .setMessage("Choisissez un code administrateur de 4 chiffres et conservez-le.")
            .setView(dialogFields(first,second)).setPositiveButton("Enregistrer",null)
        if (!initial) builder.setNegativeButton("Annuler",null)
        else builder.setCancelable(false)
        val dialog = builder.create(); pinDialog = dialog
        dialog.setOnDismissListener { if (pinDialog === dialog) pinDialog = null }
        dialog.setOnShowListener {
            focusPin(dialog,first)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = first.text.toString()
                if (!guestSettings.validPin(pin)) first.error = "4 chiffres requis"
                else if (pin != second.text.toString()) second.error = "Les codes diffèrent"
                else if (!guestSettings.setPin(pin)) first.error = "Enregistrement impossible"
                else { dialog.dismiss(); if (initial) enterAdmin(); updateControls() }
            }
        }
        dialog.show()
    }
    private fun showSettings() {
        if (!adminMode || sequence.active) return
        val title = EditText(this).apply { hint = "Titre de l’accueil"; setText(guestSettings.title); filters = arrayOf(InputFilter.LengthFilter(80)) }
        val subtitle = EditText(this).apply { hint = "Sous-titre"; setText(guestSettings.subtitle); filters = arrayOf(InputFilter.LengthFilter(140)) }
        fun delayFields(values: List<Int>) = values.map { value -> EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true); setText(value.toString())
            filters = arrayOf(InputFilter.LengthFilter(2)); gravity = Gravity.CENTER
        } }
        val classic = delayFields(guestSettings.classicDelays)
        val fast = delayFields(guestSettings.fastDelays)
        fun delayRow(inputs: List<EditText>) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            inputs.forEachIndexed { index, input ->
                val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(this@MainActivity).apply { text = "Photo ${index + 1}"; gravity = Gravity.CENTER })
                col.addView(input, LinearLayout.LayoutParams(-1,-2))
                addView(col,LinearLayout.LayoutParams(0,-2,1f))
            }
        }
        val reviewClassic = delayFields(listOf(guestSettings.classicReview)).single()
        val reviewFast = delayFields(listOf(guestSettings.fastReview)).single()
        val animation = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, CountdownAnimation.values().map { it.label })
            setSelection(guestSettings.animation.ordinal)
        }
        val flash = CheckBox(this).apply { text = "Flash blanc à la prise de vue"; isChecked = guestSettings.screenFlash }
        val mirror = CheckBox(this).apply { text="Live View en miroir (photos inchangées)"; isChecked=guestSettings.mirror }
        val sound = CheckBox(this).apply { text="Son à chaque chiffre du compte à rebours"; isChecked=guestSettings.sound }
        val fields = adminUi.column(16)
        fields.addView(adminUi.header("Prise de vue et accueil", "Réglez le rythme de chaque mode et les textes affichés aux invités."))
        val welcome=adminUi.card("Accueil", "Le fond se règle dans Fonds interface.")
        adminUi.add(welcome,adminUi.label("Titre")); adminUi.add(welcome,title)
        adminUi.add(welcome,adminUi.label("Sous-titre facultatif")); adminUi.add(welcome,subtitle)
        adminUi.add(fields,welcome,16)
        fun modeCard(name:String,delays:List<EditText>,review:EditText)=adminUi.card(name,"Décompte avant chaque photo · 0 à 30 secondes").apply {
            adminUi.add(this,delayRow(delays)); adminUi.add(this,adminUi.label("Aperçu intermédiaire · 0 à 10 secondes")); adminUi.add(this,review)
        }
        adminUi.add(fields,modeCard("Mode classique",classic,reviewClassic),12)
        adminUi.add(fields,modeCard("Mode rafale",fast,reviewFast),12)
        val effects=adminUi.card("Effets visuels", "Un décompte à zéro ne contourne jamais les sécurités du Canon.")
        adminUi.add(effects,adminUi.label("Animation du compte à rebours")); adminUi.add(effects,animation); adminUi.add(effects,flash); adminUi.add(effects,mirror); adminUi.add(effects,sound)
        adminUi.add(fields,effects,12)
        val page=adminUi.column(8); page.addView(adminUi.scroll(fields),LinearLayout.LayoutParams(-1,0,1f))
        fun signature()=listOf(title.text.toString(),subtitle.text.toString(),animation.selectedItemPosition,flash.isChecked,mirror.isChecked,sound.isChecked,reviewClassic.text.toString(),reviewFast.text.toString()) + (classic+fast).map{it.text.toString()}
        var savedSignature=signature()
        val actions=adminUi.row()
        val feedback=adminUi.label("Les réglages sont appliqués après enregistrement.",13f,adminUi.muted)
        page.addView(feedback,LinearLayout.LayoutParams(-1,-2).apply {setMargins(dp(8),dp(8),dp(8),dp(8))})
        adminUi.pair(actions,adminUi.button("Réinitialiser le brouillon") { showSettings() },adminUi.button("Enregistrer",true) {
            val invalid=(classic+fast).firstOrNull { (it.text.toString().toIntOrNull() ?: -1) !in 0..30 }
            if(invalid!=null) { invalid.error="0 à 30 secondes"; invalid.requestFocus(); feedback.text="Vérifiez les délais." }
            else if((reviewClassic.text.toString().toIntOrNull() ?: -1) !in 0..10) { reviewClassic.error="0 à 10 secondes"; reviewClassic.requestFocus(); feedback.text="Vérifiez la durée d’aperçu." }
            else if((reviewFast.text.toString().toIntOrNull() ?: -1) !in 0..10) { reviewFast.error="0 à 10 secondes"; reviewFast.requestFocus(); feedback.text="Vérifiez la durée d’aperçu." }
            else if(guestSettings.save(title.text.toString(),subtitle.text.toString(),classic.map{it.text.toString().toInt()},fast.map{it.text.toString().toInt()},CountdownAnimation.values()[animation.selectedItemPosition],flash.isChecked,reviewClassic.text.toString().toInt(),reviewFast.text.toString().toInt(),mirror.isChecked,sound.isChecked)) {
                guest.welcome(guestSettings.title,guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation); guest.mirrorLive(guestSettings.mirror); guest.countdownSound(guestSettings.sound); feedback.text="Réglages enregistrés."; savedSignature=signature()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(title.windowToken,0)
            } else feedback.text="Enregistrement impossible."
        }); page.addView(actions)
        showAdminPage("settings",page); settingsDraftDirty={ signature()!=savedSignature }
    }
    private fun showMontageModes() {
        if (!adminMode || sequence.active || montageEditor != null) return
        val body=adminUi.column(16)
        body.addView(adminUi.header("Modèles de planche", "Personnalisez le JPEG final pour chaque mode, indépendamment des fonds de l’interface."))
        GuestMode.values().forEach { mode ->
            val name=if(mode==GuestMode.CLASSIC) "Mode classique" else "Mode rafale"
            val t=MontageSettings(this,activeEvent.id).load(mode,guestSettings.title,guestSettings.subtitle)
            val card=adminUi.card(name,"${t.layout.label} · ${t.layout.width} × ${t.layout.height} px")
            adminUi.add(card,adminUi.label("Fond image : ${if(t.background!=null) "importé" else "aucun"}  ·  Cadre PNG : ${if(t.overlay!=null) "importé" else "aucun"}",13f,adminUi.muted))
            adminUi.add(card,adminUi.button("Modifier la planche",true) { openMontageEditor(mode) })
            adminUi.add(body,card,16)
        }
        showAdminPage("montages",adminUi.scroll(body))
    }
    private fun openMontageEditor(mode:GuestMode) {
        if(!adminMode || sequence.active || montageEditor!=null) return
        val template=MontageSettings(this,activeEvent.id).load(mode,guestSettings.title,guestSettings.subtitle)
        val editor=MontageEditor(this,mode,template,eventId=activeEvent.id,launchPicker={ overlay ->
            val request=if(overlay) 321 else 320
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/*"; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) },request) }
            catch(_:android.content.ActivityNotFoundException) { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/*"; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) },request) }
        },closed={ montageEditor=null },back={ showMontageModes() })
        montageEditor=editor
        showAdminPage("montages",editor.build())
    }
    private fun loadBackdrops() {
        val eventId=activeEvent.id; val token=++backdropGeneration
        PhotoStore.io.execute {
            val backgrounds = BackdropPage.values().associateWith { page ->
                try { BackdropStore(this,eventId).load(page) } catch (_: OutOfMemoryError) { null }
            }
            onUi {
                if(token != backdropGeneration || eventId != activeEvent.id) { backgrounds.values.forEach { it?.recycle() }; return@onUi }
                backdropBitmaps.putAll(backgrounds)
                applyBackdrops()
                if(adminMode && adminPage=="backgrounds") showBackdropSettings()
            }
        }
    }
    private fun applyBackdrops() {
        BackdropPage.values().forEach { page -> guest.backgrounds(page, guestSettings.backdrop(page), backdropBitmaps[page]) }
    }
    private fun showBackdropSettings(initial: BackdropPage = BackdropPage.HOME) {
        if (!adminMode || sequence.active || backdropBusy) return
        val pages = BackdropPage.values()
        val styles = BackdropStyle.values()
        val pageSelect = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, pages.map { it.label })
            setSelection(initial.ordinal)
        }
        val styleSelect = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, styles.map { it.label })
            setSelection(guestSettings.backdrop(initial).ordinal)
        }
        val preview = FrameLayout(this)
        val picture = ImageView(this)
        val demo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(12),dp(8),dp(12),dp(8)) }
        preview.addView(picture, FrameLayout.LayoutParams(-1,-1))
        preview.addView(demo, FrameLayout.LayoutParams(-1,-1))
        val description = text("Aperçu indicatif · cadrage du fond adapté à l’écran",12f)
        fun selectedPage() = pages[pageSelect.selectedItemPosition.coerceIn(0,pages.lastIndex)]
        fun selectedStyle() = styles[styleSelect.selectedItemPosition.coerceIn(0,styles.lastIndex)]
        fun demoLabel(label: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            text = label; textSize = size; gravity = Gravity.CENTER; setTextColor(color); setPadding(dp(6),dp(3),dp(6),dp(3))
            setShadowLayer(3f,0f,1f,Color.BLACK)
        }
        fun refresh() {
            val page = selectedPage(); val style = selectedStyle()
            BackdropStore.apply(picture, style, backdropBitmaps[page],page)
            demo.removeAllViews()
            if (page == BackdropPage.HOME) {
                demo.addView(demoLabel("P H O T O B O O T H",10f,0xffdec191.toInt()))
                demo.addView(demoLabel(guestSettings.title,19f))
                if (guestSettings.subtitle.isNotBlank()) demo.addView(demoLabel(guestSettings.subtitle,11f))
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
                listOf("Mode classique", "Mode rafale").forEachIndexed { index, label ->
                    row.addView(demoLabel(label,11f,if(index==0) Color.BLACK else Color.WHITE).apply {
                        background = GradientDrawable().apply { setColor(if(index==0) 0xffdec191.toInt() else 0xff202c29.toInt()); cornerRadius = dp(8).toFloat() }
                    },LinearLayout.LayoutParams(-2,-2).apply { setMargins(dp(4),dp(8),dp(4),0) })
                }
                demo.addView(row)
            } else {
                demo.addView(demoLabel(if(page==BackdropPage.REVIEW) "Photo 1 sur 3" else "Vos photos sont prêtes !",15f))
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(7),dp(7),dp(7),dp(12))
                    setBackgroundColor(0xfffaf8f1.toInt()); elevation=dp(5).toFloat(); rotation=if(page==BackdropPage.REVIEW) -3f else -1.5f
                }
                val rowCount = if(page==BackdropPage.REVIEW) 1 else 2
                repeat(rowCount) { rowIndex ->
                    val row = LinearLayout(this).apply { gravity=Gravity.CENTER }
                    repeat(rowCount) { col ->
                        val sample = TextView(this).apply {
                            text=if(rowCount==1) "Votre photo" else if(rowIndex==1 && col==1) "Votre texte" else "Photo ${rowIndex*2+col+1}"
                            gravity=Gravity.CENTER; textSize=12f; setTextColor(Color.WHITE)
                            setBackgroundColor(if(rowIndex==1 && col==1) 0xff776a57.toInt() else 0xff758579.toInt())
                        }
                        row.addView(sample,LinearLayout.LayoutParams(if(rowCount==1) dp(160) else dp(76),if(rowCount==1) dp(90) else dp(41)).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
                    }
                    card.addView(row)
                }
                demo.addView(card)
                demo.addView(demoLabel(if(page==BackdropPage.REVIEW) "Votre photo" else "Recommencer        Terminer",11f))
            }
            description.text = if(style==BackdropStyle.CUSTOM && backdropBitmaps[page]==null) "Aucune image importée pour cet écran." else "Aperçu indicatif · le fond est recadré à la taille de l’écran."
        }
        var lastPage = initial
        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if(parent === pageSelect && selectedPage()!=lastPage) {
                    lastPage=selectedPage(); styleSelect.setSelection(guestSettings.backdrop(lastPage).ordinal)
                }
                refresh()
            }
        }
        pageSelect.onItemSelectedListener = listener; styleSelect.onItemSelectedListener = listener
        val body=adminUi.column(16)
        body.addView(adminUi.header("Fonds de l’interface", "Ces images décorent uniquement les écrans de la borne, pas les JPEG finaux."))
        val controls=adminUi.card("Écran et style")
        adminUi.add(controls,adminUi.label("Écran")); adminUi.add(controls,pageSelect)
        adminUi.add(controls,adminUi.label("Fond")); adminUi.add(controls,styleSelect)
        adminUi.add(controls,adminUi.button("Importer une image personnelle") {
            val page=selectedPage()
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/*"; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) },310+page.ordinal) }
            catch(e:Exception) { description.text="Sélecteur inaccessible : ${e.message}" }
        })
        adminUi.add(body,controls,16)
        val visual=adminUi.card("Aperçu de l’écran")
        visual.addView(preview,LinearLayout.LayoutParams(-1,dp(250)).apply { topMargin=dp(12) }); adminUi.add(visual,description)
        adminUi.add(body,visual,12)
        val page=adminUi.column(8); page.addView(adminUi.scroll(body),LinearLayout.LayoutParams(-1,0,1f))
        adminUi.add(page,adminUi.button("Appliquer le fond sélectionné",true) {
            val target=selectedPage(); val style=selectedStyle()
            if(style==BackdropStyle.CUSTOM && backdropBitmaps[target]==null) description.text="Importez d’abord une image."
            else if(guestSettings.saveBackdrop(target,style)) { applyBackdrops(); description.text="Fond appliqué à ${target.label}." }
            else description.text="Enregistrement impossible."
        })
        showAdminPage("backgrounds",page); refresh()
    }
    private fun importBackdrop(page: BackdropPage, uri: android.net.Uri) {
        if (!adminMode || backdropBusy) return
        backdropBusy=true
        val eventId=activeEvent.id
        PhotoStore.io.execute {
            val result=runCatching {
                val storage=BackdropStore(this,eventId)
                storage.importImage(page,uri)
                storage.load(page) ?: error("Image enregistrée mais illisible")
            }
            onUi {
                backdropBusy=false
                if(result.isSuccess) {
                    backdropBitmaps[page]=result.getOrThrow()
                    if(guestSettings.saveBackdrop(page,BackdropStyle.CUSTOM)) { applyBackdrops(); Toast.makeText(this,"Fond importé",Toast.LENGTH_SHORT).show() }
                    else Toast.makeText(this,"Fond importé, réglage non enregistré",Toast.LENGTH_LONG).show()
                } else Toast.makeText(this,"Import impossible : ${result.exceptionOrNull()?.message}",Toast.LENGTH_LONG).show()
                if(adminMode && !isFinishing && adminPage=="backgrounds") showBackdropSettings(page)
            }
        }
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
                if (adminMode && !sequence.active && sequence.resultFiles() == files) {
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
    private fun showGallery() = showGalleryPage(false,0)
    private fun showMontages() = showGalleryPage(true,0)
    private fun showGalleryPage(isMontage:Boolean, requestedPage:Int) {
        if(!adminMode || sequence.active) return
        val body=adminUi.column(12)
        body.addView(adminUi.header("Galerie locale", "Consultez et exportez les JPEG sans recompression."))
        val tabs=adminUi.row()
        adminUi.pair(tabs,adminUi.button("Photos originales",!isMontage) { showGallery() },adminUi.button("Planches finales",isMontage) { showMontages() })
        adminUi.add(body,tabs,12)
        val filter=adminUi.row()
        adminUi.pair(filter,adminUi.button("Tous les fichiers",allGallery) { allGallery=true; showGalleryPage(isMontage,0) },adminUi.button("Événement actif",!allGallery) { allGallery=false; showGalleryPage(isMontage,0) })
        adminUi.add(body,filter); adminUi.add(body,adminUi.button("Historique des séances de l’événement actif") { showEventSessions(activeEvent.id,0) })
        val eventId=activeEvent.id; val showAll=allGallery
        val info=adminUi.label("Chargement…",14f,adminUi.muted); adminUi.add(body,info)
        val grid=adminUi.column(); body.addView(adminUi.scroll(grid),LinearLayout.LayoutParams(-1,0,1f))
        val footer=adminUi.row(); body.addView(footer)
        showAdminPage("gallery",body); val token=adminRequest
        galleryIo.execute {
            val allFiles=if(isMontage) MontageStore(this).files() else store.files()
            val files=if(showAll) allFiles else {
                val records=SessionStore(this).all().filter { it.eventId==eventId }
                val names=if(isMontage) records.map { "${it.id}.jpg" }.toSet() else records.flatMap { it.photos }.toSet()
                allFiles.filter { it.name in names }
            }
            val perPage=9; val pages=maxOf(1,(files.size+perPage-1)/perPage); val page=requestedPage.coerceIn(0,pages-1)
            val chosen=files.drop(page*perPage).take(perPage)
            onUi {
                if(!adminMode || adminRequest!=token) return@onUi
                info.text="${files.size} ${if(isMontage) "planches" else "photos"} · Page ${page+1}/$pages"
                if(chosen.isEmpty()) adminUi.add(grid,adminUi.card("Aucun fichier", "Les prochaines séances apparaîtront ici."))
                val columns=if(resources.configuration.screenWidthDp>=900) 3 else 2
                chosen.chunked(columns).forEach { group ->
                    val row=adminUi.row(); row.gravity=Gravity.TOP
                    group.forEach { file ->
                        val card=adminUi.column(8).apply { background=adminUi.rounded(adminUi.surface) }
                        val thumb=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xff111820.toInt()); contentDescription="Aperçu de ${displayName(file)}" }
                        card.addView(thumb,LinearLayout.LayoutParams(-1,dp(120)))
                        adminUi.add(card,adminUi.label(if(isMontage) "Planche · ${clock.format(Date(file.lastModified()))}" else displayName(file),13f,adminUi.ink,true))
                        adminUi.add(card,adminUi.button("Voir / exporter") { showStoredPhoto(file,isMontage,page) })
                        card.setOnClickListener { showStoredPhoto(file,isMontage,page) }
                        row.addView(card,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(4),dp(4),dp(4),dp(4))})
                        galleryIo.execute {
                            val bitmap=runCatching {
                                store.preview(file)?.let { original ->
                                    val ratio=minOf(1f,360f/maxOf(original.width,original.height))
                                    val small=Bitmap.createScaledBitmap(original,(original.width*ratio).toInt().coerceAtLeast(1),(original.height*ratio).toInt().coerceAtLeast(1),true)
                                    if(small!==original) original.recycle()
                                    small
                                }
                            }.getOrNull()
                            runOnUiThread { if(alive && adminMode && adminRequest==token) thumb.setImageBitmap(bitmap) else bitmap?.recycle() }
                        }
                    }
                    repeat(columns-group.size) { row.addView(View(this),LinearLayout.LayoutParams(0,1,1f)) }
                    grid.addView(row)
                }
                adminUi.pair(footer,adminUi.button("Précédent") { showGalleryPage(isMontage,page-1) }.apply { isEnabled=page>0 },adminUi.button("Suivant") { showGalleryPage(isMontage,page+1) }.apply { isEnabled=page+1<pages })
            }
        }
    }
    private fun showStoredPhoto(file:File,isMontage:Boolean=false,page:Int=0,back:(()->Unit)?=null) {
        val body=adminUi.column(12)
        body.addView(adminUi.header(if(isMontage) "Planche finale" else displayName(file),"${file.length()} octets · JPEG enregistré"))
        val image=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK); contentDescription="Aperçu JPEG" }
        body.addView(image,LinearLayout.LayoutParams(-1,0,1f).apply {topMargin=dp(12);bottomMargin=dp(12)})
        val actions=adminUi.row()
        adminUi.pair(actions,adminUi.button("Retour") { if(back!=null) back() else showGalleryPage(isMontage,page) },adminUi.button("Exporter le JPEG",true) {
            exportFile=file
            try { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/jpeg"; putExtra(Intent.EXTRA_TITLE,file.name) },301) }
            catch(e:Exception) { exportFile=null; append("Export impossible : ${e.message}"); Toast.makeText(this,"Export impossible",Toast.LENGTH_LONG).show() }
        });body.addView(actions)
        showAdminPage("gallery",body); val token=adminRequest
        galleryIo.execute {
            val bitmap=runCatching { store.preview(file) }.getOrNull()
            runOnUiThread {
                if(alive && adminMode && adminRequest==token) {
                    image.setImageBitmap(bitmap)
                    if(bitmap==null) Toast.makeText(this,"Aperçu indisponible — original conservé",Toast.LENGTH_LONG).show()
                } else bitmap?.recycle()
            }
        }
    }
    @Deprecated("Uses Android's document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == 320 || requestCode == 321) {
            montageEditor?.picked(requestCode==321,if(resultCode==RESULT_OK) data?.data else null)
            return
        }
        if (requestCode in 310..312) {
            val page=BackdropPage.values()[requestCode-310]
            val uri=data?.data
            if(resultCode==RESULT_OK && uri!=null) importBackdrop(page,uri)
            else if(adminMode && adminPage=="backgrounds") showBackdropSettings(page)
            return
        }
        if (requestCode == 340) {
            val id=exportEventId; exportEventId=null
            val uri=data?.data
            if(resultCode==RESULT_OK && id!=null && uri!=null) writeEventArchive(id,uri)
            return
        }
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
        super.onSaveInstanceState(outState); exportFile?.let { outState.putString("exportFile", it.path) }; exportEventId?.let { outState.putString("exportEventId",it) }
    }
    override fun onStop() {
        if (::sequence.isInitialized) sequence.stop("Application passée en arrière-plan — séance arrêtée")
        if (::guest.isInitialized) guest.resetFlash()
        setFlashBrightness(false)
        super.onStop()
    }
    override fun onDestroy() {
        alive=false
        galleryIo.shutdownNow()
        montageEditor?.dismiss()
        sessionHandler.removeCallbacks(sessionTicker)
        sessionHandler.removeCallbacks(guestTimeout)
        if (::guest.isInitialized) { guest.clearMedia(); guest.releaseSound() }
        if(::engine.isInitialized) {
            unregisterReceiver(permissionReceiver); unregisterReceiver(usbReceiver); engine.close()
        }
        if (::syncWorker.isInitialized) syncWorker.close()
        super.onDestroy()
    }
}
