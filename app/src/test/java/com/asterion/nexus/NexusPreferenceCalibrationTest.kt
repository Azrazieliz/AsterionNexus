package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceCalibrationTest {
    private fun errors(n:Int,model:Double,neutral:Double)=NexusPreferenceCalibration.Population().apply{
        repeat(n){add(model,neutral)}
    }
    @Test fun weakOrUncertainHistoryCannotDiscountConfidence(){
        assertNull(NexusPreferenceCalibration.attenuation(errors(3,80.0,20.0),errors(2,80.0,20.0)))
        val mixed=NexusPreferenceCalibration.Population().apply{repeat(8){add(30.0,20.0);add(10.0,20.0)}}
        assertNull(NexusPreferenceCalibration.attenuation(mixed,mixed))
    }
    @Test fun independentlyMeasuredCurrentUnderperformanceDiscountsConfidenceOnly(){
        val observed=NexusPreferenceCalibration.attenuation(errors(30,40.0,20.0),errors(15,40.0,20.0))!!
        assertEquals(0.5,observed.factor,1e-10)
        assertTrue(observed.upperSignProbability<=0.01)
        // Signed positive appreciation, with enough decision margin for
        // evidence attenuation to change acquisition into exploration.
        val raw=NexusDownloadPreferenceChoice.Value(35,0.8)
        val effective=raw.copy(confidence=raw.confidence*observed.factor)
        assertEquals(raw.rating,effective.rating)
        assertEquals(NexusDownloadPreferenceChoice.Result.ACQUIRE,
            NexusDownloadPreferenceChoice.evaluate(NexusDownloadPreferenceChoice.Opportunity(raw,100,100)))
        // Uncertain adjusted preference can continue exploration, not a
        // blanket content rejection.
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,
            NexusDownloadPreferenceChoice.evaluate(NexusDownloadPreferenceChoice.Opportunity(effective,1000,100)))
    }
    @Test fun staleFailuresCannotPermanentlyPenalizeImprovedFamily(){
        val historical=errors(60,40.0,20.0)
        assertNull(NexusPreferenceCalibration.attenuation(historical,errors(30,12.0,20.0)))
    }
}
