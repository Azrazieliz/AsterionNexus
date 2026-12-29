package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusObjectiveRecoveryTest {
    private val objective="5fa7d93f-66a3-4f66-87bd-badce735f867"
    private val old="228f8efc-58b0-4c71-907e-c643b7032eae"
    private val new="9fa4b6ca-0a0c-46c8-a0d7-dfc84e3a4645"
    private val failed=JSONObject().put("id",old).put("objective",objective).put("objectiveRevision","1")
        .put("phase","unfinished").put("outcome","incomplete").put("producerSha","a".repeat(64))
    private fun candidate()=JSONObject().put("id",new).put("objective",objective).put("objectiveRevision","2")
        .put("phase","finished").put("producerSha","b".repeat(64)).put("verifiedRetained",true).put("verifiedCloud",true)
        .put("result",JSONObject().put("native","retained"))
        .put("delivery",JSONObject().put("sha","c".repeat(64)).put("bytes",16))
    @Test fun genuineSuccessorWitnessIsOperationalNotGlobalQualification(){
        val witness=checkNotNull(NexusPersistentIntent.recoveryWitness(1,failed,2,candidate(),"d".repeat(64)))
        assertEquals("same-objective-completed",witness.getString("outcome"))
        assertEquals("c".repeat(64),witness.getString("verifiedOriginal"))
        assertFalse(witness.getBoolean("independentQualification"))
        assertFalse(witness.getBoolean("causalClaim"))
        assertFalse(witness.getBoolean("ownerAccepted"))
    }
    @Test fun incompleteOrUnchangedAttemptsCannotClaimRecovery(){
        for(invalid in listOf(
            candidate().put("verifiedCloud",false),
            candidate().put("verifiedRetained",false),
            candidate().put("producerSha","a".repeat(64)),
            candidate().put("objectiveRevision","3"),
            candidate().put("objective",new),
            candidate().put("id",old))){
            assertNull(NexusPersistentIntent.recoveryWitness(1,failed,2,invalid,"d".repeat(64)))
        }
    }
    @Test fun oldCompletedRecurrenceUsesRealReceiptForRejectedPairFence(){
        val row=JSONObject().put("kind","creative").put("mode","recurring")
        assertFalse(NexusPersistentIntent.avoidsRecurringRejected(row))
        row.put("receipt",candidate().put("verifiedCloud",false))
        assertFalse(NexusPersistentIntent.avoidsRecurringRejected(row))
        row.put("receipt",candidate())
        assertTrue(NexusPersistentIntent.avoidsRecurringRejected(row))
        row.remove("receipt")
        row.put("avoidRejected",true)
        assertTrue(NexusPersistentIntent.avoidsRecurringRejected(row))
        row.put("mode","once")
        assertFalse(NexusPersistentIntent.avoidsRecurringRejected(row))
    }
}
