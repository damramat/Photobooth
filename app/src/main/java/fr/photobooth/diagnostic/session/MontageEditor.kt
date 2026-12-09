package fr.photobooth.diagnostic.session

import android.app.Activity
import android.app.AlertDialog
import fr.photobooth.diagnostic.admin.AdminUi
import android.os.Handler
import android.os.Looper
import android.text.TextWatcher
import android.text.Editable
import android.widget.AdapterView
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
import fr.photobooth.diagnostic.event.EventProfile
import fr.photobooth.diagnostic.storage.PhotoStore

/** Embedded admin editor; debounced previews use the production renderer. */
internal class MontageEditor(private val activity: Activity, private val mode: GuestMode,
    private val initial: MontageTemplate, private val eventId: String = EventProfile.INITIAL, private val launchPicker: (Boolean) -> Unit, private val closed: () -> Unit, private val back: () -> Unit) {
    private val settings=MontageSettings(activity,eventId)
    private val ui=AdminUi(activity)
    private var opened=true
    private var busy=false
    private var pendingPick:Boolean?=null
    private val handler=Handler(Looper.getMainLooper())
    private val refreshTask=Runnable { updatePreview() }
    private var refreshPending=false
    private lateinit var saveButton:Button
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
    private val realPhotos=CheckBox(activity).apply { text="Tester avec la dernière séance de cet événement" }
    private val preview=ImageView(activity).apply { scaleType=ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xff17191b.toInt()); contentDescription="Aperçu de la planche" }
    private val status=label("")
    private val bgLabel=label("")
    private val overlayLabel=label("")
    private val importFeedback=label("")
    private val bgImport=button("Importer un fond de planche") { pick(false) }
    private val overlayImport=button("Importer un cadre PNG transparent") { pick(true) }
    private val bgRemove=button("Retirer le fond") { background=null; assetsChanged(); schedulePreview() }
    private val overlayRemove=button("Retirer le cadre") { overlay=null; assetsChanged(); schedulePreview() }
    private val renderButton=button("Actualiser l’aperçu") { updatePreview() }
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density+.5f).toInt()
    private fun label(s:String)=ui.label(s,14f,ui.muted).apply { setPadding(0,dp(8),0,dp(2)) }
    private fun button(s:String,action:()->Unit)=ui.button(s,action=action)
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
    fun build():View {
        val fields=column().apply {
            val composition=ui.card("Composition", "Format photo 10 × 15 cm")
            ui.add(composition,layout); ui.add(composition,crop)
            ui.add(composition,labeled("Marge extérieure · 0–120 px",margin))
            ui.add(composition,labeled("Espacement · 0–100 px",gap))
            val images=ui.card("Images du JPEG final", "Ces ressources sont intégrées à la planche, y compris au fichier exporté.")
            ui.add(images,bgLabel); ui.add(images,bgImport); ui.add(images,bgRemove)
            ui.add(images,label("Le fond est derrière les photos et le texte."))
            ui.add(images,overlayLabel); ui.add(images,overlayImport); ui.add(images,overlayRemove)
            ui.add(images,label("Le cadre est au-dessus des photos. Les zones transparentes laissent apparaître les images. Privilégiez un PNG au ratio de la planche.")); ui.add(images,importFeedback)
            val typography=ui.card("Textes et couleurs")
            ui.add(typography,label("Titre de la planche (facultatif)")); ui.add(typography,title)
            ui.add(typography,label("Sous-titre (facultatif)")); ui.add(typography,subtitle)
            ui.add(typography,label("Police du titre")); ui.add(typography,font)
            ui.add(typography,labeled("Taille du titre · 24–100 px",size))
            ui.add(typography,colorField("Couleur de fond",paper)); ui.add(typography,colorField("Couleur du texte",ink))
            val sections=listOf(composition,images,typography)
            val tabs=ui.row()
            val buttons=mutableListOf<Button>()
            fun choose(index:Int) {
                sections.forEachIndexed { i,v -> v.visibility=if(i==index) View.VISIBLE else View.GONE }
                buttons.forEachIndexed { i,b ->
                    b.backgroundTintList=android.content.res.ColorStateList.valueOf(if(i==index) ui.accent else ui.raised)
                    b.setTextColor(if(i==index) ui.bg else ui.ink)
                }
            }
            listOf("Composition","Images","Textes").forEachIndexed { i,name -> buttons.add(button(name) { choose(i) }) }
            ui.pair(tabs,*buttons.toTypedArray()); ui.add(this,tabs,0)
            sections.forEach { ui.add(this,it,12) }; choose(0)
        }
        val visual=ui.card("Aperçu de la planche", "Les modifications sont visibles avant enregistrement.").apply {
            addView(preview,LinearLayout.LayoutParams(-1,0,1f).apply{topMargin=dp(12)})
            ui.add(this,realPhotos); ui.add(this,renderButton); ui.add(this,status)
        }
        val page=ui.column(8)
        page.addView(ui.header("Planche · ${if(mode==GuestMode.CLASSIC) "Classique" else "Rafale"}","Modèle du JPEG final · brouillon non appliqué"))
        val wide=activity.resources.configuration.screenWidthDp>=900
        if(wide) {
            val body=ui.row().apply {
                gravity=Gravity.TOP
                addView(ui.scroll(fields),LinearLayout.LayoutParams(0,-1,1f))
                addView(visual,LinearLayout.LayoutParams(0,-1,1.15f).apply{leftMargin=dp(8)})
            }
            page.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        } else {
            val all=column().apply { addView(visual,LinearLayout.LayoutParams(-1,dp(340))); addView(fields) }
            page.addView(ui.scroll(all),LinearLayout.LayoutParams(-1,0,1f))
        }
        saveButton=ui.button("Enregistrer le modèle",true) {
            if(!busy && pendingPick==null) {
                val t=read()
                if(t==null) status.text="Vérifiez les couleurs, marges et tailles dans les onglets Composition et Textes."
                else {
                    if(settings.save(mode,t)) { saved=true; dismiss(); back() }
                    else status.text="Enregistrement impossible."
                }
            }
        }
        val actions=ui.row(); ui.pair(actions,button("Annuler / retour") { requestClose(back) },saveButton); page.addView(actions)
        val watcher=object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=Unit
            override fun afterTextChanged(s:Editable?) { schedulePreview() }
        }
        listOf(title,subtitle,paper,ink,margin,gap,size).forEach { it.addTextChangedListener(watcher) }
        val listener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) { schedulePreview() }
        }
        layout.onItemSelectedListener=listener; font.onItemSelectedListener=listener
        crop.setOnCheckedChangeListener { _,_->schedulePreview() }; realPhotos.setOnCheckedChangeListener { _,_->schedulePreview() }
        assetsChanged(); schedulePreview()
        return page
    }
    private fun schedulePreview() {
        if(!opened) return
        handler.removeCallbacks(refreshTask)
        if(busy || pendingPick!=null) refreshPending=true else handler.postDelayed(refreshTask,350)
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
        status.text="Aperçu à actualiser."
    }
    private fun setBusy(value:Boolean) {
        busy=value; listOf(bgImport,overlayImport,bgRemove,overlayRemove,renderButton).forEach{it.isEnabled=!value}
        if(::saveButton.isInitialized) saveButton.isEnabled=!value && pendingPick==null
    }
    private fun updatePreview() {
        if(!opened || busy || pendingPick!=null) return
        handler.removeCallbacks(refreshTask); refreshPending=false
        val t=read() ?: run { status.text="Brouillon incomplet : vérifiez les champs."; return }
        val usePhotos=realPhotos.isChecked
        setBusy(true); status.text="Génération de l’aperçu…"
        PhotoStore.io.execute {
            val result=runCatching {
                val bitmaps=mutableListOf<android.graphics.Bitmap>()
                try {
                    if(usePhotos) {
                        val source=PhotoStore(activity); val files=SessionStore(activity).all().firstOrNull { it.eventId==eventId && it.photos.size==3 }?.let { record -> val indexed=source.files().associateBy { it.name }; record.photos.mapNotNull { indexed[it] } } ?: emptyList()
                        require(files.size==3) { "Une séance de trois JPEG est nécessaire dans cet événement." }
                        files.forEach { bitmaps.add(source.preview(it) ?: error("Photo illisible : ${it.name}")) }
                    }
                    MontageStore(activity).render(t,bitmaps)
                } finally { bitmaps.forEach { it.recycle() } }
            }
            activity.runOnUiThread {
                val bitmap=result.getOrNull()
                if(!opened) { bitmap?.recycle(); return@runOnUiThread }
                if(bitmap!=null) { preview.setImageBitmap(bitmap); status.text="${t.layout.width} × ${t.layout.height} px · aperçu du brouillon" }
                else status.text="Aperçu impossible : ${result.exceptionOrNull()?.message}"
                setBusy(false)
                if(refreshPending) schedulePreview()
            }
        }
    }
    private fun pick(isOverlay:Boolean) {
        if(!opened || busy || pendingPick!=null) return
        handler.removeCallbacks(refreshTask)
        pendingPick=isOverlay
        setBusy(true); status.text=if(isOverlay) "Sélection d’un cadre PNG…" else "Sélection d’un fond de planche…"; importFeedback.text=status.text
        try { launchPicker(isOverlay) } catch(e:Exception) { pendingPick=null; setBusy(false); status.text="Sélecteur inaccessible : ${e.message}"; importFeedback.text=status.text }
    }
    fun picked(target:Boolean,uri:Uri?) {
        if(!opened || pendingPick!=target) return
        pendingPick=null
        if(uri==null) { setBusy(false); status.text="Import annulé."; importFeedback.text=status.text; if(refreshPending) schedulePreview(); return }
        setBusy(true); status.text="Import de l’image…"; importFeedback.text=status.text
        PhotoStore.io.execute {
            val result=runCatching { settings.importAsset(uri) }
            activity.runOnUiThread {
                val name=result.getOrNull()
                if(!opened) { name?.let{settings.deleteDraft(it)}; return@runOnUiThread }
                setBusy(false)
                if(name==null) {
                    val message="Import impossible : ${result.exceptionOrNull()?.message ?: "image illisible"}"
                    status.text=message; importFeedback.text=message; android.widget.Toast.makeText(activity,message,android.widget.Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                drafts.add(name)
                if(target) overlay=name else background=name
                importFeedback.text=if(target) "Cadre importé dans le brouillon. Enregistrez le modèle pour le conserver." else "Fond importé dans le brouillon. Enregistrez le modèle pour le conserver."
                assetsChanged(); updatePreview()
            }
        }
    }
    fun requestClose(action:()->Unit) {
        if(pendingPick!=null) return
        if(read()==initial && drafts.isEmpty()) { dismiss(); action(); return }
        AlertDialog.Builder(activity).setTitle("Quitter le modèle ?").setMessage("Les modifications non enregistrées seront perdues.")
            .setNegativeButton("Continuer l’édition",null).setPositiveButton("Abandonner") { _,_->dismiss(); action() }.show()
    }
    fun dismiss() {
        if(!opened) return
        opened=false; handler.removeCallbacks(refreshTask)
        preview.setImageDrawable(null)
        val keep=if(saved) setOfNotNull(background,overlay) else emptySet()
        // Serialize cleanup with preview and import tasks, never delete an asset being decoded.
        val remove=drafts.filter{it !in keep}; drafts.clear()
        PhotoStore.io.execute { remove.forEach { settings.deleteDraft(it) } }
        closed()
    }
}
