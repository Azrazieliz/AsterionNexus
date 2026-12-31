package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoEditionPolicyTest {
    private val u=NexusVideoEditionPolicy.Edition.UNCENSORED
    private val c=NexusVideoEditionPolicy.Edition.CENSORED
    private fun r(height:Int?,e:NexusVideoEditionPolicy.Edition,b:Long=0) =
        NexusVideoEditionPolicy.Rendition(height?.times(16)?.div(9),height,b,e)

    @Test fun exactResolutionPolicy(){
        assertEquals(1,NexusVideoEditionPolicy.choose(listOf(r(480,u),r(720,c))))
        assertEquals(0,NexusVideoEditionPolicy.choose(listOf(r(720,u),r(2160,c))))
        assertEquals(0,NexusVideoEditionPolicy.choose(listOf(r(480,u),r(480,c))))
        assertEquals(2,NexusVideoEditionPolicy.choose(listOf(r(480,u),r(1080,c),r(720,u))))
        assertEquals(1,NexusVideoEditionPolicy.choose(listOf(r(1080,u,1),r(1080,u,2))))
        assertEquals(0,NexusVideoEditionPolicy.choose(listOf(r(null,u),r(1080,c))))
    }

    @Test fun completePrimaryDoesNotRequireExplicitKind(){
        assertTrue(NexusVideoEditionPolicy.observedPrimary(true,1,true,0.2,true,null))
        assertFalse(NexusVideoEditionPolicy.observedPrimary(true,1,true,0.2,true,"clip"))
        assertFalse(NexusVideoEditionPolicy.observedPrimary(true,1,true,0.2,false,null))
        assertFalse(NexusVideoEditionPolicy.observedPrimary(true,2,true,1.0,true,null))
        assertTrue(NexusVideoEditionPolicy.durationMatches(0.2,203))
        assertFalse(NexusVideoEditionPolicy.durationMatches(0.2,40))
    }

    @Test fun stablePublisherIdentities(){
        assertEquals("https://publisher.test/work/123",NexusVideoEditionPolicy.globalWorkIdentity("https://PUBLISHER.test:443/work/123"))
        assertNull(NexusVideoEditionPolicy.globalWorkIdentity("123"))
        assertNull(NexusVideoEditionPolicy.globalWorkIdentity("https://publisher.test/work/123?edition=2"))
        assertNotEquals(NexusVideoEditionPolicy.globalWorkIdentity("https://publisher.test/work/a%2Fb"),
            NexusVideoEditionPolicy.globalWorkIdentity("https://publisher.test/work/a/b"))
    }

    @Test fun shortWorksNotDurationFiltered(){
        assertEquals("original",NexusVideoEditionPolicy.workKind("standalone-short"))
        assertEquals("clip",NexusVideoEditionPolicy.workKind("clip"))
        assertEquals("preview",NexusVideoEditionPolicy.workKind("preview"))
        assertEquals("unknown",NexusVideoEditionPolicy.workKind("video"))
        assertEquals(NexusVideoEditionPolicy.Edition.UNKNOWN,NexusVideoEditionPolicy.declaration("adult"))
    }

    @Test fun measuredAssetCostNeverUsesLibraryPercentage(){
        assertTrue(NexusAssetStoragePolicy.comprehensive(0,null,1000,0))
        assertTrue(NexusAssetStoragePolicy.comprehensive(1000,1100,100,0))
        assertFalse(NexusAssetStoragePolicy.comprehensive(1101,1100,1,10000000))
        assertFalse(NexusAssetStoragePolicy.comprehensive(1000,null,0,1000))
        assertFalse(NexusAssetStoragePolicy.comprehensive(1000,null,0,10000))
        assertTrue(NexusAssetStoragePolicy.comprehensive(1000,null,1000,0))
        assertFalse(NexusAssetStoragePolicy.comprehensive(1001,null,1000,10000000))
        assertFalse(NexusAssetStoragePolicy.comprehensive(5000,1000,6000,0))
        assertFalse(NexusAssetStoragePolicy.comprehensive(6001,1000,6000,10000))
    }
}
