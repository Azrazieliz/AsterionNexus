package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingRecallTest{
    private val source=mapOf("family" to "independent","request" to "describe the weather","brief" to "weather",
        "directions" to "Describe day two\nDescribe day three\nRecall the sky on day two",
        "events" to "dawn\nnoon\ndusk\nnight","premise" to "rain","statement" to "snow","argument" to "temperature",
        "label" to "unknown","recall" to "azure clouds")
    private fun encode(data:Map<String,String>)=
        NexusReviewQuestionnaire("E07",true).encode(NexusWritingContinuity.VARIANT,data)

    @Test fun earlierControlsNeverExposeTheHeldAssertion(){
        val row=NexusWritingReview.row(encode(source),8192)
        assertEquals(2,row.getJSONObject("writing").getInt("earlierSection"))
        assertEquals("azure clouds",row.getJSONObject("writingTruth").getString("recall"))
        for(field in listOf("writing","case","relation"))assertFalse(row.getJSONObject(field).toString().contains("azure clouds"))
        for((k,v) in listOf("request" to "Use AZURE   Clouds", "argument" to "azure clouds",
            "recall" to "short","events" to "dawn\nnoon\ndusk\nazure clouds")){
            assertTrue(runCatching{encode(source+(k to v))}.isFailure)
        }
        assertTrue(runCatching{encode(source+mapOf("directions" to "before\nafter","events" to "a\nb\nc"))}.isFailure)
    }

    @Test fun onlyAnUneditedThirdToLastSourceMayBeRecalledInThisMeasuredRoute(){
        val plan=NexusWritingSequence.Plan("Opening",listOf("Two","Three","Four","Five"),null,"",earlier=listOf(3))
        assertTrue(NexusWritingContinuity.supports(plan))
        assertFalse(NexusWritingContinuity.supports(plan.copy(earlier=listOf(2,3))))
        assertFalse(NexusWritingContinuity.supports(plan.copy(earlier=listOf(4))))
        assertFalse(NexusWritingContinuity.supports(plan.copy(section=1,correction="Revise")))
    }
}
