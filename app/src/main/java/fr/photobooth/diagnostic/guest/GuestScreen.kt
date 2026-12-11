package fr.photobooth.diagnostic.guest

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageButton
import fr.photobooth.diagnostic.R
import android.widget.LinearLayout
import android.widget.TextView
import fr.photobooth.diagnostic.session.SessionSequence

/** Guest-only presentation. Does not own a camera, filesystem, network or timer. */
internal class GuestScreen(context: Context, start: (GuestMode) -> Unit, stop: () -> Unit,
                           admin: () -> Unit, home: () -> Unit, resume: () -> Unit,
                           private val flashReady: (String, Int) -> Unit, private val flashBrightness: (Boolean) -> Unit) : FrameLayout(context) {
    enum class Page { HOME, LIVE, RESULT }
    var page = Page.HOME; private set
    private val ink = Color.rgb(246,239,226)
    private val muted = Color.rgb(189,188,179)
    private val gold = Color.rgb(222,193,145)
    private val dark = Color.rgb(27,29,32)
    private val panel = Color.rgb(32,44,41)
    private val homePanel = FrameLayout(context)
    private val homeBackground = backdropImage()
    private val reviewBackground = backdropImage()
    private val resultBackground = backdropImage()
    private val resultRoot = FrameLayout(context)
    private val livePanel = FrameLayout(context)
    private val resultPanel = LinearLayout(context)
    private val title = label("", 42f, ink, true).apply { maxLines = 3 }
    private val subtitle = label("", 20f, muted).apply { maxLines = 3 }
    private val availability = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
    private var mode = GuestMode.CLASSIC
    private var animation = CountdownAnimation.PULSE
    private var lastDigit: Int? = null
    private var countdownTone: android.media.ToneGenerator? = null
    private val startButton = action("Mode classique", true) { mode = GuestMode.CLASSIC; start(mode) }
    private val fastButton = action("Mode rafale", false) { mode = GuestMode.FAST; start(mode) }
    private val liveImage = image("Aperçu en direct")
    private val reviewPanel = FrameLayout(context)
    private val reviewImage = ReviewPhotoView(context).apply { contentDescription = "Dernière photo prise" }
    private var reviewing = false
    private val flashOverlay = View(context).apply { setBackgroundColor(Color.WHITE); visibility = GONE; isClickable = true; isFocusable = false }
    private var flashRunning = false
    private var exposureDone = false
    private var flashEpoch = 0L
    private val reviewText = label("Photo enregistrée", 19f, ink, true)
    private val countdown = label("", 112f, Color.WHITE, true).apply { setShadowLayer(8f,0f,2f,Color.BLACK) }
    private val liveStatus = label("", 22f, ink, true)
    private val stopButton = action("Annuler", false, stop)
    private val resultTitle = label("", 34f, ink, true)
    private val resultMessage = label("", 17f, muted)
    private val resultImages = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val resultNote = label("", 15f, muted)
    private var resultSlots = emptyList<ImageView>()
    private var resumeResult = false
    private val retry = action("Recommencer", false) { if (resumeResult) resume() else start(mode) }
    private val homeButton = action("Terminer", true, home)
    private val montage = ReviewPhotoView(context).apply { contentDescription = "Planche de trois photos"; visibility = GONE; rotation = -1.5f }
    private val qrImage = ImageView(context).apply {
        scaleType=ImageView.ScaleType.FIT_CENTER; contentDescription="QR code privé de cette séance"
    }
    private val qrPanel = LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; visibility=GONE
        setPadding(dp(10),dp(10),dp(10),dp(10)); background=rounded(Color.rgb(250,248,241),12)
        addView(label("Scannez vos photos",16f,dark,true),LinearLayout.LayoutParams(-1,-2))
        addView(qrImage,LinearLayout.LayoutParams(-1,0,1f))
        addView(label("Gardez le lien. Si l’envoi est en cours, revenez plus tard.",13f,dark),LinearLayout.LayoutParams(-1,-2))
    }
    private val deliveryRow = LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER }
    private var ready = false
    private var adminConfigured = false
    private var reviewBitmap: Bitmap? = null

    init {
        setBackgroundColor(dark)
        // System bars are hidden in guest mode; respect cutouts and any bars shown by a swipe.
        setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left,b.top,b.right,b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            }
            insets
        }
        addView(homePanel, LayoutParams(-1,-1)); addView(livePanel, LayoutParams(-1,-1)); addView(resultRoot, LayoutParams(-1,-1))
        homePanel.addView(homeBackground, LayoutParams(-1,-1))
        resultRoot.addView(resultBackground, LayoutParams(-1,-1))
        resultRoot.addView(resultPanel, LayoutParams(-1,-1))
        val center = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24),dp(10),dp(24),dp(10))
        }
        val brand = label("P H O T O B O O T H", 15f, gold, true)
        listOf(brand, title, subtitle).forEach { it.setShadowLayer(dp(4).toFloat(),0f,dp(1).toFloat(),Color.BLACK) }
        center.addView(brand, LinearLayout.LayoutParams(-1,-2))
        center.addView(title, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(18) })
        center.addView(subtitle, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(10) })
        val modes = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        modes.addView(startButton, LinearLayout.LayoutParams(0,dp(72),1f).apply { rightMargin = dp(8) })
        modes.addView(fastButton, LinearLayout.LayoutParams(0,dp(72),1f).apply { leftMargin = dp(8) })
        center.addView(modes, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(28) })
        homePanel.addView(center, LayoutParams(-1,-1).apply { setMargins(dp(36),dp(56),dp(36),dp(56)) })
        val gear = ImageButton(context).apply {
            setImageResource(R.drawable.ic_guest_settings); setColorFilter(muted)
            scaleType = ImageView.ScaleType.CENTER_INSIDE; contentDescription = "Administration"
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(35,255,255,255)),null,rounded(Color.WHITE,24))
            setPadding(dp(13),dp(13),dp(13),dp(13)); setOnClickListener { admin() }
        }
        homePanel.addView(gear, LayoutParams(dp(48),dp(48),Gravity.TOP or Gravity.END).apply { topMargin = dp(8); rightMargin = dp(8) })
        homePanel.addView(availability, LayoutParams(dp(19),dp(19),Gravity.TOP or Gravity.END).apply { topMargin = dp(23); rightMargin = dp(62) })
        livePanel.setBackgroundColor(Color.BLACK)
        livePanel.addView(liveImage, LayoutParams(-1,-1))
        reviewPanel.addView(reviewBackground, LayoutParams(-1,-1))
        reviewPanel.addView(reviewImage, LayoutParams(-2,-2,Gravity.CENTER).apply { setMargins(dp(48),dp(66),dp(48),dp(76)) })
        livePanel.addView(reviewPanel, LayoutParams(-1,-1))
        reviewPanel.visibility = GONE
        livePanel.addView(countdown, LayoutParams(-1,-1).apply { gravity = Gravity.CENTER })
        livePanel.addView(liveStatus, LayoutParams(-1,-2,Gravity.TOP).apply { setMargins(dp(16),dp(14),dp(16),0) })
        liveStatus.background = rounded(Color.argb(200,20,27,26),16)
        livePanel.addView(reviewText, LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(26) })
        reviewText.background = rounded(Color.argb(215,20,27,26),16)
        livePanel.addView(stopButton, LayoutParams(-2,dp(52),Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(16),0,dp(16),dp(16)) })
        resultPanel.apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24),dp(12),dp(24),dp(12)) }
        resultTitle.background = rounded(Color.argb(200,20,27,26),12)
        resultMessage.background = rounded(Color.argb(180,20,27,26),12)
        resultNote.background = rounded(Color.argb(180,20,27,26),12)
        resultPanel.addView(resultTitle, LinearLayout.LayoutParams(-2,-2))
        resultPanel.addView(resultMessage, LinearLayout.LayoutParams(-2,-2))
        val resultContent = FrameLayout(context)
        resultContent.addView(resultImages, LayoutParams(-1,-1))
        resultContent.addView(montage, LayoutParams(-2,-2,Gravity.CENTER).apply { setMargins(dp(16),dp(8),dp(16),dp(8)) })
        // Give the print priority. GONE QR panel leaves the full width to the montage.
        deliveryRow.addView(resultContent,LinearLayout.LayoutParams(0,-1,3f))
        deliveryRow.addView(qrPanel,LinearLayout.LayoutParams(0,-1,1f).apply { leftMargin=dp(12) })
        resultPanel.addView(deliveryRow, LinearLayout.LayoutParams(-1,0,1f).apply { topMargin = dp(8); bottomMargin = dp(8) })
        resultPanel.addView(resultNote, LinearLayout.LayoutParams(-2,-2))
        val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        buttons.addView(retry, LinearLayout.LayoutParams(0,dp(62),1f).apply { rightMargin = dp(8) })
        buttons.addView(homeButton, LinearLayout.LayoutParams(0,dp(62),1f).apply { leftMargin = dp(8) })
        resultPanel.addView(buttons, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) })
        addView(flashOverlay, LayoutParams(-1,-1))
        backgrounds(BackdropPage.HOME, BackdropStyle.DARK, null)
        backgrounds(BackdropPage.REVIEW, BackdropStyle.WOOD, null)
        backgrounds(BackdropPage.RESULT, BackdropStyle.WOOD, null)
        showHome()
    }
    fun backgrounds(page: BackdropPage, style: BackdropStyle, bitmap: Bitmap?) {
        val image = when (page) { BackdropPage.HOME -> homeBackground; BackdropPage.REVIEW -> reviewBackground; BackdropPage.RESULT -> resultBackground }
        BackdropStore.apply(image, style, bitmap, page)
    }
    private fun backdropImage() = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun exposureFinished() {
        if (page == Page.LIVE && flashRunning) {
            exposureDone = true
            endFlash()
            liveStatus.text = "Photo prise · enregistrement…"
        }
    }
    fun welcome(title: String, subtitle: String) {
        this.title.text = title; this.subtitle.text = subtitle
        this.subtitle.visibility = if (subtitle.isBlank()) GONE else VISIBLE
    }
    fun countdownSound(enabled: Boolean) {
        if(enabled && countdownTone==null) countdownTone=runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC,65) }.getOrNull()
        if(!enabled) releaseSound()
    }
    fun releaseSound() { countdownTone?.release(); countdownTone=null }
    fun mirrorLive(enabled: Boolean) { liveImage.scaleX = if(enabled) -1f else 1f }
    fun countdownAnimation(value: CountdownAnimation) { animation = value }
    fun readiness(value: Boolean, configured: Boolean, unavailable: Boolean) {
        ready = value; adminConfigured = configured
        startButton.isEnabled = ready && adminConfigured
        fastButton.isEnabled = ready && adminConfigured
        retry.isEnabled = ready && adminConfigured
        availability.contentDescription = when {
            !configured -> "Configuration initiale nécessaire"
            ready -> "Appareil photo prêt"
            unavailable -> "Appareil photo indisponible — contactez l’organisateur"
            else -> "Appareil photo en préparation — patientez un instant"
        }
        availability.setImageResource(if (unavailable) R.drawable.ic_guest_camera_off else R.drawable.ic_guest_camera)
        availability.setColorFilter(when { unavailable -> Color.rgb(232,100,100); ready && configured -> Color.rgb(112,201,147); else -> gold })
    }
    fun showHome() { clearMedia(); switch(Page.HOME) }
    fun showResumedLive() = showLive(mode)
    fun showLive(selectedMode: GuestMode) {
        mode = selectedMode; clearMedia(); switch(Page.LIVE)
        liveStatus.text = "Préparez-vous !"; countdown.visibility = GONE; reviewPanel.visibility = GONE
        reviewText.visibility = GONE; stopButton.isEnabled = true
    }
    fun frame(bitmap: Bitmap?) { if (page == Page.LIVE) liveImage.setImageBitmap(bitmap) }
    fun photo(bitmap: Bitmap?) { if (page == Page.LIVE) reviewBitmap = bitmap }
    fun render(view: SessionSequence.View) {
        if (page != Page.LIVE) return
        val showingPhoto = view.phase == SessionSequence.Phase.REVIEW && reviewBitmap != null
        if (showingPhoto && !reviewing) {
            reviewImage.setImageBitmap(reviewBitmap)
            reviewImage.animate().cancel(); reviewImage.alpha = 0f; reviewImage.rotation = -7f
            reviewImage.scaleX = .94f; reviewImage.scaleY = .94f
            reviewImage.animate().alpha(1f).rotation(-3f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
        } else if (!showingPhoto && reviewing) reviewImage.setImageDrawable(null)
        reviewing = showingPhoto
        reviewPanel.visibility = if (showingPhoto) VISIBLE else GONE
        reviewText.visibility = if (view.phase == SessionSequence.Phase.REVIEW) VISIBLE else GONE
        reviewText.text = if (showingPhoto) "Votre photo ${view.count} sur ${view.target}" else "Photo enregistrée"
        if (view.phase == SessionSequence.Phase.FLASH) beginFlash(view.sessionId, view.count + 1)
        else if (view.phase != SessionSequence.Phase.CAPTURING) endFlash()
        renderDigit(view.countdown)
        liveStatus.text = when (view.phase) {
            SessionSequence.Phase.COUNTDOWN -> "Photo ${view.count + 1} sur ${view.target} · Souriez !"
            SessionSequence.Phase.FLASH -> "Photo ${view.count + 1} sur ${view.target} · Souriez !"
            SessionSequence.Phase.CAPTURING -> if (exposureDone) "Photo prise · enregistrement…" else "Photo ${view.count + 1} sur ${view.target} · Ne bougez plus"
            SessionSequence.Phase.REVIEW -> "Photo ${view.count} sur ${view.target}"
            else -> "${view.count} sur ${view.target} · Un instant…"
        }
        stopButton.isEnabled = view.active && !view.stopping
        if (view.stopping) liveStatus.text = "Annulation en cours…"
    }
    private fun renderDigit(digit: Int?) {
        if (digit == lastDigit) return
        lastDigit = digit
        countdown.animate().cancel(); countdown.alpha = 1f; countdown.scaleX = 1f; countdown.scaleY = 1f
        countdown.rotation = 0f; countdown.translationY = 0f; countdown.translationX = 0f
        countdown.visibility = if (digit == null) GONE else VISIBLE
        countdown.text = digit?.toString().orEmpty()
        countdown.setBackgroundColor(Color.TRANSPARENT)
        if(digit!=null) runCatching { countdownTone?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP,110) }
        if (digit != null) when (animation) {
            CountdownAnimation.NONE -> Unit
            CountdownAnimation.POP -> {
                countdown.scaleX = 1.12f; countdown.scaleY = 1.12f
                countdown.animate().scaleX(1f).scaleY(1f).setInterpolator(DecelerateInterpolator()).setDuration(220).start()
            }
            CountdownAnimation.FADE -> {
                countdown.alpha = .25f; countdown.animate().alpha(1f).setInterpolator(DecelerateInterpolator()).setDuration(250).start()
            }
            CountdownAnimation.BOUNCE -> {
                countdown.scaleX = .25f; countdown.scaleY = .25f; countdown.translationY = -dp(60).toFloat()
                countdown.animate().scaleX(1f).scaleY(1f).translationY(0f).setInterpolator(OvershootInterpolator(2.8f)).setDuration(550).start()
            }
            CountdownAnimation.SPIN -> {
                countdown.rotation = -270f; countdown.scaleX = .15f; countdown.scaleY = .15f; countdown.alpha = .15f
                countdown.animate().rotation(0f).scaleX(1f).scaleY(1f).alpha(1f).setInterpolator(OvershootInterpolator(1.7f)).setDuration(500).start()
            }
            CountdownAnimation.SLIDE -> {
                countdown.translationX = dp(160).toFloat(); countdown.alpha = 0f
                countdown.animate().translationX(0f).alpha(1f).setInterpolator(OvershootInterpolator(1.8f)).setDuration(420).start()
            }
            CountdownAnimation.PULSE -> {
                countdown.scaleX = 1.85f; countdown.scaleY = 1.85f; countdown.alpha = .45f
                countdown.animate().scaleX(1f).scaleY(1f).alpha(1f).setInterpolator(OvershootInterpolator(1.6f)).setDuration(440).start()
            }
        }
    }
    fun showResult(count: Int, successful: Boolean, resumable: Boolean) {
        endFlash(); clearMedia(keepFlash = true); switch(Page.RESULT)
        resumeResult = resumable
        retry.text = if (resumable) "Reprendre" else "Recommencer"
        homeButton.text = if (successful) "Terminer" else "Accueil"
        resultTitle.text = if (successful) "Vos photos sont prêtes !" else "Séance interrompue"
        resultMessage.text = if (successful) "Création de votre planche…" else if (resumable) "Reprenez les photos manquantes ou retournez à l’accueil." else "Vous pouvez recommencer dès que l’appareil est prêt."
        resultNote.text = if (count > 0) "$count photo${if (count > 1) "s" else ""} enregistrée${if (count > 1) "s" else ""} sur la borne." else "Aucune photo enregistrée pour cette séance."
        // The entire content area is reserved for the montage until delivery is implemented.
        resultImages.visibility = if (successful) INVISIBLE else VISIBLE; montage.visibility = GONE
        resultSlots = (0 until count).map { index ->
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5),dp(5),dp(5),dp(5)); background = rounded(panel,12) }
            val image = image("Photo ${index + 1}")
            column.addView(image, LinearLayout.LayoutParams(-1,0,1f))
            column.addView(label("Photo ${index + 1}",14f,muted), LinearLayout.LayoutParams(-1,-2))
            resultImages.addView(column, LinearLayout.LayoutParams(0,-1,1f).apply { setMargins(dp(5),0,dp(5),0) })
            image
        }
    }
    fun resultPreviews(bitmaps: List<Bitmap?>) {
        if (page == Page.RESULT && bitmaps.size == resultSlots.size) {
            resultSlots.forEachIndexed { index, image -> image.setImageBitmap(bitmaps[index]) }
            if (resultImages.visibility == INVISIBLE) {
                resultImages.visibility = VISIBLE
                resultMessage.text = "Planche indisponible — voici vos photos"
            }
            if (bitmaps.any { it == null }) resultNote.text = "Certains aperçus sont indisponibles. Les JPEG restent enregistrés."
        }
    }
    fun resultMontage(bitmap: Bitmap) {
        if (page != Page.RESULT) return
        resultSlots.forEach { it.setImageDrawable(null) }; resultSlots = emptyList(); resultImages.removeAllViews()
        resultImages.visibility = GONE; montage.setImageBitmap(bitmap); montage.visibility = VISIBLE
        resultMessage.text = "Merci d’avoir posé !"
        resultNote.text = "Planche enregistrée · 3 photos originales conservées"
    }
    fun resultShare(qr:Bitmap?) {
        if(page!=Page.RESULT) return
        qrImage.setImageBitmap(qr); qrPanel.visibility=if(qr==null) GONE else VISIBLE
    }
    private fun beginFlash(id: String, index: Int) {
        if (flashRunning) return
        exposureDone = false; flashRunning = true; val token = ++flashEpoch
        flashOverlay.animate().cancel(); flashOverlay.alpha = 0f; flashOverlay.visibility = VISIBLE
        flashBrightness(true)
        flashOverlay.animate().alpha(1f).setInterpolator(DecelerateInterpolator()).setDuration(100).withEndAction {
            // Cross two UI frame boundaries at full opacity before allowing the shutter request.
            flashOverlay.postOnAnimation { flashOverlay.postOnAnimation {
                if (flashRunning && token == flashEpoch && page == Page.LIVE) flashReady(id,index)
            } }
        }.start()
    }
    private fun endFlash() {
        if (!flashRunning) return
        flashRunning = false; val token = ++flashEpoch
        flashOverlay.animate().cancel()
        flashOverlay.animate().alpha(0f).setInterpolator(DecelerateInterpolator()).setDuration(140).withEndAction {
            if (token == flashEpoch) { flashOverlay.visibility = GONE; flashBrightness(false) }
        }.start()
    }
    fun resetFlash() {
        ++flashEpoch; flashRunning = false; exposureDone = false; flashOverlay.animate().cancel(); flashOverlay.alpha = 0f
        flashOverlay.visibility = GONE; flashBrightness(false)
    }
    fun clearMedia(keepFlash: Boolean = false) {
        if (!keepFlash) resetFlash()
        countdownTone?.stopTone()
        reviewing = false; reviewPanel.visibility = GONE; reviewImage.animate().cancel()
        renderDigit(null); montage.setImageDrawable(null); montage.visibility = GONE
        qrImage.setImageDrawable(null); qrPanel.visibility=GONE
        liveImage.setImageDrawable(null); reviewImage.setImageDrawable(null); reviewBitmap = null
        resultSlots.forEach { it.setImageDrawable(null) }; resultSlots = emptyList(); resultImages.removeAllViews()
    }
    private fun switch(value: Page) {
        page = value
        homePanel.visibility = if (value == Page.HOME) VISIBLE else GONE
        livePanel.visibility = if (value == Page.LIVE) VISIBLE else GONE
        resultRoot.visibility = if (value == Page.RESULT) VISIBLE else GONE
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER; setPadding(dp(8),dp(6),dp(8),dp(6))
        if (bold) typeface = Typeface.create(if (size in 30f..60f) "serif" else "sans-serif-medium", Typeface.NORMAL)
    }
    private fun image(description: String) = ImageView(context).apply {
        contentDescription = description; scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK)
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun action(value: String, primary: Boolean, click: () -> Unit) = Button(context).apply {
        text = value; textSize = 19f; isAllCaps = false; gravity = Gravity.CENTER; minWidth = dp(100)
        setPadding(dp(22),dp(8),dp(22),dp(8))
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(muted,if(primary) dark else ink)))
        val content = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),rounded(Color.rgb(59,66,63),16))
            addState(intArrayOf(),rounded(if(primary) gold else panel,16))
        }
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(40,255,255,255)), content, null)
        setOnClickListener { click() }
    }
}
