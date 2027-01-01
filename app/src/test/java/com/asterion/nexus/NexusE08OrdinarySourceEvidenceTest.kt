package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08OrdinarySourceEvidenceTest {
    @Test fun exactVisualEvidenceIsIndependentOfReceivingModuleButNotNonvisualMedia(){
        assertTrue(NexusE08OrdinarySourceEvidence.isVisualOriginal("image/png"))
        assertTrue(NexusE08OrdinarySourceEvidence.isVisualOriginal("video/mp4"))
        assertTrue(NexusE08OrdinarySourceEvidence.isVisualOriginal("Video/WebM; codecs=vp9"))
        assertFalse(NexusE08OrdinarySourceEvidence.isVisualOriginal("audio/mpeg"))
        assertFalse(NexusE08OrdinarySourceEvidence.isVisualOriginal("application/zip"))
        assertFalse(NexusE08OrdinarySourceEvidence.isVisualOriginal("image/"))
    }
    @Test fun explicitPublisherAliasesNeverRecycleRatingsPredictionsOrDescriptions(){
        val facts=JSONObject().put("site","Pixiv").put("tags",JSONArray(listOf("legacy ignored","prediction")))
            .put("rating",-100).put("suggestedRating",100).put("prediction","not a source label")
            .put("publisherTagEvidence",JSONObject().put("kind","pixiv-publication")
                .put("aliases",JSONArray(listOf(JSONArray(listOf("足","foot")),JSONArray(listOf("風景","landscape")))))
                .put("description","This unstructured description is retained, not split into visual labels"))
        assertEquals(listOf(listOf("足","foot"),listOf("風景","landscape")),NexusE08OrdinarySourceEvidence.aliasGroups(facts))
    }
    @Test fun oldActualPixivTagsCanBeRecoveredButGenericSearchTermsCannot(){
        val old=JSONObject().put("site","Pixiv").put("tags",JSONArray(listOf("足","足","foot")))
        assertEquals(listOf(listOf("足"),listOf("foot")),NexusE08OrdinarySourceEvidence.aliasGroups(old))
        assertTrue(NexusE08OrdinarySourceEvidence.aliasGroups(JSONObject().put("tags",JSONArray(listOf("unbound query")))).isEmpty())
    }
    @Test fun multilingualAliasesCountOnceAndContradictoryAliasesAbstain(){
        fun concept(id:String,family:String)=JSONObject().put("id",id).put("family",family)
        val mapped=JSONObject().put("足",concept("FT001","FT")).put("foot",concept("FT001","FT"))
            .put("曖昧",concept("FT002","FT")).put("other",concept("FT003","FT"))
        val resolved=NexusE08OrdinarySourceEvidence.resolveGroups(
            listOf(listOf("足","foot"),listOf("foot"),listOf("曖昧","other"),listOf("unrecognized")),mapped)
        assertEquals(listOf("FT001"),resolved.map{it.getString("id")})
    }
}
