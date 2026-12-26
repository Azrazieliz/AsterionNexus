package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusCorpusWriteBudgetTest{
    @Test fun diskSpillNotLimitedByResidentMemoryOrResponseAllowance(){
        val response=256L shl 20
        val writes=5L shl 30
        val plan=NexusCorpusWriteBudget.plan(response,writes,8L shl 30)
        assertEquals(writes,plan.retainedWrites)
        assertEquals(response,plan.response)
        assertEquals(response+writes,plan.totalOutput)
    }
    @Test fun existingJournalAuthorityStillApplies(){
        val plan=NexusCorpusWriteBudget.plan(256L shl 20,5L shl 30,2L shl 30)
        assertEquals(2L shl 30,plan.retainedWrites)
    }
}
