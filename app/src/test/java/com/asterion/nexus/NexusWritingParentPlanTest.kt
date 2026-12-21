package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusWritingParentPlanTest{
    @Test fun exactSelectedPassageDoesNotInheritAnOlderEditOrItsPropagation(){
        val id="00000000-0000-0000-0000-000000000001"
        val older=NexusWritingSequence.Parent(id,"output-0.txt",43L,"1".repeat(64))
        val selected=older.copy(id="00000000-0000-0000-0000-000000000002",sha="2".repeat(64))
        val prior=NexusWritingSequence.Plan("海\nA city",listOf("Harbour","Market","Canal","Palace","Return"),
            2,"Old change",through=4,parent=older,earlier=listOf(2,3))
        val edit=NexusWritingSequence.ExactPassage(selected,prior,5).revision("Change only the last clue")
        val wire=edit.body()
        assertEquals(5,wire.getInt("section"))
        assertEquals("Change only the last clue",wire.getString("correction"))
        assertEquals(prior.brief,edit.brief)
        assertEquals(prior.directions,edit.directions)
        assertEquals(prior.earlier,edit.earlier)
        assertEquals(selected,NexusWritingSequence.Parent.read(wire.getJSONObject("parentResult")))
        check(!wire.has("carryThrough"))
        check(prior.body().getInt("carryThrough")==4)
        check(runCatching{NexusWritingSequence.ExactPassage(selected,prior,0)}.isFailure)
        check(runCatching{NexusWritingSequence.ExactPassage(selected,prior,7)}.isFailure)
    }

    @Test fun signedCorrectionChangesOnlyItsChosenEffectivePassageAndNeverCarriesRecall(){
        val selected=NexusWritingSequence.Parent("00000000-0000-0000-0000-000000000003",
            "output-0.txt",61L,"a".repeat(64))
        val older=selected.copy(id="00000000-0000-0000-0000-000000000002",sha="b".repeat(64))
        val archived=NexusWritingSequence.Plan("海\nA city",listOf("Harbour","Market","Canal","Palace","Return"),
            2,"Old change",through=4,parent=older,earlier=listOf(2,3))
        val corrected=NexusWritingSequence.ExactPassage(selected,archived,5).approvedRevision("Right only this passage.")
        assertEquals(archived.brief,corrected.brief)
        assertEquals(archived.directions,corrected.directions)
        assertEquals(selected,corrected.parent)
        assertEquals(5,corrected.section)
        assertEquals("Right only this passage.",corrected.correction)
        val wire=corrected.body(allowSingle=true)
        check(!wire.has("carryThrough")&&!wire.has("earlierContinuity"))
        assertEquals(older,archived.parent)
        check(runCatching{NexusWritingSequence.ExactPassage(selected,archived,7)}.isFailure)
        val one=NexusWritingSequence.Plan("One passage",emptyList(),null,"")
        check(NexusWritingSequence.ExactPassage(selected,one,1).approvedRevision("Fix the date.")
            .body(allowSingle=true).getInt("section")==1)
    }

    @Test fun provenanceStaysInPlanAndSeparatesSuccessiveCorrections(){
        val id="00000000-0000-0000-0000-000000000001"
        val base=NexusWritingSequence.Parent(id,"output-0.txt",43L,"1".repeat(64))
        val plan=NexusWritingSequence.Plan("Map a city",listOf("Harbour","Palace"),2,"Correct the date",parent=base)
        assertEquals(base,NexusWritingSequence.Parent.read(plan.body().getJSONObject("parentResult")))
        check(!plan.copy(parent=null).body().has("parentResult"))
        val newer=base.copy(sha="2".repeat(64))
        check(NexusCorpusProtocol.digest(plan.body())!=NexusCorpusProtocol.digest(plan.copy(parent=newer).body()))
        check(runCatching{NexusWritingSequence.Parent(id,"../not-selected.txt",43L,base.sha)}.isFailure)
    }
}
