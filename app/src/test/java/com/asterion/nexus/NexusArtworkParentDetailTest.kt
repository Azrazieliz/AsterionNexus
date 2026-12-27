package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class NexusArtworkParentDetailTest{
    @Test fun exactOddOriginalUsesExpandedAlignedGeometryWithoutDownscaling(){
        val g=checkNotNull(NexusArtworkParentDetail.fullGeometry(1031,777,512,512,32,32,16))
        assertEquals(1040,g.frameW);assertEquals(784,g.frameH)
        assertTrue(g.expanded)
        assertTrue(g.tiles.size>4)
        assertTrue(g.tiles.all{it.x*g.px%16==0&&it.y*g.py%16==0})
    }

    @Test fun actualParentWindowsAreNotStretchedAndOutsideHasZeroCoverage(){
        val f=File.createTempFile("parent-detail-test",".rgba")
        try{val raw=ByteArray(3*3*4){i->(i+1).toByte()};f.writeBytes(raw)
            RandomAccessFile(f,"r").use{r->
                val tile=NexusArtworkParentDetail.tile(r,3,3,2,1,2,3){}
                assertArrayEquals(raw.copyOfRange((1*3+2)*4,(1*3+3)*4),tile.copyOfRange(0,4))
                assertArrayEquals(ByteArray(4),tile.copyOfRange(4,8))
                assertArrayEquals(ByteArray(8),tile.copyOfRange(16,24))
            }
        }finally{f.delete()}
    }

    @Test fun sameGlobalPixelIsWrittenOnceAndConflictingOverlapIsNotHidden(){
        val f=File.createTempFile("parent-detail-output",".rgba")
        try{RandomAccessFile(f,"rw").use{out->
            out.setLength(3*3*4L)
            fun tile(x:Int,y:Int)=ByteArray(2*2*4){i->val px=i/4%2+x;val py=i/4/2+y;(py*12+px*4+i%4).toByte()}
            assertEquals(0L,NexusArtworkParentDetail.writeTile(out,3,3,0,0,2,2,0,0,tile(0,0)){})
            assertEquals(2L,NexusArtworkParentDetail.writeTile(out,3,3,1,0,2,2,0,2,tile(1,0)){})
            assertEquals(2L,NexusArtworkParentDetail.writeTile(out,3,3,0,1,2,2,2,0,tile(0,1)){})
            assertEquals(3L,NexusArtworkParentDetail.writeTile(out,3,3,1,1,2,2,2,2,tile(1,1)){})
            out.seek(0);assertArrayEquals(ByteArray(36){it.toByte()},ByteArray(36).also(out::readFully))
            val mismatch=tile(1,1);mismatch[0]=99
            assertTrue(runCatching{NexusArtworkParentDetail.writeTile(out,3,3,1,1,2,2,2,2,mismatch){}}.isFailure)
        }}finally{f.delete()}
    }
}
