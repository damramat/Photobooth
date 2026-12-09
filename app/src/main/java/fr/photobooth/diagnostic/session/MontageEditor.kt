package fr.photobooth.diagnostic.session

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import fr.photobooth.diagnostic.guest.GuestMode
import fr.photobooth.diagnostic.storage.PhotoStore

/** An explicit preview button renders the current unsaved draft using the production renderer. */
internal class MontageEditor(private val activity: Activity, private val mode: GuestMode,
    initial: MontageTemplate, private val launchPicker: () -> Unit, private val closed: () -> Unit) {
    private val settings=MontageSettings(activity)
    private var dialog: AlertDialog?=null
    private var busy=false
    private var pickingOverlay=false
    private var background=initial.background
    private var overlay=initial.overlay
    private val drafts=mutableSetOf<String>()
    private var saved=false
    private val layout=spinner(MontageLayout.values().map{it.label},initial.layout.ordinal)
    private val font=spinner(MontageFont.values().map{it.label},initial.font.ordinal)
    private val title=field(initial.title,100)
    private val subtitle=field(initial.subtitle,160)
    private val paper=field(initial.paper,7)
    private val ink=field(initial.ink,7)
    private val margin=field(initial.margin.toString(),3,true)
    private val gap=field(initial.gap.toString(),3,true)
    private val size=field(initial.textSize.toString(),3,true)
    private val crop=CheckBox(activity).apply { text="Remplir les cadres (recadrage au centre)"; isChecked=initial.crop }
    private val realPhotos=CheckBox(activity).apply { text="Tester avec les 3 dernières photos enregistrées" }
    private val preview=ImageView(activity).apply { scaleType=ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xff17191b.toInt()); contentDescription="Aperçu de la planche" }
    private val status=label("")
    private val bgLabel=label("")
    private val overlayLabel=label("")
    private val bgImport=button("Importer un fond") { pick(false) }
    private val overlayImport=button("Importer un cadre PNG") { pick(true) }
    private val bgRemove=button("Retirer") { background=null; assetsChanged() }
    private val overlayRemove=button("Retirer") { overlay=null; assetsChanged() }
    private val renderButton=button("Actualiser l’aperçu") { updatePreview() }
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density+.5f).toInt()
    private fun label(s:String)=TextView(activity).apply { text=s; textSize=14f; setPadding(0,dp(8),0,dp(2)) }
    private fun button(s:String,action:()->Unit)=Button(activity).apply { text=s; isAllCaps=false; setOnClickListener{action()} }
    private fun field(s:String,max:Int,number:Boolean=false)=EditText(activity).apply {
        setSingleLine(true); inputType=if(number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        filters=arrayOf(InputFilter.LengthFilter(max)); setText(s)
    }
    private fun spinner(items:List<String>,selected:Int)=Spinner(activity).apply {
        adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_item,items).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }; setSelection(selected)
    }
    private fun column()=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),dp(8),dp(12),dp(8)) }
    private fun row(vararg views:View)=LinearLayout(activity).apply {
        orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
        views.forEach{ addView(it,LinearLayout.LayoutParams(0,-2,1f)) }
    }
    private fun labeled(s:String,v:View)=column().apply { addView(label(s)); addView(v,LinearLayout.LayoutParams(-1,-2)) }
    private fun colorField(caption:String, input:EditText)=column().apply {
        addView(label(caption)); addView(input)
        addView(button("Palette") {
            val values=arrayOf("#FFFFFF","#F8F3EA","#E7D7C2","#D5E4D9","#20352D","#DEC191","#424841","#1B1D20","#000000")
            val names=arrayOf("Blanc","Crème","Beige","Vert doux","Vert profond","Doré","Gris vert","Anthracite","Noir")
            AlertDialog.Builder(activity).setTitle(caption).setItems(names.mapIndexed { i,name -> "$name · ${values[i]}" }.toTypedArray()) { _,i -> input.setText(values[i]) }.show()
        })
    }
    fun show() {
        val fields=column().apply {
            addView(label("Disposition et format 10 × 15 cm")); addView(layout)
            addView(label("Titre de la planche (facultatif)")); addView(title)
            addView(label("Sous-titre (facultatif)")); addView(subtitle)
            addView(label("Police du titre")); addView(font)
            addView(row(colorField("Fond #RRGGBB",paper),colorField("Texte #RRGGBB",ink)))
            addView(row(labeled("Marge 0–120 px",margin),labeled("Espacement 0–100 px",gap),labeled("Titre 24–100 px",size)))
            addView(crop)
            addView(bgLabel); addView(row(bgImport,bgRemove))
            addView(overlayLabel); addView(row(overlayImport,overlayRemove))
            addView(label("Le cadre PNG est superposé à toute la planche. Utilisez un PNG transparent du même format que le modèle."))
        }
        val visual=column().apply {
            addView(preview,LinearLayout.LayoutParams(-1,dp(260))); addView(realPhotos); addView(renderButton); addView(status)
            addView(label("Les zones numérotées simulent des photos paysage. Les 3 dernières photos peuvent provenir de séances différentes."))
        }
        val body=LinearLayout(activity).apply {
            orientation=if(activity.resources.configuration.screenWidthDp>=760) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if(orientation==LinearLayout.HORIZONTAL) { val scroll=ScrollView(activity).apply { addView(fields) }; addView(scroll,LinearLayout.LayoutParams(0,dp(440),1f)); addView(visual,LinearLayout.LayoutParams(0,-2,1f)) }
            else { val all=column().apply { addView(visual); addView(fields) }; addView(ScrollView(activity).apply { addView(all) },LinearLayout.LayoutParams(-1,dp(480))) }
        }
        val d=AlertDialog.Builder(activity).setTitle("Planche · ${if(mode==GuestMode.CLASSIC) "Classique" else "Rafale"}")
            .setView(body).setPositiveButton("Enregistrer",null).setNegativeButton("Annuler",null).create()
        dialog=d
        d.setOnDismissListener {
            dialog=null; preview.setImageDrawable(null)
            val keep=if(saved) setOfNotNull(background,overlay) else emptySet()
            drafts.filter{it !in keep}.forEach{ settings.deleteDraft(it) }; drafts.clear(); closed()
        }
        d.show()
        d.window?.setLayout(minOf((activity.resources.displayMetrics.widthPixels * .93f).toInt(),dp(1100)), -2)
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(busy) return@setOnClickListener
            val t=read() ?: return@setOnClickListener
            if(settings.save(mode,t)) { saved=true; d.dismiss() } else status.text="Enregistrement impossible."
        }
        assetsChanged(); updatePreview()
    }
    private fun read(): MontageTemplate? {
        fun value(v:EditText)=v.text.toString().trim()
        val m=value(margin).toIntOrNull(); val g=value(gap).toIntOrNull(); val z=value(size).toIntOrNull()
        if(!MontageTemplate.validColor(value(paper))) { paper.error="Format #RRGGBB"; return null }
        if(!MontageTemplate.validColor(value(ink))) { ink.error="Format #RRGGBB"; return null }
        if(m==null || m !in 0..120) { margin.error="0 à 120"; return null }
        if(g==null || g !in 0..100) { gap.error="0 à 100"; return null }
        if(z==null || z !in 24..100) { size.error="24 à 100"; return null }
        return MontageTemplate(MontageLayout.values()[layout.selectedItemPosition],value(title),value(subtitle),value(paper),value(ink),MontageFont.values()[font.selectedItemPosition],m,g,crop.isChecked,background,overlay,z)
    }
    private fun assetsChanged() {
        bgLabel.text=if(background==null) "Image de fond : aucune" else "Image de fond : importée"
        overlayLabel.text=if(overlay==null) "Cadre : aucun" else "Cadre : importé"
        status.text="Actualisez l’aperçu pour afficher les modifications."
    }
    private fun setBusy(value:Boolean) {
        busy=value; listOf(bgImport,overlayImport,bgRemove,overlayRemove,renderButton).forEach{it.isEnabled=!value}
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled=!value
    }
    private fun updatePreview() {
        if(busy) return
        val t=read() ?: return
        val usePhotos=realPhotos.isChecked
        setBusy(true); status.text="Génération de l’aperçu…"
        PhotoStore.io.execute {
            val result=runCatching {
                val bitmaps=mutableListOf<android.graphics.Bitmap>()
                try {
                    if(usePhotos) {
                        val source=PhotoStore(activity); val files=source.files().take(3).reversed()
                        require(files.size==3) { "Trois JPEG doivent être disponibles dans la galerie." }
                        files.forEach { bitmaps.add(source.preview(it) ?: error("Photo illisible : ${it.name}")) }
                    }
                    MontageStore(activity).render(t,bitmaps)
                } finally { bitmaps.forEach { it.recycle() } }
            }
            activity.runOnUiThread {
                val bitmap=result.getOrNull()
                if(dialog?.isShowing!=true) { bitmap?.recycle(); return@runOnUiThread }
                if(bitmap!=null) { preview.setImageBitmap(bitmap); status.text="${t.layout.width} × ${t.layout.height} px · aperçu du brouillon" }
                else status.text="Aperçu impossible : ${result.exceptionOrNull()?.message}"
                setBusy(false)
            }
        }
    }
    private fun pick(isOverlay:Boolean) {
        if(busy) return
        pickingOverlay=isOverlay
        try { launchPicker() } catch(e:Exception) { status.text="Sélecteur inaccessible : ${e.message}" }
    }
    fun picked(uri:Uri?) {
        if(uri==null || dialog?.isShowing!=true || busy) return
        val target=pickingOverlay
        setBusy(true); status.text="Import de l’image…"
        PhotoStore.io.execute {
            val result=runCatching { settings.importAsset(uri) }
            activity.runOnUiThread {
                val name=result.getOrNull()
                if(dialog?.isShowing!=true) { name?.let{settings.deleteDraft(it)}; return@runOnUiThread }
                setBusy(false)
                if(name==null) { status.text="Import impossible : ${result.exceptionOrNull()?.message}"; return@runOnUiThread }
                drafts.add(name)
                if(target) overlay=name else background=name
                assetsChanged(); updatePreview()
            }
        }
    }
    fun dismiss() { dialog?.dismiss() }
}
