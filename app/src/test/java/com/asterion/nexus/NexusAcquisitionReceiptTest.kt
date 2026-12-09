package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAcquisitionReceiptTest {
    private val revision="a".repeat(64)
    private fun summary()=JSONObject().put("protocol","asterion.native-corpus-acquisition/1")
        .put("job","job").put("sourceRevision",revision).put("sourceNamespace","source")
        .put("derivative","E08").put("targetNamespace","target").put("phase","proposal")
        .put("sequence",1).put("candidateReady",false).put("accepted",false)
        .put("canonicalWrite",false).put("qualityVerified",false).put("sealedTruthConsumed",false)
    private fun validate(result:JSONObject,operation:String)=
        NexusAcquisitionReceipts.validate(result,operation,"job","source",revision,"E08","target")
    private fun rejects(block:()->Unit){
        try{block();fail("Expected native receipt rejection")}catch(_:IllegalArgumentException){}
    }
    @Test fun nativeSequenceIsNotAcceptance(){
        assertFalse(validate(summary(),"inspect").getBoolean("accepted"))
        rejects{validate(summary().put("canonicalWrite",true),"advance")}
        rejects{validate(summary().put("sourceNamespace","another"),"inspect")}
        rejects{validate(summary().put("job","another"),"inspect")}
        rejects{validate(summary(),"cancel")}
        assertEquals("cancelled",validate(summary().put("phase","cancelled"),"cancel").getString("phase"))
    }
    @Test fun sourceIndexPendingCannotBecomeAnAcquisitionAdvance(){
        val r=JSONObject().put("protocol","asterion.nexus-acquisition-index-frontier/1")
            .put("job","job").put("status","source-index-pending").put("nativeAcquisitionAdvanced",false)
            .put("complete",false).put("originalMediaCopied",false).put("indexes",JSONArray().put(JSONObject()))
        assertFalse(validate(r,"advance").getBoolean("nativeAcquisitionAdvanced"))
        rejects{validate(r,"start")}
        rejects{validate(r.put("nativeAcquisitionAdvanced",true),"advance")}
    }
    @Test fun candidateKeepsActualProjectionReceiptWithoutPrivateSpanPaths(){
        val r=summary().put("state","unaccepted-native-closure").put("acquisitionPerformed",true)
            .put("requestDigest","b".repeat(64)).put("constructionObjective",JSONObject().put("namespace","target"))
            .put("nativeCandidate",JSONObject().put("chunks",JSONArray().put(JSONObject().put("path","private-span"))))
        val digest=NexusCorpusProtocol.digest(r.getJSONObject("nativeCandidate").toString())
        val result=validate(r,"candidate")
        assertEquals(digest,result.getString("returnedProjectionSha256"))
        assertFalse(result.has("nativeCandidate"))
        assertFalse(result.getBoolean("candidateMaterialized"))
        assertFalse(result.getBoolean("qualityVerified"))
    }
    @Test fun hostJobIdentitySeparatesBaselinesAndWorkingFiles(){
        val first=NexusAcquisitionReceipts.identity("source",revision,"job","first.asterion")
        assertNotEquals(first,NexusAcquisitionReceipts.identity("source",revision,"job","second.asterion"))
        assertNotEquals(first,NexusAcquisitionReceipts.identity("source","c".repeat(64),"job","first.asterion"))
    }
}
