package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusRasterSpatialReducerTest {
    private fun pixel(v:Int)=0xff000000.toInt() or (v shl 16) or (v shl 8) or v
    @Test fun fullReductionReconstructsPriorWithGenuineDetail(){
        val old=NexusRasterSpatialReducer.hash(2,2,{y,p->for(x in p.indices)p[x]=pixel(80+20*x+10*y)}){}
        val result=NexusRasterSpatialReducer.reduce(2,2,4,4,{y,p->for(x in p.indices)p[x]=pixel(80+20*(x/2)+10*(y/2)+(if(x%2==0)-5 else 5))}){}
        assertNotNull(result);assertEquals(old,result!!.digest);assertEquals(4L,result.detailBlocks)
    }
    @Test fun replicationAndNonopaqueSamplesCannotEstablishImprovement(){
        assertNull(NexusRasterSpatialReducer.reduce(2,2,4,4,{y,p->for(x in p.indices)p[x]=pixel(80+20*(x/2)+10*(y/2))}){})
        assertNull(NexusRasterSpatialReducer.reduce(2,2,4,4,{_,p->p.fill(0)}){})
        assertNull(NexusRasterSpatialReducer.scale(2,2,4,6));assertNull(NexusRasterSpatialReducer.scale(2,2,2,2))
    }
    @Test fun changedCoarseContentHasDifferentDigest(){
        val old=NexusRasterSpatialReducer.hash(2,1,{_,p->p.fill(pixel(80))}){}
        val result=NexusRasterSpatialReducer.reduce(2,1,4,2,{_,p->for(x in p.indices)p[x]=pixel(100+if(x%2==0)-4 else 4)}){}
        assertNotNull(result);assertNotEquals(old,result!!.digest)
    }
}
