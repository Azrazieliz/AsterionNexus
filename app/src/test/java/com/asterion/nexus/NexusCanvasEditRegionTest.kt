package com.asterion.nexus

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NexusCanvasEditRegionTest{
    private fun path()=File.createTempFile("nexus-signed-mask-", ".bin").canonicalFile
    private fun digest(raw:ByteArray)=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))

    @Test fun disconnectedIslandsAndHolesKeepExactGlobalCoordinates(){
        val w=16;val h=12
        val bytes=ByteArray(w*h)
        for((x,y) in listOf(0 to 0,7 to 5,8 to 5,2 to 10,15 to 11))bytes[y*w+x]=(-1).toByte()
        val f=path()
        try{
            f.writeBytes(bytes)
            NexusCanvasEditRegion.Mask.open(f,w,h,digest(bytes)){}.use{mask->
                assertEquals(5L,mask.editablePixels)
                assertFalse(mask.intersects(9,4,4,4){})
                assertTrue(mask.intersects(7,4,2,4){})
                assertEquals(listOf(0,0,-1,-1,0,0),mask.window(7,4,2,3){}.map{it.toInt()})
                assertArrayEquals(bytes,mask.projected(w,h){})
                assertTrue(mask.projected(8,6){}.contains((-1).toByte()))
                assertEquals(digest(bytes),mask.witness().getString("sha256"))
                val rectangle=NexusCanvasEditRegion.Rectangle(w,h,NexusCanvasCrop(6,5,10,7))
                assertEquals(listOf(0,0,-1,-1,-1,-1,0,0),rectangle.window(8,4,2,4){}.map{it.toInt()})
            }
        }finally{f.delete()}
    }

    @Test fun partialGrayscaleSubstitutedAndDegenerateMasksAreNotAccepted(){
        val f=path()
        try{
            val valid=byteArrayOf(0,-1,0,-1)
            f.writeBytes(valid)
            NexusCanvasEditRegion.Mask.open(f,2,2,digest(valid)){}.use{mask->
                f.writeBytes(byteArrayOf(-1,0,0,-1))
                assertThrows(IllegalArgumentException::class.java){mask.recheck{}}
            }
            f.writeBytes(byteArrayOf(0,1,0,-1))
            assertThrows(IllegalStateException::class.java){NexusCanvasEditRegion.Mask.open(f,2,2,digest(f.readBytes())){}}
            f.writeBytes(byteArrayOf(0,0,0))
            assertThrows(IllegalArgumentException::class.java){NexusCanvasEditRegion.Mask.open(f,2,2,digest(f.readBytes())){}}
            for(degenerate in listOf(ByteArray(4),ByteArray(4){(-1).toByte()})){
                f.writeBytes(degenerate)
                assertThrows(IllegalArgumentException::class.java){NexusCanvasEditRegion.Mask.open(f,2,2,digest(degenerate)){}}
            }
        }finally{f.delete()}
    }
}
