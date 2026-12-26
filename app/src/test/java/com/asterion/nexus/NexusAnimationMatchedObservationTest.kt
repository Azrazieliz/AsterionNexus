package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationMatchedObservationTest {
    private fun frame(x:Int,hidden:Int=0):ByteArray=ByteArray(12).also{p->
        for(i in 0..2){p[i*4]=hidden.toByte();p[i*4+1]=hidden.toByte();p[i*4+2]=hidden.toByte()}
        p[x*4]=255.toByte();p[x*4+1]=128.toByte();p[x*4+2]=64;p[x*4+3]=255.toByte()
    }
    @Test fun invisibleRgbDoesNotInventMotion(){
        val source=listOf(frame(0),frame(1),frame(2));val candidate=listOf(frame(0,200),frame(1,150),frame(2,80))
        val report=NexusAnimationMatchedObservation.metrics(source,candidate,3,1,intArrayOf(3,1))
        for(key in listOf("appearanceMae","temporalDeltaMae","alphaMae","alphaTemporalDeltaMae"))assertEquals(0.0,report.getDouble(key),0.0)
    }
    @Test fun measuresIndependentTemporalCorrectionWithoutAcceptingQuality(){
        val source=listOf(frame(0),frame(1),frame(2));val frozen=listOf(frame(0),frame(0),frame(0));val corrected=listOf(frame(0),frame(1),frame(2))
        val old=NexusAnimationMatchedObservation.metrics(source,frozen,3,1,intArrayOf(3,1));val new=NexusAnimationMatchedObservation.metrics(source,corrected,3,1,intArrayOf(3,1))
        assertTrue(old.getDouble("temporalDeltaMae")>0);assertTrue(old.getDouble("alphaTemporalDeltaMae")>0)
        val comparison=NexusAnimationMatchedObservation.compare(old,new)
        assertTrue(comparison.getBoolean("allMeasuredErrorsNonIncreasing"));assertTrue(comparison.getBoolean("temporalErrorReduced"))
        assertFalse(comparison.getBoolean("sealedEvidenceUsedForTeaching"));assertFalse(comparison.getBoolean("candidateAutomaticallyPromoted"))
        assertFalse(comparison.getBoolean("semanticQualityVerified"))
        assertFalse(NexusAnimationMatchedObservation.compare(new,old).getBoolean("allMeasuredErrorsNonIncreasing"))
    }
}
