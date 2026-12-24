package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceMeasuredPlanningTest {
    @Test fun onlyMeasuredFitControlsNaturalSplitting(){
        val text="First sentence. Second sentence. Third sentence."
        val tried=mutableListOf<String>()
        val draft=NexusVoicePhrasePlan.measuredDraft(text){part->tried.add(part);part.count{it=='.'}<=1}
        assertEquals(2,draft.created)
        assertEquals(text,draft.text.lines().joinToString(" "))
        assertEquals(text,tried.first())
        assertTrue(draft.text.lines().all{it.count{c->c=='.'}==1})
    }
    @Test fun acceptedTextIsNotShortenedOrSplitByAnInventedPhoneCount(){
        val text="One genuinely long approved literal text"
        val draft=NexusVoicePhrasePlan.measuredDraft(text){true}
        assertEquals(text,draft.text);assertEquals(0,draft.created)
    }
    @Test fun impossibleSingleSegmentIsReportedRatherThanChopped(){
        assertThrows(IllegalStateException::class.java){
            NexusVoicePhrasePlan.measuredDraft("unresolved"){false}
        }
    }
}
