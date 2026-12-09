package fr.photobooth.diagnostic.admin

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shared visual language for the tablet console. No dependencies or guest theme changes. */
internal class AdminUi(private val context: Context) {
    val bg=0xff121820.toInt(); val surface=0xff1d2632.toInt(); val raised=0xff283442.toInt()
    val ink=0xfff1f5f9.toInt(); val muted=0xffabb9c8.toInt(); val accent=0xffb7e0cf.toInt()
    fun dp(n:Int)=(n*context.resources.displayMetrics.density+.5f).toInt()
    fun rounded(color:Int, radius:Int=12, stroke:Int?=null)=GradientDrawable().apply {
        setColor(color); cornerRadius=dp(radius).toFloat(); stroke?.let { setStroke(dp(1),it) }
    }
    fun label(value:String,size:Float=14f,color:Int=ink,bold:Boolean=false)=TextView(context).apply {
        text=value; textSize=size; setTextColor(color); if(bold) typeface=Typeface.DEFAULT_BOLD
    }
    fun column(pad:Int=0)=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(pad),dp(pad),dp(pad),dp(pad)) }
    fun row()=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    fun add(parent:LinearLayout,view:View,top:Int=8) { parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(top) }) }
    fun card(title:String,subtitle:String="")=column(16).apply {
        background=rounded(surface); addView(label(title,17f,ink,true)); if(subtitle.isNotBlank()) add(this,label(subtitle,13f,muted),4)
    }
    fun header(title:String,subtitle:String)=column().apply { addView(label(title,25f,ink,true)); add(this,label(subtitle,14f,muted),4) }
    fun button(title:String,primary:Boolean=false,action:()->Unit={})=Button(context).apply {
        text=title; isAllCaps=false; textSize=14f; minHeight=dp(48); minimumHeight=dp(48); setPadding(dp(12),dp(8),dp(12),dp(8))
        background=RippleDrawable(ColorStateList.valueOf(0x33ffffff),rounded(if(primary) accent else raised,10),null)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(0xff798594.toInt(),if(primary) bg else ink)))
        setOnClickListener { action() }
    }
    fun pair(parent:LinearLayout,vararg children:View) { children.forEachIndexed { i,v -> parent.addView(v,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0) leftMargin=dp(8)}) } }
    fun scroll(content:View)=ScrollView(context).apply { isFillViewport=true; clipToPadding=false; addView(content,ViewGroup.LayoutParams(-1,-2)) }
}
