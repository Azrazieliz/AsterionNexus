package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVerifiedCutEditionPolicyTest {
    private val u=NexusVideoEditionPolicy.Edition.UNCENSORED
    private val c=NexusVideoEditionPolicy.Edition.CENSORED
    private fun r(width:Int,height:Int,e:NexusVideoEditionPolicy.Edition)=NexusVideoEditionPolicy.Rendition(width,height,null,e)

    @Test fun independentlyDiscoveredEditionPreferencesAreDirectional(){
        assertFalse(NexusVideoEditionPolicy.preferredReplacement(r(1280,720,u),r(1920,1080,c)))
        assertTrue(NexusVideoEditionPolicy.preferredReplacement(r(1920,1080,c),r(1280,720,u)))
        assertTrue(NexusVideoEditionPolicy.preferredReplacement(r(854,480,u),r(1280,720,c)))
        assertFalse(NexusVideoEditionPolicy.preferredReplacement(r(1280,720,c),r(854,480,u)))
        assertTrue(NexusVideoEditionPolicy.preferredReplacement(r(1280,720,u),r(1920,1080,u)))
        assertFalse(NexusVideoEditionPolicy.preferredReplacement(r(1920,1080,u),r(1280,720,u)))
        assertFalse(NexusVideoEditionPolicy.preferredReplacement(r(1280,720,u),r(1280,720,u)))
        assertFalse(NexusVideoEditionPolicy.preferredReplacement(r(1280,720,NexusVideoEditionPolicy.Edition.UNKNOWN),r(1920,1080,u)))
    }

    @Test fun sameCutRequiresStableGlobalWorkAndExactCutQualifier(){
        val source="https://publisher.test/id/123"
        assertEquals(NexusVideoEditionPolicy.verifiedCut(source,"cut-1"),NexusVideoEditionPolicy.verifiedCut("https://PUBLISHER.test:443/id/123","cut-1"))
        assertNotEquals(NexusVideoEditionPolicy.verifiedCut(source,"cut-1"),NexusVideoEditionPolicy.verifiedCut(source,"cut-2"))
        assertNotEquals(NexusVideoEditionPolicy.verifiedCut(source,"cut-1"),NexusVideoEditionPolicy.verifiedCut("https://other.test/id/123","cut-1"))
        assertNull(NexusVideoEditionPolicy.verifiedCut("123","cut-1"))
        assertNull(NexusVideoEditionPolicy.verifiedCut(source,null))
        assertNotNull(NexusVideoEditionPolicy.comparisonIdentity(source,null))
        assertNotEquals(NexusVideoEditionPolicy.comparisonIdentity(source,null),NexusVideoEditionPolicy.comparisonIdentity(source,"cut-1"))
    }

    @Test fun independentResolutionProjectionHasExactCommonGrid(){
        assertEquals(NexusVideoEditionPolicy.CutGrid(640,360,2,3),NexusVideoEditionPolicy.cutGrid(1280,720,1920,1080))
        assertEquals(NexusVideoEditionPolicy.CutGrid(640,360,3,2),NexusVideoEditionPolicy.cutGrid(1920,1080,1280,720))
        assertNull(NexusVideoEditionPolicy.cutGrid(854,480,1280,720))
        val mask=NexusVideoEditionPolicy.Mask(250,250,750,750)
        assertFalse(mask.covers(0,0,4,4))
        assertTrue(mask.covers(1,1,4,4))
        assertFalse(mask.covers(3,3,4,4))
    }
}
