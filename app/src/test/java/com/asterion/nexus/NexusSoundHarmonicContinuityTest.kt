package com.asterion.nexus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class NexusSoundHarmonicContinuityTest{
    @Test fun alternateMustBeMeasuredBetterAndWithinDeliveredInterior(){
        val sha="a".repeat(64)
        val row=JSONObject().put("policy",NexusSoundHarmonicContinuity.POLICY)
            .put("sourceOwnGeneratedPrefix",true).put("sameLearnedContextAndClock",true).put("comparedQuantizedInterior",true)
            .put("rawAudioReused",false).put("independentMusicalQualityAccepted",false)
            .put("observedThrough",8192).put("precedingFrames",4096).put("pcmSha256",sha)
            .put("deliveryOffset",128).put("comparedFrames",4096)
            .put("baselineDistance",0.55995).put("candidateDistance",0.0)
            .put("relativeLevelChange",0.00154).put("concentrationChange",0.00615).put("relativeEnvelopeChange",0.01034)
            .put("baselineHarmonicCoverage",1.0).put("candidateHarmonicCoverage",1.0)
            .put("focusGoalNonregressive",true).put("selectedAlternative",true)
        assertTrue(NexusSoundHarmonicContinuity.verify(row,8192,5000,sha,4096))
        assertThrows(IllegalArgumentException::class.java){NexusSoundHarmonicContinuity.verify(row,8192,4000,sha,4096)}
        row.put("focusGoalNonregressive",false)
        assertThrows(IllegalArgumentException::class.java){NexusSoundHarmonicContinuity.verify(row,8192,5000,sha,4096)}
    }
}
