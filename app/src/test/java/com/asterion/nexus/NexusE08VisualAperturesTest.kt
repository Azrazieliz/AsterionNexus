package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusE08VisualAperturesTest {
    @Test fun highResolutionDetailRetainsNativePixels(){
        val w=24577;val h=16385
        val rects=NexusE08VisualApertures.rectangles(w,h,"fedcba98".repeat(8))
        assertEquals(4,rects.size)
        val global=NexusE08VisualApertures.decode(w,h,rects[0])
        assertEquals(64,global.width)
        val detail=NexusE08VisualApertures.decode(w,h,rects.last())
        assertEquals(w,detail.width);assertEquals(h,detail.height)
        assertEquals(64,detail.right-detail.left);assertEquals(64,detail.bottom-detail.top)
        assertEquals(rects.last().x,detail.left);assertEquals(rects.last().y,detail.top)
        rects.forEach { val r=NexusE08VisualApertures.decode(w,h,it)
            assertTrue(r.right<=r.width&&r.bottom<=r.height&&r.left<r.right&&r.top<r.bottom) }
    }
    @Test fun completeOriginalCoverageUsesResumableBatchesAndPartialEdgeTiles(){
        val w=513;val h=257
        val coverage=NexusE08VisualApertures.Coverage(w,h,"fedcba98".repeat(8))
        val seen=IntArray(w*h)
        var first=0L;var batches=0
        while(first<coverage.count){
            val rows=coverage.batch(first)
            assertTrue(rows.isNotEmpty()&&rows.size<=4)
            for(rect in rows.filter{it.width<=64&&it.height<=64}){
                for(y in rect.y until rect.y+rect.height)for(x in rect.x until rect.x+rect.width)seen[y*w+x]++
            }
            first+=rows.size;batches++
        }
        assertTrue(batches>1)
        assertTrue(seen.all{it==1})
        assertEquals(NexusE08VisualApertures.Rect(512,256,1,1),coverage.at(coverage.count-1))
        val giant=NexusE08VisualApertures.Coverage(Int.MAX_VALUE,Int.MAX_VALUE,"0".repeat(64))
        assertTrue(giant.count>UInt.MAX_VALUE.toLong())
        assertEquals(NexusE08VisualApertures.Rect(2147483584,2147483584,63,63),giant.at(giant.count-1))
    }

    @Test fun verySmallOriginalIsNotInvented(){
        val rects=NexusE08VisualApertures.rectangles(1,1,"0".repeat(64))
        assertEquals(1,rects.size)
        assertEquals(NexusE08VisualApertures.Crop(1,1,0,0,1,1),NexusE08VisualApertures.decode(1,1,rects[0]))
    }
}
