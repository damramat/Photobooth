package fr.photobooth.diagnostic.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import fr.photobooth.diagnostic.guest.GuestMode
import java.io.File
import java.util.UUID

/** One independently editable planche per guest mode. Existing JPEGs are never regenerated. */
internal class MontageSettings(context: Context) {
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("montage_templates",Context.MODE_PRIVATE)
    private val assets=File(app.filesDir,"montage_assets")
    fun load(mode: GuestMode, title: String, subtitle: String): MontageTemplate {
        val k=mode.name+"_"
        return runCatching { MontageTemplate(
            layout=MontageLayout.valueOf(prefs.getString(k+"layout","GRID")!!),
            title=prefs.getString(k+"title",title.take(100))!!, subtitle=prefs.getString(k+"subtitle",subtitle.take(160))!!,
            paper=prefs.getString(k+"paper","#F8F3EA")!!, ink=prefs.getString(k+"ink","#424841")!!,
            font=MontageFont.valueOf(prefs.getString(k+"font","SERIF")!!),
            margin=prefs.getInt(k+"margin",36),gap=prefs.getInt(k+"gap",36),crop=prefs.getBoolean(k+"crop",false),
            background=prefs.getString(k+"background",null),overlay=prefs.getString(k+"overlay",null),textSize=prefs.getInt(k+"size",58)
        ) }.getOrElse { MontageTemplate(title=title.take(100),subtitle=subtitle.take(160)) }
    }
    fun save(mode: GuestMode,t: MontageTemplate): Boolean {
        val k=mode.name+"_"
        return prefs.edit().putString(k+"layout",t.layout.name).putString(k+"title",t.title).putString(k+"subtitle",t.subtitle)
            .putString(k+"paper",t.paper).putString(k+"ink",t.ink).putString(k+"font",t.font.name)
            .putInt(k+"margin",t.margin).putInt(k+"gap",t.gap).putInt(k+"size",t.textSize).putBoolean(k+"crop",t.crop)
            .putString(k+"background",t.background).putString(k+"overlay",t.overlay).commit()
    }
    fun bitmap(name: String?): Bitmap? = name?.let { BitmapFactory.decodeFile(File(assets,it).path) ?: error("Image de planche inaccessible : $it") }
    fun deleteDraft(name: String) { File(assets,name).delete() }
    fun importAsset(uri: Uri): String {
        val resolver=app.contentResolver
        val bitmap=if(Build.VERSION.SDK_INT>=28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)) { decoder,info,_ ->
                val w=info.size.width; val h=info.size.height
                require(w>0 && h>0)
                val s=minOf(1.0,1800.0/maxOf(w,h))
                decoder.setTargetSize((w*s).toInt().coerceAtLeast(1),(h*s).toInt().coerceAtLeast(1))
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
            require(bounds.outWidth>0 && bounds.outHeight>0) { "Image illisible" }
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1800) sample*=2
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize=sample }) } ?: error("Image illisible")
        }
        try {
            check(assets.isDirectory || assets.mkdirs())
            val name="${UUID.randomUUID()}.png"
            val atomic=AtomicFile(File(assets,name)); val out=atomic.startWrite()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out)) { "Enregistrement de l’image impossible" }
                atomic.finishWrite(out)
            } catch(e: Throwable) { atomic.failWrite(out); throw e }
            return name
        } finally { bitmap.recycle() }
    }
}
