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
    private var guestMode = GuestMode.CLASSIC
    private var montageEditor: MontageEditor? = null
    private val backdropBitmaps = mutableMapOf<BackdropPage, Bitmap?>()
    private var backdropBusy = false
    private lateinit var adminRoot: LinearLayout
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
        guestSettings = GuestSettings(this)
        canonDetected = hasCanonUsb()
        buildUi()
        loadBackdrops()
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
        capture.setOnClickListener { if (!sequence.active) engine.capture() }
        live.setOnClickListener { if (!sequence.active) engine.toggleLive() }
        sessionStart.setOnClickListener { sequence.start(guestSettings.classicDelays) }
        sessionStop.setOnClickListener { sequence.stop() }
        updateControls()
        sessionHandler.post(sessionTicker)
        append("Photobooth 0.8 · ES PTP Camera 1.0.3 · invités + administration")
        engine.start()
        applyWindowMode()
        // First installation has no default PIN. Owner must set one before guest captures.
        if (!guestSettings.hasPin) shell.post { if (alive && !isFinishing && !guestSettings.hasPin) requestAdmin() }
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
        returnToGuests.isEnabled = !active
        settingsButton.isEnabled = !active
        val diagnostic = status.text.toString()
        val unavailable = !canonDetected || listOf("Canon absent", "Canon déconnecté", "Autorisation USB refusée", "Autorisation USB nécessaire", "Demande USB impossible", "Trois tentatives", "Reconnexion suspendue").any { diagnostic.startsWith(it) }
        guest.readiness(engineCanCapture && engineLiveWanted && !active, guestSettings.hasPin, unavailable)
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
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("PHOTOBOOTH V0.8 — Administration",18f), LinearLayout.LayoutParams(0,-2,1f))
        returnToGuests = Button(this).apply { text = "Mode invités"; isAllCaps = false; setOnClickListener { if (!sequence.active) leaveAdmin() } }
        settingsButton = Button(this).apply { text = "Paramètres"; isAllCaps = false; setOnClickListener { if (!sequence.active) showSettings() } }
        header.addView(settingsButton); header.addView(returnToGuests); root.addView(header)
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
        sessionStatus = text("Séance de diagnostic · délais classiques", 13f, Color.rgb(145,220,180))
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
            val report="Photobooth V0.8 | Android ${Build.VERSION.RELEASE} | ${Build.MODEL}\n${status.text}\n${metrics.text}\n${lines.joinToString("\n")}" 
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Photobooth diagnostic",report))
            Toast.makeText(this,"Rapport copié",Toast.LENGTH_SHORT).show()
        }
        adminRoot = root
        guest = GuestScreen(this, start = { mode -> startGuestSession(mode) }, stop = { sequence.stop(allowResume = true) },
            admin = { requestAdmin() }, home = { showGuestHome() }, resume = { resumeGuestSession() },
            flashReady = { id, index -> sequence.flashReady(id,index) }, flashBrightness = { setFlashBrightness(it) })
        guest.welcome(guestSettings.title, guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation)
        shell = FrameLayout(this).apply {
            addView(adminRoot, FrameLayout.LayoutParams(-1,-1)); addView(guest, FrameLayout.LayoutParams(-1,-1))
        }
        adminRoot.visibility = View.GONE
        setContentView(shell); shell.requestApplyInsets()
    }
    private fun startGuestSession(mode: GuestMode) {
        if (adminMode || sequence.active || !engineCanCapture || !engineLiveWanted || !guestSettings.hasPin) return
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
        if (adminMode || sequence.active || !engineCanCapture || !engineLiveWanted || !guestSettings.hasPin) return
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
        guest.welcome(guestSettings.title, guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation); guest.showHome(); updateControls()
    }
    private fun showGuestResult(view: SessionSequence.View) {
        val files = sequence.resultFiles()
        val token = ++guestResultToken
        guest.showResult(files.size, view.successful, view.resumable)
        armGuestTimeout()
        if (files.isEmpty()) return
        val template = MontageSettings(this).load(guestMode, guestSettings.title, guestSettings.subtitle)
        val id = view.sessionId
        PhotoStore.io.execute {
            val images = files.map { file ->
                try { store.preview(file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            }
            val montage = if (view.successful && images.size == 3 && images.all { it != null }) {
                try { MontageStore(this).save(id, images.filterNotNull(), template) }
                catch (e: Exception) { onUi { append("Planche non enregistrée : ${e.message}") }; null }
                catch (_: OutOfMemoryError) { onUi { append("Mémoire insuffisante pour la planche") }; null }
            } else null
            onUi {
                if (montage != null) append("Planche enregistrée : $id.jpg (${montage.width} × ${montage.height})")
                if (!adminMode && token == guestResultToken && guest.page == GuestScreen.Page.RESULT) {
                    if (montage != null) guest.resultMontage(montage) else guest.resultPreviews(images)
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
        applyWindowMode(); updateControls()
    }
    private fun leaveAdmin() {
        if (sequence.active) return
        adminMode = false; preview.setImageDrawable(null)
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
        if (adminMode) leaveAdmin()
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
        val backdropButton = Button(this).apply {
            text = "Personnaliser les fonds et prévisualiser"; isAllCaps = false
            setOnClickListener { showBackdropSettings() }
        }
        val montageButton = Button(this).apply {
            text = "Personnaliser les planches photo"; isAllCaps = false
            setOnClickListener { showMontageModes() }
        }
        val animation = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, CountdownAnimation.values().map { it.label })
            setSelection(guestSettings.animation.ordinal)
        }
        val flash = CheckBox(this).apply { text = "Flash blanc à la prise de vue"; isChecked = guestSettings.screenFlash }
        val fields = dialogFields(text("Titre de l’accueil",14f),title,text("Sous-titre (facultatif)",14f),subtitle,
            text("Mode classique — secondes (0 à 30)",14f),delayRow(classic),
            text("Mode rafale — secondes (0 à 30)",14f),delayRow(fast),
            text("0 = aucun compte à rebours. La sauvegarde et la stabilisation restent obligatoires.",13f),
            text("Aperçu entre les photos — classique (0 à 10 s)",14f),reviewClassic,
            text("Aperçu entre les photos — rafale (0 à 10 s)",14f),reviewFast,
            text("0 = aucun aperçu intermédiaire. Les résultats restent affichés en fin de séance.",13f),
            backdropButton, montageButton,
            text("Animation du compte à rebours",14f),animation,flash,
            text("Le flash augmente temporairement la luminosité de l’écran avant le déclenchement.",13f))
        val scroll = ScrollView(this).apply { addView(fields) }
        val dialog = AlertDialog.Builder(this).setTitle("Paramètres invités")
            .setView(scroll).setPositiveButton("Enregistrer",null).setNegativeButton("Annuler",null)
            .setNeutralButton("Modifier le PIN") { _, _ -> configurePin(initial = false) }.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val invalid = (classic + fast).firstOrNull { (it.text.toString().toIntOrNull() ?: -1) !in 0..30 }
                if (invalid != null) { invalid.error = "0 à 30 secondes"; invalid.requestFocus() }
                else if ((reviewClassic.text.toString().toIntOrNull() ?: -1) !in 0..10) { reviewClassic.error = "0 à 10 secondes"; reviewClassic.requestFocus() }
                else if ((reviewFast.text.toString().toIntOrNull() ?: -1) !in 0..10) { reviewFast.error = "0 à 10 secondes"; reviewFast.requestFocus() }
                else if (guestSettings.save(title.text.toString(),subtitle.text.toString(),
                        classic.map { it.text.toString().toInt() }, fast.map { it.text.toString().toInt() },
                        CountdownAnimation.values()[animation.selectedItemPosition],flash.isChecked,reviewClassic.text.toString().toInt(),reviewFast.text.toString().toInt())) {
                    guest.welcome(guestSettings.title,guestSettings.subtitle); guest.countdownAnimation(guestSettings.animation); dialog.dismiss()
                } else title.error = "Enregistrement impossible"
            }
        }
        dialog.show()
    }
    private fun showMontageModes() {
        if (!adminMode || sequence.active || montageEditor != null) return
        AlertDialog.Builder(this).setTitle("Personnaliser les planches")
            .setItems(arrayOf("Mode classique", "Mode rafale")) { _, index ->
                val mode = if(index == 0) GuestMode.CLASSIC else GuestMode.FAST
                val template = MontageSettings(this).load(mode,guestSettings.title,guestSettings.subtitle)
                val editor = MontageEditor(this,mode,template,launchPicker = {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
                    }, 320)
                },closed = { montageEditor = null })
                montageEditor = editor
                editor.show()
            }.setNegativeButton("Fermer",null).show()
    }
    private fun loadBackdrops() {
        PhotoStore.io.execute {
            val backgrounds = BackdropPage.values().associateWith { page ->
                try { BackdropStore(this).load(page) } catch (_: OutOfMemoryError) { null }
            }
            onUi {
                backdropBitmaps.putAll(backgrounds)
                applyBackdrops()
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
        val fields = dialogFields(text("Écran",14f),pageSelect,text("Fond",14f),styleSelect)
        fields.addView(preview,LinearLayout.LayoutParams(-1,dp(210)).apply { topMargin=dp(8) })
        fields.addView(description)
        val dialog = AlertDialog.Builder(this).setTitle("Fonds de l’interface")
            .setView(ScrollView(this).apply { addView(fields) })
            .setPositiveButton("Appliquer",null).setNegativeButton("Fermer",null)
            .setNeutralButton("Importer et appliquer",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val page = selectedPage(); val style = selectedStyle()
                if (style==BackdropStyle.CUSTOM && backdropBitmaps[page]==null) { description.text="Importez d’abord une image."; return@setOnClickListener }
                if (guestSettings.saveBackdrop(page,style)) { applyBackdrops(); description.text="Fond appliqué à ${page.label}." }
                else description.text="Enregistrement impossible."
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val page = selectedPage()
                try {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/*" }, 310+page.ordinal)
                    dialog.dismiss()
                } catch (e: Exception) { description.text="Sélecteur d’images inaccessible." }
            }
        }
        dialog.show(); refresh()
    }
    private fun importBackdrop(page: BackdropPage, uri: android.net.Uri) {
        if (!adminMode || backdropBusy) return
        backdropBusy=true
        PhotoStore.io.execute {
            val result=runCatching {
                val storage=BackdropStore(this)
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
                if(adminMode && !isFinishing) showBackdropSettings(page)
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
    private fun showGallery() {
        PhotoStore.io.execute {
            val files = store.files()
            onUi {
                if (!adminMode) return@onUi
                if (files.isEmpty()) {
                    AlertDialog.Builder(this).setTitle("Galerie locale").setMessage("Aucun JPEG sauvegardé.")
                        .setNeutralButton("Planches") { _, _ -> showMontages() }.setPositiveButton("Fermer",null).show()
                } else {
                    val names = files.map { "${displayName(it)} — ${it.length()} octets — ${clock.format(Date(it.lastModified()))}" }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Galerie locale : ${files.size} JPEG")
                        .setItems(names) { _, i -> showStoredPhoto(files[i]) }
                        .setNeutralButton("Planches") { _, _ -> showMontages() }.setNegativeButton("Fermer",null).show()
                }
            }
        }
    }
    private fun showMontages() {
        PhotoStore.io.execute {
            val files = MontageStore(this).files()
            onUi {
                if (!adminMode) return@onUi
                val builder = AlertDialog.Builder(this).setTitle("Planches locales : ${files.size}")
                    .setNeutralButton("Originaux") { _, _ -> showGallery() }.setNegativeButton("Fermer",null)
                if (files.isEmpty()) builder.setMessage("Aucune planche enregistrée.")
                else builder.setItems(files.map { "${clock.format(Date(it.lastModified()))} · ${it.name}" }.toTypedArray()) { _, i -> showStoredPhoto(files[i], true) }
                builder.show()
            }
        }
    }
    private fun showStoredPhoto(file: File, isMontage: Boolean = false) {
        PhotoStore.io.execute {
            val bitmap = try { store.preview(file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            onUi {
                if (!adminMode) return@onUi
                val view = ImageView(this).apply {
                    setImageBitmap(bitmap); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.BLACK); maxHeight = dp(320)
                }
                AlertDialog.Builder(this).setTitle(displayName(file)).setView(view)
                    .setMessage(if (bitmap == null) "Aperçu indisponible — original conservé." else "${file.length()} octets · ${if (isMontage) "Planche JPEG" else "JPEG original"}")
                    .setPositiveButton("Exporter le JPEG") { _, _ ->
                        exportFile = file
                        try {
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE); type = "image/jpeg"; putExtra(Intent.EXTRA_TITLE, file.name)
                            }, 301)
                        } catch (e: Exception) { exportFile = null; append("Export impossible : ${e.message}") }
                    }.setNeutralButton("Galerie") { _, _ -> if (isMontage) showMontages() else showGallery() }.setNegativeButton("Fermer",null).show()
            }
        }
    }
    @Deprecated("Uses Android's document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == 320) {
            montageEditor?.picked(if(resultCode==RESULT_OK) data?.data else null)
            return
        }
        if (requestCode in 310..312) {
            val page=BackdropPage.values()[requestCode-310]
            val uri=data?.data
            if(resultCode==RESULT_OK && uri!=null) importBackdrop(page,uri)
            else if(adminMode) showBackdropSettings(page)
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
        super.onSaveInstanceState(outState); exportFile?.let { outState.putString("exportFile", it.path) }
    }
    override fun onStop() {
        if (::sequence.isInitialized) sequence.stop("Application passée en arrière-plan — séance arrêtée")
        if (::guest.isInitialized) guest.resetFlash()
        setFlashBrightness(false)
        super.onStop()
    }
    override fun onDestroy() {
        alive=false
        montageEditor?.dismiss()
        sessionHandler.removeCallbacks(sessionTicker)
        sessionHandler.removeCallbacks(guestTimeout)
        if (::guest.isInitialized) guest.clearMedia()
        if(::engine.isInitialized) {
            unregisterReceiver(permissionReceiver); unregisterReceiver(usbReceiver); engine.close()
        }
        super.onDestroy()
    }
}
