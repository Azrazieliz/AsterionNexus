package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingSequenceTest {
    @Test fun editingRequiresBothTheExactOrdinalAndAnInstruction(){
        val draft=NexusWritingSequence.Plan("introduce",listOf("transit","conclusion"),null,"")
        assertFalse(draft.body().has("section"))
        assertEquals(2,draft.copy(section=2,correction="clarify").body().getInt("section"))
        for(invalid in listOf(draft.copy(section=2),draft.copy(correction="change"),
            draft.copy(section=0,correction="change"),draft.copy(section=4,correction="change"),
            draft.copy(directions=listOf("valid"," ")))){
            assertTrue(runCatching{invalid.body()}.isFailure)
        }
    }
}
