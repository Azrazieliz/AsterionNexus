package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingImpactTest {
    private fun observed(label:String)=NexusWritingImpact.Prediction(label,"a".repeat(64),listOf(1.0,0.0,0.0))
    @Test fun changesOnlyObservedContradictionAndDoesNotInventPrivateFacts(){
        assertEquals(NexusWritingImpact.Decision.REVISE,NexusWritingImpact.decide(observed("entailed"),observed("contradicted")))
        assertEquals(NexusWritingImpact.Decision.PRESERVE,NexusWritingImpact.decide(observed("entailed"),observed("entailed")))
        assertEquals(NexusWritingImpact.Decision.UNRESOLVED,NexusWritingImpact.decide(observed("unknown"),observed("contradicted")))
        assertEquals(NexusWritingImpact.Decision.UNRESOLVED,NexusWritingImpact.decide(observed("entailed"),null))
        assertFalse(NexusWritingImpact.evidence(observed("entailed"),observed("contradicted")).getBoolean("independentlyVerified"))
    }
}
