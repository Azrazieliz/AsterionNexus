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
}
