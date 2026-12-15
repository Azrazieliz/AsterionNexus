package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusWritingParentPlanTest{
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
