package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeResourcePolicyTest {
    private val mib=1024L*1024
    private fun grant(storage:Long=32*mib,writes:Long=64*mib)=NexusNativeTaskOptions.Admission(
        JSONObject(),NexusNativeTaskOptions.defaultResources(),128*mib,storage,writes)

    @Test fun diskHeadroomAndOwnerLimitsAreIndependent(){
        val admitted=NexusNativeTaskOptions.scratchGrant(grant(),64*mib)!!
        assertEquals(16*mib,admitted.storageBytes)
        assertEquals(64*mib,admitted.writeBytes)
        assertEquals(32*mib,NexusNativeTaskOptions.scratchGrant(grant(),256*mib)!!.storageBytes)
        assertNull(NexusNativeTaskOptions.scratchGrant(grant(),7*mib))
        assertNull(NexusNativeTaskOptions.scratchGrant(grant(writes=mib-1),256*mib))
    }

    @Test fun sessionBudgetUsesActualOpeningFields(){
        val policy=NexusNativeTaskOptions.sessionBudget(grant())
        assertEquals(setOf("work","read_bytes","output_bytes","memory_bytes","depth","branches"),
            policy.keys().asSequence().toSet())
        assertEquals(256*mib,policy.getLong("memory_bytes"))
        assertEquals(128,policy.getInt("depth"))
    }

    @Test fun selectedGrantCannotInjectScratchPath(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put("test",
            org.json.JSONArray().put("a".repeat(64))))
        val raw=JSONObject(trust.toString()).put("maximumScratchStorageBytes",16*mib)
            .put("maximumScratchWriteBytes",64*mib)
        val parsed=NexusNativeTaskOptions.parse(raw.toString())
        assertEquals(16*mib,parsed.maximumScratchStorageBytes)
        assertEquals(64*mib,parsed.maximumScratchWriteBytes)
        assertTrue(runCatching{NexusNativeTaskOptions.parse(raw.put("inferenceScratch",
            JSONObject().put("directory","/untrusted")).toString())}.isFailure)
    }
}
