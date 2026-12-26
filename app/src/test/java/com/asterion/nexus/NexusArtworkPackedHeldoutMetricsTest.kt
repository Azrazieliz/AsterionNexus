package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusArtworkPackedHeldoutMetricsTest{
    @Test fun exactOriginalFineGainAndCoarseRegressionAreSeparated(){
        val w=4;val h=4
        val source=ByteArray(w*h*4){i->if(i%4==3)255.toByte()else if((i/4)%2==0)0 else 255.toByte()}
        val low=NexusArtworkPackedHeldoutMetrics.condition(source,w,h,2)
        assertFalse(source.contentEquals(low));assertEquals(low[0],low[4])
        val before=NexusArtworkPackedHeldoutMetrics.measure(source,low,w,h,w,h)
        val exact=NexusArtworkPackedHeldoutMetrics.measure(source,source,w,h,w,h)
        assertTrue(NexusArtworkPackedHeldoutMetrics.compare(before,exact).getBoolean("clearlyBetter"))
        assertFalse(NexusArtworkPackedHeldoutMetrics.compare(exact,exact).getBoolean("clearlyBetter"))
        val wrong=source.copyOf();for(i in wrong.indices step 4)wrong[i+3]=0
        assertTrue(NexusArtworkPackedHeldoutMetrics.compare(exact,NexusArtworkPackedHeldoutMetrics.measure(source,wrong,w,h,w,h)).getJSONArray("regressions").length()>0)
    }
    @Test fun invisibleRgbAndOutsideSupportAreNotQualityEvidence(){
        val a=ByteArray(4*4*4);val z=a.copyOf();z[0]=255.toByte();z[15*4+3]=255.toByte()
        val left=NexusArtworkPackedHeldoutMetrics.measure(a,a,4,4,3,3)
        val right=NexusArtworkPackedHeldoutMetrics.measure(a,z,4,4,3,3)
        assertEquals(left.toString(),right.toString())
    }
}
