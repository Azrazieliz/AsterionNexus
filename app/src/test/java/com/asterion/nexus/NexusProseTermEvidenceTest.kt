package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusProseTermEvidenceTest {
    @Test fun onlyDirectOrExplicitWordingCanEstablishIndependentSupport(){
        val origin=NexusProseTermEvidence::directOrigin
        assertEquals("native-direct",origin("standalone",0,false,false))
        assertEquals("context-dependent",origin("standalone",1,false,false))
        assertEquals("context-dependent",origin("preceding-and-following-history-generated",0,false,false))
        assertEquals("context-dependent",origin(null,0,false,false))
        assertEquals("owner-wording",origin(null,1,true,true))
        assertEquals("approved-exact-term",origin(null,0,false,true))
    }
}
