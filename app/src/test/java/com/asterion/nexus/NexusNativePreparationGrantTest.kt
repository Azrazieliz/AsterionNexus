package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Host structure only. Native admission still owns recipe and evidence validation. */
class NexusNativePreparationGrantTest {
    private val pin="a".repeat(64)
    private fun input()=JSONObject("""{
      "trust":{"trustedKeys":{"owner":["$pin"]}},"namespace":"owner","revision":"$pin","job":"job",
      "acquisition":{"executionAuthorized":true,"acquisitionAuthorized":true,"constructionGrant":true,
        "maximumStateBytes":4000,"maximumJournalBytes":8000,"protectedGroups":[],"derivatives":["E08"],
        "graphAcquisition":{},"corpora":{"mixed":{"kind":"nexus-snapshot","rightsReceipt":"owner",
          "purposes":["train_owned_candidate"],"notBefore":0,"expires":10,"mimePreparations":{
            "image/png":[{"source":"original","operation":"prepare-image","fields":{"value":"/pixels"}}],
            "text/plain":[{"source":"original","operation":"prepare-text","fields":{"value":"/tokens"}}]}}}},
      "preparedBindings":{"mixed":{"jobId":"source","inventoryId":"inventory","snapshotId":"snapshot",
        "selectionDigest":"$pin","selectionCount":2,"snapshotRevision":"source-revision"}},
      "request":{},"pageSize":64,"sourceChunkBytes":4096,"maximumOriginalCacheBytes":1024,
      "maximumOriginalReadWork":1000,"maximumOpenOriginals":1
    }""")
    private fun corpus(j:JSONObject)=j.getJSONObject("corpora").getJSONObject("mixed")
    private fun parsed(j:JSONObject)=corpus(NexusNativeAcquisition.parse(j.toString()).configuration)
    @Test fun preservesMixedAndFixedRecipesWithoutTranslation(){
        val j=input()
        val routes=parsed(j).getJSONObject("mimePreparations")
        assertEquals(2,routes.length())
        assertEquals("/tokens",routes.getJSONArray("text/plain").getJSONObject(0).getJSONObject("fields").getString("value"))
        assertFalse(parsed(j).has("preparations"))
        val c=corpus(j.getJSONObject("acquisition"))
        c.remove("mimePreparations")
        c.put("preparations",routes.getJSONArray("image/png"))
        assertEquals("prepare-image",parsed(j).getJSONArray("preparations").getJSONObject(0).getString("operation"))
        assertFalse(parsed(j).has("mimePreparations"))
    }
    @Test fun rejectsAmbiguousEmptyAndMissingPlansOrRights(){
        val j=input()
        val c=corpus(j.getJSONObject("acquisition"))
        c.put("preparations",c.getJSONObject("mimePreparations").getJSONArray("image/png"))
        assertTrue(runCatching{parsed(j)}.isFailure)
        c.remove("mimePreparations")
        c.put("preparations",JSONArray())
        assertTrue(runCatching{parsed(j)}.isFailure)
        c.remove("preparations")
        assertTrue(runCatching{parsed(j)}.isFailure)
        c.put("mimePreparations",JSONObject())
        assertTrue(runCatching{parsed(j)}.isFailure)
        val blank=input()
        corpus(blank.getJSONObject("acquisition")).put("rightsReceipt"," ")
        assertTrue(runCatching{parsed(blank)}.isFailure)
    }
    @Test fun rejectsOverflowInsteadOfRoundingAnOwnerBudget(){
        val raw=input().toString().replace("\"maximumOriginalReadWork\":1000","\"maximumOriginalReadWork\":9223372036854775808")
        assertTrue(runCatching{NexusNativeAcquisition.parse(raw)}.isFailure)
    }
}
