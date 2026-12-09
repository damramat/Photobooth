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
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import fr.photobooth.diagnostic.session.SessionSequence

/** Guest-only presentation. Does not own a camera, filesystem, network or timer. */
internal class GuestScreen(context: Context, start: () -> Unit, stop: () -> Unit,
                           admin: () -> Unit, home: () -> Unit) : FrameLayout(context) {
    enum class Page { HOME, LIVE, RESULT }
    var page = Page.HOME; private set
    private val ink = Color.rgb(246,239,226)
    private val muted = Color.rgb(189,188,179)
    private val gold = Color.rgb(222,193,145)
    private val dark = Color.rgb(23,32,31)
    private val panel = Color.rgb(32,44,41)
    private val homePanel = FrameLayout(context)
    private val livePanel = FrameLayout(context)
    private val resultPanel = LinearLayout(context)
    private val title = label("", 42f, ink, true).apply { maxLines = 3 }
    private val subtitle = label("", 20f, muted).apply { maxLines = 3 }
    private val availability = label("Connexion à l’appareil photo…", 16f, muted)
    private val startButton = action("Commencer la séance", true, start)
    private val liveImage = image("Aperçu en direct")
    private val reviewImage = image("Dernière photo prise")
    private val reviewText = label("Photo enregistrée", 19f, ink, true)
    private val countdown = label("", 112f, Color.WHITE, true)
    private val liveStatus = label("", 22f, ink, true)
    private val stopButton = action("Annuler", false, stop)
    private val resultTitle = label("", 34f, ink, true)
    private val resultMessage = label("", 17f, muted)
    private val resultImages = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val resultNote = label("", 15f, muted)
    private var resultSlots = emptyList<ImageView>()
    private val retry = action("Recommencer", false, start)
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
        addView(homePanel, LayoutParams(-1,-1)); addView(livePanel, LayoutParams(-1,-1)); addView(resultPanel, LayoutParams(-1,-1))
        val center = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24),dp(10),dp(24),dp(10))
        }
        val brand = label("P H O T O B O O T H", 15f, gold, true)
        center.addView(brand, LinearLayout.LayoutParams(-1,-2))
        center.addView(title, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(18) })
        center.addView(subtitle, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(10) })
        center.addView(startButton, LinearLayout.LayoutParams(-2,dp(72)).apply { topMargin = dp(28) })
        center.addView(availability, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(14) })
        center.addView(label("3 photos  •  5 secondes avant chaque prise", 15f, muted))
        homePanel.addView(center, LayoutParams(-1,-1))
        homePanel.addView(action("⚙  Administration", false, admin).apply { textSize = 14f },
            LayoutParams(-2,dp(50),Gravity.TOP or Gravity.END).apply { setMargins(dp(12),dp(12),dp(12),dp(12)) })
        livePanel.setBackgroundColor(Color.BLACK)
        livePanel.addView(liveImage, LayoutParams(-1,-1))
        livePanel.addView(reviewImage, LayoutParams(-1,-1))
        livePanel.addView(countdown, LayoutParams(-1,-1).apply { gravity = Gravity.CENTER })
        livePanel.addView(liveStatus, LayoutParams(-1,-2,Gravity.TOP).apply { setMargins(dp(16),dp(14),dp(16),0) })
        liveStatus.background = rounded(Color.argb(200,20,27,26),16)
        livePanel.addView(reviewText, LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(26) })
        reviewText.background = rounded(Color.argb(215,20,27,26),16)
        livePanel.addView(stopButton, LayoutParams(-2,dp(52),Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(16),0,dp(16),dp(16)) })
        resultPanel.apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24),dp(20),dp(24),dp(18)) }
        resultPanel.addView(resultTitle, LinearLayout.LayoutParams(-1,-2))
        resultPanel.addView(resultMessage, LinearLayout.LayoutParams(-1,-2))
        resultPanel.addView(resultImages, LinearLayout.LayoutParams(-1,0,1f).apply { topMargin = dp(16); bottomMargin = dp(10) })
        resultPanel.addView(resultNote, LinearLayout.LayoutParams(-1,-2))
        val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        buttons.addView(retry, LinearLayout.LayoutParams(0,dp(62),1f).apply { rightMargin = dp(8) })
        buttons.addView(action("Terminer", true, home), LinearLayout.LayoutParams(0,dp(62),1f).apply { leftMargin = dp(8) })
        resultPanel.addView(buttons, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) })
        showHome()
    }
    fun welcome(title: String, subtitle: String) { this.title.text = title; this.subtitle.text = subtitle }
    fun readiness(value: Boolean, configured: Boolean, unavailable: Boolean) {
        ready = value; adminConfigured = configured
        startButton.isEnabled = ready && adminConfigured
        retry.isEnabled = ready && adminConfigured
        availability.text = when {
            !configured -> "Configuration initiale nécessaire"
            ready -> "Appareil photo prêt"
            unavailable -> "Appareil photo indisponible — contactez l’organisateur"
            else -> "Appareil photo en préparation — patientez un instant"
        }
        availability.setTextColor(if (ready && configured) gold else muted)
    }
    fun showHome() { clearMedia(); switch(Page.HOME) }
    fun showLive() {
        clearMedia(); switch(Page.LIVE)
        liveStatus.text = "Préparez-vous !"; countdown.visibility = GONE; reviewImage.visibility = GONE
        reviewText.visibility = GONE; stopButton.isEnabled = true
    }
    fun frame(bitmap: Bitmap?) { if (page == Page.LIVE) liveImage.setImageBitmap(bitmap) }
    fun photo(bitmap: Bitmap?) { if (page == Page.LIVE) reviewBitmap = bitmap }
    fun render(view: SessionSequence.View) {
        if (page != Page.LIVE) return
        val showingPhoto = view.phase == SessionSequence.Phase.REVIEW && reviewBitmap != null
        if (showingPhoto) reviewImage.setImageBitmap(reviewBitmap) else reviewImage.setImageDrawable(null)
        reviewImage.visibility = if (showingPhoto) VISIBLE else GONE
        reviewText.visibility = if (view.phase == SessionSequence.Phase.REVIEW) VISIBLE else GONE
        countdown.visibility = if (view.countdown != null) VISIBLE else GONE
        countdown.text = view.countdown?.toString().orEmpty()
        countdown.setBackgroundColor(Color.argb(65,0,0,0))
        liveStatus.text = when (view.phase) {
            SessionSequence.Phase.COUNTDOWN -> "Photo ${view.count + 1} sur ${view.target} · Souriez !"
            SessionSequence.Phase.CAPTURING -> "Photo ${view.count + 1} sur ${view.target} · Ne bougez plus"
            SessionSequence.Phase.REVIEW -> "Photo ${view.count} sur ${view.target}"
            else -> "${view.count} sur ${view.target} · Un instant…"
        }
        stopButton.isEnabled = view.active && !view.stopping
        if (view.stopping) liveStatus.text = "Annulation en cours…"
    }
    fun showResult(count: Int, successful: Boolean) {
        clearMedia(); switch(Page.RESULT)
        resultTitle.text = if (successful) "Vos photos sont prêtes !" else "Séance interrompue"
        resultMessage.text = if (successful) "Merci d’avoir posé !" else "Vous pouvez recommencer dès que l’appareil est prêt."
        resultNote.text = if (count > 0) "$count photo${if (count > 1) "s" else ""} enregistrée${if (count > 1) "s" else ""} sur la borne." else "Aucune photo enregistrée pour cette séance."
        // A later delivery module can add actions here. No non-functional QR/print buttons.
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
            if (bitmaps.any { it == null }) resultNote.text = "Certains aperçus sont indisponibles. Les JPEG restent enregistrés."
        }
    }
    fun clearMedia() {
        liveImage.setImageDrawable(null); reviewImage.setImageDrawable(null); reviewBitmap = null
        resultSlots.forEach { it.setImageDrawable(null) }; resultSlots = emptyList(); resultImages.removeAllViews()
    }
    private fun switch(value: Page) {
        page = value
        homePanel.visibility = if (value == Page.HOME) VISIBLE else GONE
        livePanel.visibility = if (value == Page.LIVE) VISIBLE else GONE
        resultPanel.visibility = if (value == Page.RESULT) VISIBLE else GONE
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
