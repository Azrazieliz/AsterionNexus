package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceEpisodesTest {
    private fun rejects(action:()->Unit){assertTrue(runCatching{action()}.isFailure)}
    private fun item(kind:String=NexusDeviceEpisodes.KIND,account:String="device",id:Long=72L)=
        NexusRegistry.Item(id,"1".repeat(64),"Part 03.mp4","video/mp4",kind,account,400L)

    @Test fun reviewCoversWholeSelectionAndDoesNotAssumeLocalCandidatesAreFree(){
        val sizes=listOf(7L shl 30,6L shl 30,5L shl 30)
        val reviewed=NexusDeviceEpisodes.cost(sizes,setOf(1),12L shl 30)
        assertEquals(18L shl 30,reviewed.total)
        assertEquals(12L shl 30,reviewed.needed)
        assertTrue(reviewed.fits)
        assertFalse(NexusDeviceEpisodes.cost(sizes,setOf(1),(12L shl 30)-1).fits)
        assertFalse(NexusDeviceEpisodes.cost(sizes,emptySet(),12L shl 30).fits)
    }

    @Test fun noEmptyPrefixUnknownLengthsOverflowsOrOversizedBatches(){
        for(rows in listOf(listOf(1L),listOf(1L,-1L),listOf(0L,2L),listOf(Long.MAX_VALUE,1L),List(101){1L}))
            rejects{NexusDeviceEpisodes.cost(rows,emptySet(),Long.MAX_VALUE)}
        assertTrue(NexusDeviceEpisodes.cost(List(100){8L shl 30},emptySet(),Long.MAX_VALUE).fits)
    }

    @Test fun aRemoteAliasOrATemporaryCopyCannotReplaceMissingLocalEpisodes(){
        NexusDeviceEpisodes.requireLocal(item(),true,false)
        rejects{NexusDeviceEpisodes.requireLocal(item(),false,false)}
        rejects{NexusDeviceEpisodes.requireLocal(item(),true,true)}
        rejects{NexusDeviceEpisodes.requireLocal(item("cloud-verified"),true,false)}
        rejects{NexusDeviceEpisodes.requireLocal(item(account="another"),true,false)}
        rejects{NexusDeviceEpisodes.requireLocal(item(id=0),true,false)}
    }
}
