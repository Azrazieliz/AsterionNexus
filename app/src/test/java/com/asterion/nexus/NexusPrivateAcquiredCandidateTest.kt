package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusPrivateAcquiredCandidateTest{
    @Test fun ownerCeilingIsNotARequirementToAllocateAllAvailableSpace(){
        val gib=1L shl 30
        val available=NexusPrivateAcquiredCandidate.candidateWorkspace(40*gib,43*gib)
        assertTrue(available in gib..(43*gib/2))
        assertEquals(2*gib,NexusPrivateAcquiredCandidate.candidateWorkspace(2*gib,43*gib))
        assertEquals(0L,NexusPrivateAcquiredCandidate.candidateWorkspace(40*gib,0))
    }
    @Test fun inlineProjectionBytesHaveActualDigestAndRejectInvalidOctets(){
        val chunk=JSONObject().put("kind",1).put("bytes",JSONObject().put("nativeBytes",JSONArray().put(1).put(2)))
        val rows=NexusPrivateAcquiredCandidate.chunks(JSONArray().put(chunk),File("/private"))
        assertEquals(2,rows.getJSONObject(0).getJSONArray("bytes").length())
        assertEquals("a12871fee210fb8619291eaea194581cbd2531e4b23759d225f6806923f63222",rows.getJSONObject(0).getString("expectedSha256"))
        for(bad in listOf(-1,256,1.5)){
            chunk.put("bytes",JSONArray().put(bad))
            assertTrue(runCatching{NexusPrivateAcquiredCandidate.chunks(JSONArray().put(chunk),File("/private"))}.isFailure)
        }
    }
    @Test fun arbitraryHostPathsCannotBecomeNativeCandidateSpans(){
        val row=JSONObject().put("kind",1).put("path","/outside").put("length",1)
            .put("expectedDigest","a".repeat(64)).put("expectedSha256","b".repeat(64)).put("hostMaterialized",true)
        assertTrue(runCatching{NexusPrivateAcquiredCandidate.chunks(JSONArray().put(row),File("/private"))}.isFailure)
    }
}
