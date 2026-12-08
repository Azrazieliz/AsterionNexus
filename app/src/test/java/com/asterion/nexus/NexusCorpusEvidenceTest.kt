package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCorpusEvidenceTest {
    private fun pin()=JSONObject().put("assetId","registry-location:1").put("assetRevision","a".repeat(64)).put("originalSha256","b".repeat(64))
    @Test fun noImplicitRights(){
        val result=NexusCorpusEvidence.validate(pin().put("provenance",JSONObject().put("sourceWork","actual-work")))
        assertFalse(result.has("memoryRights"))
    }
    @Test fun exactGroupAndReceiptPreserved(){
        val groups=JSONArray().put("subject:CH000123").put("recording:Original Session")
        val rights=JSONObject().put("remember",true).put("learn",false).put("rightsReceipt","Owner evidence reference 42")
        val result=NexusCorpusEvidence.validate(pin().put("provenance",JSONObject().put("sourceWork","actual-work")).put("groups",groups).put("memoryRights",rights))
        assertEquals(groups.toString(),result.getJSONArray("groups").toString())
        assertEquals("Owner evidence reference 42",result.getJSONObject("memoryRights").getString("rightsReceipt"))
        assertFalse(result.getJSONObject("memoryRights").getBoolean("learn"))
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun rejectUnboundRights(){
        NexusCorpusEvidence.validate(pin().put("memoryRights",JSONObject().put("remember",true).put("learn",true).put("rightsReceipt","actual")))
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun rejectLearningWithoutRetention(){
        NexusCorpusEvidence.validate(pin().put("memoryRights",JSONObject().put("remember",false).put("learn",true).put("rightsReceipt","actual")))
    }
}
