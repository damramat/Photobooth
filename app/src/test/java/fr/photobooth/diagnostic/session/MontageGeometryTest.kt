package fr.photobooth.diagnostic.session

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class MontageGeometryTest {
    @Test fun allLayoutsHavePrintRatio() {
        MontageLayout.values().forEach { layout ->
            assertEquals(2_160_000, layout.width*layout.height)
            assertEquals(3*minOf(layout.width,layout.height),2*maxOf(layout.width,layout.height))
        }
    }
    @Test fun cellsRemainInsidePaperForAllMarginAndGapValues() {
        MontageLayout.values().forEach { layout ->
            for(m in 0..120) for(g in 0..100) {
                val geo=MontageGeometry.of(MontageTemplate(layout=layout,margin=m,gap=g))
                assertEquals(3,geo.photos.size)
                (geo.photos+geo.text).forEach { r ->
                    assertTrue(r.width>0 && r.height>0)
                    assertTrue(r.left>=m-.01f && r.top>=m-.01f && r.right<=layout.width-m+.01f && r.bottom<=layout.height-m+.01f)
                }
            }
        }
    }
    @Test fun allCellsAreDisjointAtExtremes() {
        MontageLayout.values().forEach { layout ->
            for(m in listOf(0,36,120)) for(g in listOf(0,36,100)) {
                val geo=MontageGeometry.of(MontageTemplate(layout=layout,margin=m,gap=g))
                val cells=geo.photos+geo.text
                for(i in cells.indices) for(j in i+1 until cells.size) {
                    val a=cells[i]; val b=cells[j]
                    assertTrue(minOf(a.right,b.right)-maxOf(a.left,b.left)<.01f || minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)<.01f)
                }
            }
        }
    }
    @Test fun fitPreservesFullPhotoAndCenter() {
        val r=MontageRect(10f,20f,410f,320f)
        listOf(6000 to 4000,4000 to 6000,1000 to 1000).forEach { (w,h) ->
            val p=MontageGeometry.placement(r,w,h,false)
            assertTrue(p.width<=r.width+.01f && p.height<=r.height+.01f)
            assertTrue(abs(p.width/p.height-w.toFloat()/h)<.001f)
            assertTrue(abs(p.centerX-r.centerX)<.01f && abs(p.centerY-r.centerY)<.01f)
        }
    }
    @Test fun cropFillsCellWithoutStretching() {
        val r=MontageRect(10f,20f,410f,320f)
        listOf(6000 to 4000,4000 to 6000,1000 to 1000).forEach { (w,h) ->
            val p=MontageGeometry.placement(r,w,h,true)
            assertTrue(p.width>=r.width-.01f && p.height>=r.height-.01f)
            assertTrue(abs(p.width/p.height-w.toFloat()/h)<.001f)
            assertTrue(abs(p.centerX-r.centerX)<.01f && abs(p.centerY-r.centerY)<.01f)
        }
    }
    @Test fun validatesColorsAndRanges() {
        assertTrue(MontageTemplate.validColor("#aAbBcc"))
        assertFalse(MontageTemplate.validColor("#123")); assertFalse(MontageTemplate.validColor("transparent"))
        assertTrue(runCatching{MontageTemplate(margin=121)}.isFailure)
        assertTrue(runCatching{MontageTemplate(gap=-1)}.isFailure)
        assertTrue(runCatching{MontageTemplate(textSize=101)}.isFailure)
        assertTrue(runCatching{MontageTemplate(overlay="../outside.png")}.isFailure)
    }
    @Test fun oldDefaultKeepsThreeOriginalGridCells() {
        val geo=MontageGeometry.of(MontageTemplate())
        assertEquals(MontageRect(36f,36f,882f,582f),geo.photos[0])
        assertEquals(MontageRect(918f,36f,1764f,582f),geo.photos[1])
        assertEquals(MontageRect(36f,618f,882f,1164f),geo.photos[2])
    }
}
