package com.asterion.nexus

import com.asterion.nexus.NexusSceneObservationCache.Edges
import com.asterion.nexus.NexusSceneReview.Frame
import org.junit.Assert.*
import org.junit.Test

class NexusSceneObservationCacheTest {
    private val key="2".repeat(64)
    private val duration=40_000L
    private fun samples(start:Long)=List(5){i->
        Frame(start+NexusSceneReview.STEP*i,IntArray(16*9){p->0xff000000.toInt() or (i*0x10101+p)})
    }

    @Test fun recoverOnlyExactCadenceAndIntactSourceBinding(){
        val edges=Edges(samples(0L),samples(30000L))
        val bytes=checkNotNull(NexusSceneObservationCache.encode(key,duration,edges))
        val recovered=NexusSceneObservationCache.decode(key,duration,bytes)
        for((old,new) in listOf(edges.early to recovered.early,edges.late to recovered.late)){
            assertEquals(old.map{it.time},new.map{it.time})
            for(i in old.indices)assertArrayEquals(old[i].rgb,new[i].rgb)
        }
        assertTrue(runCatching{NexusSceneObservationCache.decode("3".repeat(64),duration,bytes)}.isFailure)
        assertTrue(runCatching{NexusSceneObservationCache.decode(key,duration-1L,bytes)}.isFailure)
        assertTrue(runCatching{NexusSceneObservationCache.decode(key,duration,bytes.copyOf(bytes.size-1))}.isFailure)
        bytes[bytes.size/2]=(bytes[bytes.size/2].toInt() xor 1).toByte()
        assertTrue(runCatching{NexusSceneObservationCache.decode(key,duration,bytes)}.isFailure)
        assertNull(NexusSceneObservationCache.encode(key,duration,edges.copy(early=edges.early.drop(1))))
        assertNull(NexusSceneObservationCache.encode(key,duration,edges.copy(late=samples(30_001L))))
    }
    @Test fun allowanceHonorsReserveAndOtherAppCacheUse(){
        val mib=1024L*1024L
        assertEquals(0L,NexusSceneObservationCache.allowance(256*mib,null,null,0))
        assertEquals(0L,NexusSceneObservationCache.allowance(2048*mib,40*mib,42*mib,2*mib))
        assertEquals(mib,NexusSceneObservationCache.allowance(2048*mib,40*mib,38*mib,2*mib))
        assertTrue(NexusSceneObservationCache.allowance(260*mib,null,null,0)<mib)
    }
}
