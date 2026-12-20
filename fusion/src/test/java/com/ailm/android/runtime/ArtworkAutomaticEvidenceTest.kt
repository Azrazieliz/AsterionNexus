package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtworkAutomaticEvidenceTest {
    @Test fun replacementArchivesMachineEvidenceButKeepsAnExplicitZeroAndCorrections() {
        val vector=JSONArray(List(12){it/12.0})
        val metadata=JSONObject().put("aesthetic_score",7.3).put("aesthetic_model_source","technical")
            .put("automatic_artwork_rating",4).put("automatic_rating_origin","technical")
            .put("artwork_visual_features_v1",vector)
            .put("precision_overall_set",true).put("precision_overall_score",0)
            .put("precision_overall_updated_at_ms",80).put("rating_dimensions_v2",JSONObject().put("impact",0))
            .put("user_rejected_tag_ids",JSONArray(listOf("HC01")))
        assertTrue(ArtworkAutomaticEvidence.archive(metadata))
        val reopened=JSONObject(metadata.toString())
        val name="superseded_automatic_artwork_evidence"
        val old=reopened.getJSONArray(name).getJSONObject(0)
        assertEquals(7.3,old.getDouble("aesthetic_score"),0.0)
        assertEquals("technical",old.getString("aesthetic_model_source"))
        assertEquals(4,old.getInt("automatic_artwork_rating"))
        assertEquals("technical",old.getString("automatic_rating_origin"))
        assertEquals(vector.toString(),old.getJSONArray("artwork_visual_features_v1").toString())
        for(key in old.keys()) assertFalse(reopened.has(key))
        assertEquals(0,reopened.getInt("precision_overall_score"))
        assertEquals(80,reopened.getInt("precision_overall_updated_at_ms"))
        assertEquals(0,reopened.getJSONObject("rating_dimensions_v2").getInt("impact"))
        assertEquals("HC01",reopened.getJSONArray("user_rejected_tag_ids").getString(0))
        assertTrue(reopened.getBoolean(ArtworkAutomaticEvidence.REAPPROVAL))
        assertFalse(ArtworkAutomaticEvidence.archive(reopened))
        assertEquals(1,reopened.getJSONArray(name).length())
        // A subsequent real observation remains separate, and a later
        // replacement cannot pick up the first revision's visual vector.
        reopened.put("aesthetic_score",5.1).put("aesthetic_model_source","new scoring")
        assertTrue(ArtworkAutomaticEvidence.archive(reopened))
        assertEquals(2,reopened.getJSONArray(name).length())
        assertFalse(reopened.getJSONArray(name).getJSONObject(1).has("artwork_visual_features_v1"))
        assertFalse(reopened.has("aesthetic_score"))
    }

    @Test fun anUnratedOriginalDoesNotGainRatingOrInventedProvenance() {
        val original=JSONObject().put("aesthetic_score",0.0)
        assertTrue(ArtworkAutomaticEvidence.archive(original))
        val retired=original.getJSONArray("superseded_automatic_artwork_evidence").getJSONObject(0)
        assertEquals(0.0,retired.getDouble("aesthetic_score"),0.0)
        assertEquals(1,retired.length())
        assertFalse(original.has(ArtworkAutomaticEvidence.REAPPROVAL))
        assertFalse(original.has("precision_overall_score"))
        assertFalse(ArtworkAutomaticEvidence.archive(JSONObject()))
    }
}
