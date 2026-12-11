package fr.photobooth.diagnostic.guest

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal object GuestQr {
    fun bitmap(url:String):Bitmap {
        val size=768
        val matrix=QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,size,size,mapOf(
            EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        val pixels=IntArray(size*size) { i -> if(matrix[i%size,i/size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888)
    }
}
