package fr.photobooth.diagnostic.guest

import android.content.Context
import fr.photobooth.diagnostic.event.EventProfile
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import android.widget.ImageView
import fr.photobooth.diagnostic.R
import java.io.File

/** Local normalized copies; no dependency on the document provider after import. */
internal class BackdropStore(private val context: Context, private val eventId: String = EventProfile.INITIAL) {
    private fun file(page: BackdropPage) = File(context.filesDir, EventProfile.key("guest_background_${page.name}",eventId)+".jpg")
    fun load(page: BackdropPage): Bitmap? = AtomicFile(file(page)).let { atomic ->
        runCatching { atomic.openRead().use { BitmapFactory.decodeStream(it) } }.getOrNull()
    }
    fun importImage(page: BackdropPage, uri: Uri) {
        val resolver = context.contentResolver
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val w = info.size.width; val h = info.size.height
                require(w > 0 && h > 0)
                val scale = minOf(1.0, 1920.0 / maxOf(w,h))
                decoder.setTargetSize((w*scale).toInt().coerceAtLeast(1), (h*scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) } ?: Unit
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Image illisible" }
            var sample = 1
            while (maxOf(bounds.outWidth,bounds.outHeight) / sample > 1920) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) } ?: error("Image illisible")
        }
        try {
            val atomic = AtomicFile(file(page)); val stream = atomic.startWrite()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)) { "Compression impossible" }
                atomic.finishWrite(stream)
            } catch (e: Throwable) { atomic.failWrite(stream); throw e }
        } finally { bitmap.recycle() }
    }
    companion object {
        fun apply(view: ImageView, style: BackdropStyle, bitmap: Bitmap?, page: BackdropPage) {
            view.setImageDrawable(null); view.background = ColorDrawable(Color.rgb(27,29,32))
            view.clearColorFilter(); view.scaleType = ImageView.ScaleType.CENTER_CROP
            when (style) {
                BackdropStyle.DARK -> Unit
                BackdropStyle.WOOD -> view.setImageResource(R.drawable.guest_wood)
                BackdropStyle.FOREST -> view.background = gradient(0xff405d50.toInt(),0xff172822.toInt())
                BackdropStyle.SAND -> view.background = gradient(0xff89725a.toInt(),0xff544638.toInt())
                BackdropStyle.NIGHT -> view.background = gradient(0xff384b72.toInt(),0xff151e36.toInt())
                BackdropStyle.CUSTOM -> if (bitmap != null) view.setImageBitmap(bitmap)
            }
            // Shade only the background, not the photo, title or controls.
            if (style == BackdropStyle.WOOD || style == BackdropStyle.CUSTOM) {
                view.setColorFilter(Color.argb(if (page == BackdropPage.HOME) 90 else 32,0,0,0), android.graphics.PorterDuff.Mode.SRC_OVER)
            }
        }
        private fun gradient(a: Int,b: Int) = GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(a,b))
    }
}
