package fr.photobooth.diagnostic.guest

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import android.view.View.MeasureSpec
import kotlin.math.min

/** Physical print styling, scaled to the actual photo aspect ratio. */
internal class ReviewPhotoView(context: Context) : ImageView(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    init {
        scaleType = ScaleType.FIT_CENTER
        setPadding(dp(13), dp(13), dp(13), dp(29))
        background = GradientDrawable().apply { setColor(Color.rgb(250,248,241)); cornerRadius = dp(2).toFloat() }
        elevation = dp(12).toFloat()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val maxH = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
        val horizontal = paddingLeft + paddingRight
        val vertical = paddingTop + paddingBottom
        val d = drawable
        val ratio = if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) d.intrinsicWidth.toFloat() / d.intrinsicHeight else 1.5f
        val w = min((maxW-horizontal).coerceAtLeast(1).toFloat(), (maxH-vertical).coerceAtLeast(1) * ratio)
        setMeasuredDimension((w.toInt()+horizontal).coerceAtMost(maxW), ((w/ratio).toInt()+vertical).coerceAtMost(maxH))
    }
}
