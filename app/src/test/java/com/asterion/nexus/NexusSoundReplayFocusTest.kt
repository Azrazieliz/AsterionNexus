package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSoundReplayFocusTest {
    private fun observations(vararg priority:Double)=priority.mapIndexed{i,p->NexusSoundReplayFocus.Evidence(i,p,3,7,"a".repeat(64))}
    @Test fun distinctPairedWeaknessChoosesCoupledRoleNotCodec(){
        val form=observations(2.0,2.1,1.0,0.5,0.5,0.9)
        assertEquals("structure-form",NexusSoundReplayFocus.choose(form))
        assertEquals(listOf("stage-0","stage-1"),NexusSoundReplayFocus.stages("structure-form"))
        assertEquals(20L,NexusSoundReplayFocus.steps(8,"structure-form"))
        val marker=NexusSoundReplayFocus.marker("structure-form",form)
        assertTrue(NexusCorpusProtocol.sha.matches(marker.getString("evidenceDigest")))
        assertEquals("acoustic-render",NexusSoundReplayFocus.choose(observations(0.7,0.5,1.0,2.0,3.0,1.5)))
        assertEquals(27L,NexusSoundReplayFocus.steps(8,"acoustic-render"))
    }
    @Test fun missingPairedEvidenceTiedAndCodecWeaknessKeepFullTraining(){
        assertNull(NexusSoundReplayFocus.choose(observations(1.0,1.0,3.0,1.0,1.0,1.0)))
        assertNull(NexusSoundReplayFocus.choose(observations(1.0,1.0,1.0,1.0,1.0,1.0)))
        assertNull(NexusSoundReplayFocus.choose(observations(5.0,5.0,1.0,0.5,0.5,0.5).map{if(it.stage==2)it.copy(paired=0)else it}))
    }
}
