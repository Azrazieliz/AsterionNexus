package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVisualSourceUseTest {
    private data class Bound(val providerId:Long,val clock:Long,val checksum:String)
    private val saved=Bound(9_007_199_254_740_999L,123000,"a".repeat(32))

    @Test fun exactSavedReferenceDoesNotConsultTheProviderEvenIfItIsOffline(){
        val selected=NexusVisualSourceUse.Reference.cloudRevision(saved){error("no provider request for saved comparison")}
        assertSame(saved,selected)
        assertThrows(NexusVisualSourceUse.ReferenceUnavailable::class.java){
            NexusVisualSourceUse.Reference.cloudRevision<Bound>(null){error("must not fill a missing reference from live data")}
        }
    }

    @Test fun openingStillVerifiesProviderAccessEvenWithARetainedRevision(){
        var calls=0
        val offline=java.io.IOException("offline or access revoked")
        assertSame(offline,assertThrows(java.io.IOException::class.java){
            NexusVisualSourceUse.Open.cloudRevision(saved){calls++;throw offline}
        })
        assertEquals(1,calls)
        assertSame(saved,NexusVisualSourceUse.Preview.cloudRevision(saved){error("preview already bound")})
        assertSame(saved,NexusVisualSourceUse.Preview.cloudRevision(null){calls++;saved})
        assertEquals(2,calls)
    }

    @Test fun localOriginalIsHashedOnOpenButNotToChooseASavedReference(){
        var reads=0
        NexusVisualSourceUse.Reference.verifyLocalOriginal{reads++}
        NexusVisualSourceUse.Preview.verifyLocalOriginal{reads++}
        assertEquals(0,reads)
        NexusVisualSourceUse.Open.verifyLocalOriginal{reads++}
        assertEquals(1,reads)
    }
}
