package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusObservedPreferenceIdentityTest {
    private val source=(0..15).map{
        val x=(it-7.5)/7.5
        NexusObservedPreferenceRegressor.Observation("work-$it","event-$it",(x*70).toInt(),listOf(x,x*x))
    }
    @Test fun exactRepeatedEvidenceIsIdenticalAndContradictoryReceiptHasNoPreferredOrder(){
        val query=listOf(0.61,0.61*0.61)
        val before=NexusObservedPreferenceRegressor.Model.fit(source)!!.predict(query)!!
        val repeated=NexusObservedPreferenceRegressor.Model.fit(source+List(500){source[it%source.size]})!!.predict(query)!!
        assertEquals(before,repeated)
        for(conflict in listOf(source.first().copy(score=100),source.first().copy(cohort="another-work"),
            source.first().copy(values=listOf(1e12,0.0)))){
            assertNull(NexusObservedPreferenceRegressor.Model.fit(source+conflict))
            assertNull(NexusObservedPreferenceRegressor.Model.fit(listOf(conflict)+source))
        }
    }
    @Test fun genuineNewCorrectionIdentityRemainsAdmissibleWithoutRecyclingOldReceipt(){
        val changed=source.map{it.copy(event=it.event+"-corrected",score=-it.score)}
        val query=listOf(0.61,0.61*0.61)
        val original=NexusObservedPreferenceRegressor.Model.fit(source)!!.predict(query)!!
        val corrected=NexusObservedPreferenceRegressor.Model.fit(changed)!!.predict(query)!!
        assertEquals(-original.rating,corrected.rating,1e-8)
        assertTrue(corrected.references.all{it.endsWith("-corrected")})
        assertNull(NexusObservedPreferenceRegressor.Model.fit(source+source.first().copy(event="")))
    }
}
