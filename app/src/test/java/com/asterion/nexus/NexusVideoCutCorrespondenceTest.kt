package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoCutCorrespondenceTest {
    @Test fun nearRoundedDisplayDimensionsAreNotDestructiveProof() {
        val p=NexusVideoEditionPolicy
        assertNull(p.cutGrid(854,480,1280,720))
        assertEquals(854 to 480,p.correspondenceGrid(854,480,1280,720))
        assertNull(p.correspondenceGrid(640,480,1280,720))
        val old=NexusVideoEditionPolicy.Rendition(854,480,null,NexusVideoEditionPolicy.Edition.UNCENSORED)
        val new=NexusVideoEditionPolicy.Rendition(1280,720,null,NexusVideoEditionPolicy.Edition.CENSORED)
        assertEquals(1,p.preferredPair(old,new))
        assertEquals(0,p.preferredPair(new,old))
        assertNull(p.preferredPair(old,new.copy(edition=NexusVideoEditionPolicy.Edition.UNKNOWN)))
    }
    @Test fun completeProjectedFrameComparisonRejectsLocalizedDifference() {
        val w=96;val h=64;val a=ByteArray(w*h){(it%127).toByte()}
        val b=ByteArray(a.size){(a[it].toInt()+2).toByte()}
        assertEquals(2.0,NexusVideoSpatialEdition.compareProjected(a,b,w,h,emptyList())!!,0.0)
        for(y in 0 until 8)for(x in 0 until 8)b[y*w+x]=(-1).toByte()
        assertNull(NexusVideoSpatialEdition.compareProjected(a,b,w,h,emptyList()))
    }
}
