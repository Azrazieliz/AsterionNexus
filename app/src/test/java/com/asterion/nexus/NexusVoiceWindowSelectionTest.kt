package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceWindowSelectionTest{
    @Test fun findsRealVariationAwayFromSilentCentreAndKeepsExactEvidence(){
        val observed=NexusVoiceWindowSelection.choose(258L,4096L,256,1,0){at->
            if(at in 1000L..1600L){if((at/8L)%2L==0L)0.3f else -0.3f}else 0f
        }
        assertTrue(observed.split in 1000L..1600L)
        assertEquals(observed.split,observed.witness.getLong("selectedSplit"))
        assertFalse(observed.witness.getBoolean("allSilence"))
        assertFalse(observed.witness.getBoolean("claimsPhoneme"))
    }
    @Test fun boundsEveryWindowToAnOrderedStratumAndDoesNotInventFromSilence(){
        var last=0L
        for(i in 0 until 16){
            val chosen=NexusVoiceWindowSelection.choose(258L,10000L,256,16,i){at->
                assertTrue(at in 0L until 10514L);0f
            }
            assertTrue(chosen.split>last)
            assertTrue(chosen.witness.getBoolean("allSilence"))
            last=chosen.split
        }
    }
}
