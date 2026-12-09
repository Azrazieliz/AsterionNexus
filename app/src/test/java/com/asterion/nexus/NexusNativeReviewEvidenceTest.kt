package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeReviewEvidenceTest{
    @Test fun exactSourceLocationsDoNotShareReviewIdentity(){
        assertNotEquals(NexusNativeReviewEvidence.registered(1).key,NexusNativeReviewEvidence.registered(2).key)
        val a="11111111-1111-1111-1111-111111111111"
        val b="22222222-2222-2222-2222-222222222222"
        assertNotEquals(NexusNativeReviewEvidence.cloud(a,1).key,NexusNativeReviewEvidence.cloud(b,1).key)
        assertNotEquals(NexusNativeReviewEvidence.device("content://provider/tree/a","one").key,
            NexusNativeReviewEvidence.device("content://provider/tree/b","one").key)
    }
    @Test fun retainedProofRequiresExactSourceRevision(){
        val location=NexusNativeReviewEvidence.cloud("11111111-1111-1111-1111-111111111111",42)
        val md5="a".repeat(32)
        val original=location.revision(17,"image/png",null,md5,"/a.png")
        assertNotNull(original)
        assertNull(location.revision(17,"image/png",null,"","/a.png"))
        assertNotEquals(original,location.revision(18,"image/png",null,md5,"/a.png"))
        assertNotEquals(original,location.revision(17,"image/png",null,md5,"/b.png"))
        assertNotEquals(original,location.revision(17,"image/png",null,"b".repeat(32),"/a.png"))
        val device=NexusNativeReviewEvidence.device("content://provider/tree/a","doc")
        val version=device.revision(17,"image/png",100,null,null)
        assertNotNull(version)
        assertNull(device.revision(17,"image/png",null,null,null))
        assertNull(device.revision(-1,"image/png",100,null,null))
        assertNotEquals(version,device.revision(17,"image/png",101,null,null))
    }
    @Test fun projectionRejectsReboundAndCanonicalizedReview(){
        val location=NexusNativeReviewEvidence.registered(7)
        val sha="a".repeat(64)
        val review=JSONObject().put("schema","nexus.native-recognition-owner-review/1").put("event","test")
            .put("sourceKey",location.key).put("sha256",sha).put("bytes",19)
            .put("canonicalWrite",false).put("independentAcceptance",false).put("learningAuthorized",false)
            .put("choice","propose-candidate").put("candidate",JSONObject().put("identity","CH123"))
        val row=NexusNativeReviewEvidence.projection(review,"test",location,sha,19)
        assertFalse(row.getBoolean("claimsCanonicalTruth"))
        assertEquals(NexusCorpusProtocol.digest(review),row.getString("reviewReceiptDigest"))
        assertTrue(runCatching{NexusNativeReviewEvidence.projection(review,"test",NexusNativeReviewEvidence.registered(8),sha,19)}.isFailure)
        assertTrue(runCatching{NexusNativeReviewEvidence.projection(review,"test",location,sha,20)}.isFailure)
        review.put("learningAuthorized",true)
        assertTrue(runCatching{NexusNativeReviewEvidence.projection(review,"test",location,sha,19)}.isFailure)
    }
}
