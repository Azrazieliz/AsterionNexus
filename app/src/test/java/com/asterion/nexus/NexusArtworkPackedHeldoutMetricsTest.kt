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
    @Test fun trueSourceExtentDoesNotLearnOrBlurFromPaddedPixels(){
        val reference=ByteArray(8*8*4){i->if(i%4==3)255.toByte()else 60}
        val changed=reference.copyOf();for(y in 0 until 8)for(x in 0 until 8)if(x>=5||y>=3){val p=(y*8+x)*4;changed[p]=255.toByte();changed[p+3]=0}
        val a=NexusArtworkPackedHeldoutMetrics.condition(reference,8,8,2,5,3)
        val z=NexusArtworkPackedHeldoutMetrics.condition(changed,8,8,2,5,3)
        assertArrayEquals(a,z)
        for(y in 0 until 8)for(x in 0 until 8){val i=(y*8+x)*4;if(x<5&&y<3){assertEquals(60,a[i].toInt() and 255);assertEquals(255,a[i+3].toInt() and 255)}else assertEquals(0,a[i+3].toInt())}
        assertFalse(a.contentEquals(NexusArtworkPackedHeldoutMetrics.condition(reference,8,8,2)))
    }
    @Test fun overviewPreservesAspectAndAvoidsUpscalingOrDuplicatingTinySources(){
        assertEquals(512 to 256,NexusArtworkPackedHeldoutMetrics.fitOverview(2048,1024,512,512))
        assertEquals(256 to 512,NexusArtworkPackedHeldoutMetrics.fitOverview(1024,2048,512,512))
        assertEquals(425 to 298,NexusArtworkPackedHeldoutMetrics.fitOverview(425,298,512,512))
        assertEquals(512 to 1,NexusArtworkPackedHeldoutMetrics.fitOverview(Int.MAX_VALUE,1,512,512))
        assertEquals(1 to 512,NexusArtworkPackedHeldoutMetrics.fitOverview(1,Int.MAX_VALUE,512,512))
    }

    @Test fun exactAlreadySolvedObservationDoesNotHideRegressionOrBlockIndependentGain(){
        val valid=ByteArray(4*4*4){i->if(i%4==3)255.toByte()else if(i/4%2==0)0 else 255.toByte()}
        val exact=NexusArtworkPackedHeldoutMetrics.measure(valid,valid,4,4,4,4)
        val coarse=NexusArtworkPackedHeldoutMetrics.measure(valid,NexusArtworkPackedHeldoutMetrics.condition(valid,4,4,2),4,4,4,4)
        val admission=NexusArtworkPackedHeldoutMetrics.IndependentAdmission()
        assertFalse(admission.qualified())
        admission.include(NexusArtworkPackedHeldoutMetrics.compare(exact,exact));assertFalse(admission.qualified())
        admission.include(NexusArtworkPackedHeldoutMetrics.compare(coarse,exact));assertTrue(admission.qualified())
        admission.include(NexusArtworkPackedHeldoutMetrics.compare(exact,coarse));assertFalse(admission.qualified())
    }

}
