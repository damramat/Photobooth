package fr.photobooth.diagnostic.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AtomicFile
import java.io.File

/** Preview and output use exactly the same geometry and drawing code. */
internal class MontageStore(context: Context) {
    private val dir=File(context.applicationContext.filesDir,"montages")
    private val settings=MontageSettings(context)
    fun files(): List<File> = dir.listFiles { file -> file.isFile && file.name.endsWith(".jpg",true) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun save(id: String, images: List<Bitmap>, template: MontageTemplate): Bitmap {
        require(id.matches(Regex("[0-9a-f-]{36}")) && images.size==3)
        val result=render(template,images,false)
        try {
            check(dir.isDirectory || dir.mkdirs()) { "Dossier montages inaccessible" }
            val atomic=AtomicFile(File(dir,"$id.jpg")); val stream=atomic.startWrite()
            try {
                check(result.compress(Bitmap.CompressFormat.JPEG,95,stream)) { "Compression de la planche impossible" }
                atomic.finishWrite(stream)
            } catch(e: Throwable) { atomic.failWrite(stream); throw e }
            return result
        } catch(e: Throwable) { result.recycle(); throw e }
    }
    fun render(t: MontageTemplate, images: List<Bitmap> = emptyList(), small: Boolean = true): Bitmap {
        require(images.isEmpty() || images.size==3)
        val factor=if(small) 2 else 1
        val result=Bitmap.createBitmap(t.layout.width/factor,t.layout.height/factor,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(result); canvas.scale(1f/factor,1f/factor)
            val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val full=MontageRect(0f,0f,t.layout.width.toFloat(),t.layout.height.toFloat())
            canvas.drawColor(Color.parseColor(t.paper))
            settings.bitmap(t.background)?.let { image -> try { drawImage(canvas,p,image,full,true) } finally { image.recycle() } }
            val geometry=MontageGeometry.of(t)
            geometry.photos.forEachIndexed { index,cell ->
                if(images.isNotEmpty()) drawImage(canvas,p,images[index],cell,t.crop)
                else {
                    p.color=listOf(0xff889eaa.toInt(),0xffb7a08a.toInt(),0xff849884.toInt())[index]
                    val sample=MontageGeometry.placement(cell,1500,1000,t.crop)
                    val saved=canvas.save(); canvas.clipRect(cell.rect()); canvas.drawRect(sample.rect(),p)
                    p.color=Color.WHITE; p.textAlign=Paint.Align.CENTER; p.typeface=Typeface.DEFAULT_BOLD
                    p.textSize=minOf(54f,minOf(cell.height,sample.height)/4,minOf(cell.width,sample.width)/5)
                    canvas.drawText("PHOTO ${index+1}",cell.centerX,cell.centerY-(p.ascent()+p.descent())/2,p)
                    canvas.restoreToCount(saved)
                }
            }
            val cell=geometry.text
            p.color=Color.parseColor(t.ink); p.textAlign=Paint.Align.CENTER; p.typeface=Typeface.create(t.font.family,Typeface.NORMAL)
            val both=t.title.isNotBlank() && t.subtitle.isNotBlank()
            if(t.title.isNotBlank()) drawFitted(canvas,p,t.title,cell,if(both) cell.centerY-cell.height*.13f else cell.centerY,t.textSize.toFloat())
            if(t.subtitle.isNotBlank()) { p.typeface=Typeface.create("sans-serif",Typeface.NORMAL); drawFitted(canvas,p,t.subtitle,cell,if(both) cell.centerY+cell.height*.15f else cell.centerY,t.textSize*.55f) }
            settings.bitmap(t.overlay)?.let { image -> try {
                // Full-canvas artwork, alpha preserved; match the chosen orientation for exact alignment.
                canvas.drawBitmap(image,null,full.rect(),p)
            } finally { image.recycle() } }
            return result
        } catch(e: Throwable) { result.recycle(); throw e }
    }
    private fun MontageRect.rect()=RectF(left,top,right,bottom)
    private fun drawImage(canvas: Canvas,p: Paint,image: Bitmap,cell: MontageRect,crop: Boolean) {
        val dst=MontageGeometry.placement(cell,image.width,image.height,crop)
        val saved=canvas.save(); canvas.clipRect(cell.rect()); canvas.drawBitmap(image,null,dst.rect(),p); canvas.restoreToCount(saved)
    }
    private fun drawFitted(canvas: Canvas,p: Paint,text: String,cell: MontageRect,centerY: Float,size: Float) {
        val line=text.replace(Regex("\\s+")," ").trim(); val maxWidth=(cell.width-20).coerceAtLeast(1f)
        p.textSize=minOf(size,cell.height*.24f)
        val width=p.measureText(line)
        if(width>maxWidth) p.textSize=(p.textSize*maxWidth/width).coerceAtLeast(12f)
        val display=if(p.measureText(line)<=maxWidth) line else line.take(p.breakText(line,true,(maxWidth-p.measureText("…")).coerceAtLeast(0f),null))+"…"
        val saved=canvas.save(); canvas.clipRect(cell.rect()); canvas.drawText(display,cell.centerX,centerY-(p.ascent()+p.descent())/2,p); canvas.restoreToCount(saved)
    }
}
