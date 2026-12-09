package fr.photobooth.diagnostic.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.util.concurrent.Executors

/** App-private originals, no permissions required. Gallery reads small previews only. */
internal class PhotoStore(context: Context) {
    private val directory = File(context.applicationContext.filesDir, "photos")
    companion object {
        // Independent of a Canon session: a confirmed transfer can finish saving after disconnect.
        val io = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "Photobooth-files") }
    }
    data class Saved(val file: File, val sha: String, val width: Int, val height: Int, val preview: Bitmap?)
    fun files(): List<File> = directory.listFiles { file -> file.isFile && file.name.endsWith(".jpg", true) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun save(name: String, bytes: ByteArray, expectedSize: Long?): Saved {
        JpegFiles.check(bytes, expectedSize)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == "image/jpeg") { "JPEG non reconnu par Android" }
        val saved = JpegFiles.save(directory, name, bytes, expectedSize)
        val preview = try { preview(saved.file) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
        return Saved(saved.file, saved.sha, bounds.outWidth, bounds.outHeight, preview)
    }
    fun preview(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val orientation = try { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (_: Exception) { 1 }
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
