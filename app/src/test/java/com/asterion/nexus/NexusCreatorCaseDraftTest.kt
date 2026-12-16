package com.asterion.nexus

import com.asterion.nexus.NexusCreatorCaseDraft.Check
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorCaseDraftTest {
    private val clock=Check(listOf("clock","ticks"),"literal","24")
    private val draft=NexusCreatorCaseDraft("Spin a marker","K06",listOf(clock))

    @Test fun developmentUsesTheSameFactGrammarWithoutCreatingIndependentEvidence(){
        val form=NexusReviewQuestionnaire("E09",false)
        val checks=listOf(clock)+listOf("same","different","less","sum","product","ratio").map{op->
            Check(listOf("clock",op),op,other=listOf("clock","begin"),operand=listOf("clock","end"))
        }
        for(kind in NexusCreatorReview.kinds){
            val entry=draft.copy(kind=kind,checks=checks).lower("novel")
            val sealedAnswers=checks.map{check->
                form.encode(form.variants.single(),check.answers()+mapOf("brief" to draft.brief,
                    "kind" to kind,"family" to "independent example")).last()
            }
            assertEquals(sealedAnswers,entry.expected.lines())
            val row=entry.row()
            assertEquals(kind,row.getString("argument"))
            assertEquals(checks.size,row.getJSONArray("truth").length())
            assertFalse(row.has("family") || row.has("allocation") || row.has("certificate"))
        }
        assertTrue(runCatching { NexusReviewQuestionnaire("E09",true)
            .creatorDevelopment("novel",draft.brief,draft.kind,listOf(clock.answers())) }.isFailure)
    }

    @Test fun noFreeFormOperatorsOrAccidentalSelfReferences(){
        for(invalid in listOf(clock.copy(field=listOf("clock/ticks")),clock.copy(operator=""),
            clock.copy(value="@same other"),clock.copy(value="1\nother=2"),clock.copy(value=""),
            clock.copy(field=listOf("")),clock.copy(operator="unknown"),
            clock.copy(operator="same",other=clock.field),
            clock.copy(operator="ratio",other=listOf("duration"),operand=listOf("")))){
            assertTrue(runCatching{draft.copy(checks=listOf(invalid)).lower("novel")}.isFailure)
        }
        assertTrue(runCatching{draft.copy(kind="K08").lower("novel")}.isFailure)
        assertTrue(runCatching{draft.copy(checks=emptyList()).lower("novel")}.isFailure)
    }

    @Test fun fourReviewedSlotsAreRequiredAndAnyEditInvalidatesTheApproval(){
        val editor=NexusCreatorFollowUpDraft()
        editor.edit(draft);editor.next()
        editor.edit(draft.copy(brief="SPIN \u00a0 a marker"));editor.next()
        assertEquals(1,editor.index)
        assertNull(editor.cases())
        for(i in 1..3){editor.edit(draft.copy(brief="Different "+i));editor.next()}
        assertEquals(listOf("novel","novel","difficult","difficult"),editor.cases()?.map{it.purpose})
        editor.revise(NexusCreatorAdvance.CaseConflict(2))
        assertNull(editor.cases())
        assertEquals(2,editor.index)
        assertEquals("Different 3",editor.drafts.last().brief)
        assertTrue(editor.problem.isNotBlank())
        editor.edit(draft.copy(kind=""))
        editor.next()
        assertNull(editor.cases())
        assertEquals(2,editor.index)
    }
}
