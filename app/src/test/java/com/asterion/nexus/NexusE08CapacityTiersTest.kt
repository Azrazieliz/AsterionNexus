package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08CapacityTiersTest {
    @Test fun directlySelectLargestActuallyAffordablePairWithoutIntermediateTraining(){
        val tiers=NexusE08CapacityTiers.tiers
        assertEquals(19_901L,tiers.first().rawParameters)
        for(tier in tiers.drop(1)){
            assertEquals(tier,NexusE08CapacityTiers.select(tier.workspaceBytes,tier.storeBytes,NexusE08CapacityTiers.workCeiling(tier.storeBytes)))
            assertTrue(tier.fullParameters>tier.rawParameters)
        }
        assertEquals(592_527_365L,NexusE08CapacityTiers.get("massive").rawParameters)
        assertEquals(729_576_463L,NexusE08CapacityTiers.get("massive").fullParameters)
        assertEquals(596_922_885L,NexusE08CapacityTiers.get("frontier").rawParameters)
        assertEquals(1_811_061_263L,NexusE08CapacityTiers.get("frontier").fullParameters)
        assertEquals(607911685L,tiers.last().rawParameters)
        assertEquals(9444327695L,tiers.last().fullParameters)
        assertEquals(NexusE08CapacityTiers.get("massive").residentWorkspaceBytes,tiers.last().residentWorkspaceBytes)
        assertTrue(tiers.last().workspaceBytes<tiers.last().residentWorkspaceBytes)
        assertEquals("historic",NexusE08CapacityTiers.select(200_000_000L,1_000_000_000L,100_000_000_000L).id)
    }
    @Test fun ordinaryExpandedWorkUsesExistingStorageEnvelopeAndPreservesFrozenAuthority(){
        val grant=NexusE08CapacityTiers.get("wide").storeBytes
        fun request()=JSONObject().put("authority",JSONObject().put("maximumStorageBytes",grant)).put("proposal",
            JSONObject().put("architecture",JSONObject().put("source",JSONObject().put("recognitionCapacityTier","wide"))))
        val fresh=request();NexusE08CapacityTiers.bindWork(fresh)
        assertEquals(NexusE08CapacityTiers.workCeiling(grant),fresh.getJSONObject("authority").getLong("maximumSliceWork"))
        val frozen=request();NexusE08CapacityTiers.bindWork(frozen,true);assertFalse(frozen.getJSONObject("authority").has("maximumSliceWork"))
        val explicit=request();explicit.getJSONObject("authority").put("maximumSliceWork",16_000_000_000L);NexusE08CapacityTiers.bindWork(explicit)
        assertEquals(16_000_000_000L,explicit.getJSONObject("authority").getLong("maximumSliceWork"))
    }
}
