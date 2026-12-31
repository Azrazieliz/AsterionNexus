package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationDetailTest {
    private fun layout(w:Int,h:Int)=NexusAnimationDetail.layout(JSONObject("""{"width":4,"height":4,"frames":4,"temporalDetail":{"schema":"asterion.e04-shared-heun/1","latentShape":[1,2,2,2,2]}}"""),w,h)
    @Test fun nonSquareExtendedLatticeHasRealCoverage(){
        val l=layout(22,14);val g=l.grid;assertEquals(11,g.w);assertEquals(7,g.h)
        val field=NexusArtworkLattice.field(g,FloatArray(g.count),.5f,{}){_,_,_->FloatArray(g.nativeCount){3f}}
        assertTrue(field.all{kotlin.math.abs(it-3f)<1e-5})
    }
    @Test fun sourceClockPadsOnlyTheUnusedNativeTail(){
        val l=layout(8,8);val bytes=ByteArray(l.sourceStride*2){if(it<l.sourceStride)40 else 90}
        val tile=NexusAnimationDetail.coarseTile(l,bytes,2,l.grid.tiles.first(),{})
        assertTrue(tile.copyOfRange(0,l.sourceStride).all{it.toInt()==40})
        assertTrue(tile.copyOfRange(l.sourceStride,tile.size).all{it.toInt()==90})
    }
    @Test fun detailCannotReplaceAUniformCoarseSceneWithAnotherColor(){
        val l=layout(8,8);val coarse=ByteArray(l.sourceStride){if(it%4==3)255.toByte()else 60}
        val detail=ByteArray(l.stride){if(it%4==3)180.toByte()else 100}
        val output=NexusAnimationDetail.preserveTrajectory(l,detail,coarse,0,{})
        assertTrue(output.indices.all{i->(output[i].toInt() and 255)==if(i%4==3)255 else 60})
    }
    @Test fun temporalSeamUsesReciprocalObservedCoarseShiftAndAbstainsOnFlatAmbiguity(){
        val w=16;val h=16
        val old=ByteArray(w*h*4){i->val x=(i/4)%w;val y=i/4/w
            when(i%4){0->x*11;1->y*13;2->(x*5+y*7);else->255}.toByte()}
        val current=ByteArray(old.size)
        for(y in 0 until h)for(x in 0 until w){
            val prior=(y*w+(x-1).coerceAtLeast(0))*4
            old.copyInto(current,(y*w+x)*4,prior,prior+4)
        }
        val seam=NexusAnimationDetail.Boundary()
        val forward=checkNotNull(seam.match(current,old,w,h,7,8))
        assertEquals(6,forward.x);assertEquals(8,forward.y);assertEquals(0,forward.loss)
        val reverse=checkNotNull(seam.match(old,current,w,h,forward.x,forward.y))
        assertEquals(7,reverse.x);assertEquals(8,reverse.y)
        val flat=ByteArray(w*h*4){if(it%4==3)255.toByte()else 60}
        assertNull(seam.match(flat,flat,w,h,7,8))
    }
}
