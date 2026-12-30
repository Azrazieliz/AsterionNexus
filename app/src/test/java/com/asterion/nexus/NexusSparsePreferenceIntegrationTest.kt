package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusSparsePreferenceIntegrationTest {
    private fun work(i:Int,x:Double):NexusPersonalUnderstanding.Work{
        val digest=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work("audio","sha:$digest","g-$i",representations=listOf(
            NexusPersonalUnderstanding.Representation("measured-sparse-space","exact-revision",digest,listOf(x),"fixture:$digest")))
    }
    @Test fun ordinarySameDomainForecastAdmitsAQualifiedSignedSparseRating(){
        val examples=(0..5).map{i->val x=i/5.0
            NexusPersonalUnderstanding.Example(work(i+1,x),(180*x-100).roundToInt(),"e-$i")}
        val prediction=checkNotNull(NexusPersonalUnderstanding.Transfer.predict(work(99,.20),examples,14L))
        assertEquals("native-sparse-sealed-regression",prediction.family)
        assertTrue(prediction.rating< -50)
        assertTrue(prediction.confidence>.5)
        assertTrue(prediction.reason.contains("independently sealed"))
    }
}
