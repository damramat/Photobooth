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

/** First fixed 3:2 template. Only the derived JPEG is compressed; originals are untouched. */
internal class MontageStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "montages")
    fun files(): List<File> = dir.listFiles { file -> file.isFile && file.name.endsWith(".jpg",true) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun save(id: String, images: List<Bitmap>, title: String, subtitle: String): Bitmap {
        require(id.matches(Regex("[0-9a-f-]{36}")) && images.size == 3)
        val result = Bitmap.createBitmap(1800, 1200, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            canvas.drawColor(Color.rgb(248, 243, 234))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val cells = listOf(RectF(36f,36f,882f,588f), RectF(918f,36f,1764f,588f), RectF(36f,612f,882f,1164f))
            images.zip(cells).forEach { (image, cell) ->
                // Fit, never crop a guest out of the picture. Bars use the paper background.
                val scale = minOf(cell.width()/image.width, cell.height()/image.height)
                val w = image.width*scale; val h = image.height*scale
                val dst = RectF(cell.centerX()-w/2,cell.centerY()-h/2,cell.centerX()+w/2,cell.centerY()+h/2)
                canvas.drawBitmap(image, null, dst, paint)
            }
            paint.color = Color.rgb(66,72,65); paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create("serif",Typeface.NORMAL)
            drawFitted(canvas,paint,title,1341f,855f,770f,58f)
            if (subtitle.isNotBlank()) {
                paint.typeface = Typeface.create("sans-serif",Typeface.NORMAL)
                drawFitted(canvas,paint,subtitle,1341f,925f,770f,32f)
            }
            check(dir.isDirectory || dir.mkdirs()) { "Dossier montages inaccessible" }
            val atomic = AtomicFile(File(dir,"$id.jpg"))
            val stream = atomic.startWrite()
            try {
                check(result.compress(Bitmap.CompressFormat.JPEG, 95, stream)) { "Compression de la planche impossible" }
                atomic.finishWrite(stream)
            } catch (e: Throwable) { atomic.failWrite(stream); throw e }
            return result
        } catch (e: Throwable) { result.recycle(); throw e }
    }
    private fun drawFitted(canvas: Canvas, paint: Paint, text: String, x: Float, y: Float, maxWidth: Float, maxSize: Float) {
        val line = text.replace(Regex("\\s+"), " ").trim()
        paint.textSize = maxSize
        val width = paint.measureText(line)
        if (width > maxWidth) paint.textSize = (maxSize * maxWidth / width).coerceAtLeast(20f)
        val display = if (paint.measureText(line) <= maxWidth) line else {
            val n = paint.breakText(line, true, maxWidth - paint.measureText("…"), null)
            line.take(n) + "…"
        }
        canvas.drawText(display,x,y,paint)
    }
}
