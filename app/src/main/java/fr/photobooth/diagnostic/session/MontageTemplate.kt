package fr.photobooth.diagnostic.session

/** Geometry uses output pixels; independent of Android and of the guest screen. */
internal enum class MontageLayout(val label: String, val width: Int, val height: Int) {
    GRID("Paysage · grille 2 × 2",1800,1200),
    HERO("Paysage · grande photo + 2 petites",1800,1200),
    STRIP("Portrait · trois photos superposées",1200,1800),
    PORTRAIT_GRID("Portrait · grande photo + 2 petites",1200,1800)
}
internal enum class MontageFont(val label: String, val family: String) {
    SERIF("Élégante", "serif"), SANS("Moderne", "sans-serif"), SCRIPT("Manuscrite", "cursive"), BOLD("Épaisse", "sans-serif-medium")
}
internal data class MontageTemplate(
    val layout: MontageLayout = MontageLayout.GRID,
    val title: String = "", val subtitle: String = "",
    val paper: String = "#F8F3EA", val ink: String = "#424841",
    val font: MontageFont = MontageFont.SERIF,
    val margin: Int = 36, val gap: Int = 36,
    val crop: Boolean = false, val background: String? = null, val overlay: String? = null,
    val textSize: Int = 58
) {
    init {
        require(title.length <= 100 && subtitle.length <= 160)
        require(validColor(paper) && validColor(ink))
        require(margin in 0..120 && gap in 0..100 && textSize in 24..100)
        require(listOfNotNull(background, overlay).all { it.matches(Regex("[0-9a-f-]{36}\\.png")) })
    }
    companion object { fun validColor(value: String) = value.matches(Regex("#[0-9A-Fa-f]{6}")) }
}
internal data class MontageRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right-left
    val height get() = bottom-top
    val centerX get() = (left+right)/2
    val centerY get() = (top+bottom)/2
}
internal data class MontageGeometry(val photos: List<MontageRect>, val text: MontageRect) {
    companion object {
        fun of(t: MontageTemplate): MontageGeometry {
            val m=t.margin.toFloat(); val g=t.gap.toFloat(); val r=t.layout.width-m; val b=t.layout.height-m
            fun rect(x: Float,y: Float,rr: Float,bb: Float)=MontageRect(x,y,rr,bb)
            val x=(m+r)/2; val y=(m+b)/2
            return when(t.layout) {
                MontageLayout.GRID -> MontageGeometry(listOf(rect(m,m,x-g/2,y-g/2),rect(x+g/2,m,r,y-g/2),rect(m,y+g/2,x-g/2,b)),rect(x+g/2,y+g/2,r,b))
                MontageLayout.HERO -> {
                    val split=m+(r-m)*.60f; val base=b-190f; val mid=(m+base)/2
                    MontageGeometry(listOf(rect(m,m,split-g/2,base),rect(split+g/2,m,r,mid-g/2),rect(split+g/2,mid+g/2,r,base)),rect(m,base+g/2,r,b))
                }
                MontageLayout.STRIP -> {
                    val base=b-240f; val h=(base-m-2*g)/3
                    MontageGeometry((0..2).map { i -> rect(m,m+i*(h+g),r,m+i*(h+g)+h) },rect(m,base+g/2,r,b))
                }
                MontageLayout.PORTRAIT_GRID -> {
                    val base=b-240f; val mid=m+(base-m)*.64f
                    MontageGeometry(listOf(rect(m,m,r,mid-g/2),rect(m,mid+g/2,x-g/2,base),rect(x+g/2,mid+g/2,r,base)),rect(m,base+g/2,r,b))
                }
            }
        }
        fun placement(cell: MontageRect, width: Int, height: Int, crop: Boolean): MontageRect {
            require(width > 0 && height > 0)
            val scale=if(crop) maxOf(cell.width/width,cell.height/height) else minOf(cell.width/width,cell.height/height)
            val w=width*scale; val h=height*scale
            return MontageRect(cell.centerX-w/2,cell.centerY-h/2,cell.centerX+w/2,cell.centerY+h/2)
        }
    }
}
