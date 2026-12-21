package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreOwnerArtworkRatingTest{
    private val selected=CoreOwnerArtworkAnalysis.Selection.Selected(CoreOwnerArtworkAnalysis.Ref("a".repeat(64),2L))
    private val previous=mapOf("automatic_score" to 19,"automatic_base_score" to 27,
        "automatic_model" to "asterion_art_technical_v1","automatic_reviewed_original" to true,
        "preference_matching_tags" to 5,"visual_model_confidence" to 0.7)

    @Test fun onlyExplicitlyUnselectedRetainsTheLegacyPersonalRating(){
        val observed=CoreOwnerArtworkRating.Observation(80.0,false)
        val legacy=CoreOwnerArtworkRating.project(CoreOwnerArtworkAnalysis.Selection.Unselected,observed)
        assertTrue(legacy.permitsLegacy)
        assertNull(legacy.caption())
        assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(previous+("owner_analysis_status" to legacy.status.name))
            .startsWith("Learned suggestion: 19/100"))
        val held=CoreOwnerArtworkRating.project(CoreOwnerArtworkAnalysis.Selection.Held,observed)
        assertEquals(CoreOwnerArtworkRating.Status.HELD,held.status)
        assertFalse(held.permitsLegacy)
        assertFalse(ArtworkPrecisionRatingPolicy.suggestionLabel(previous+("owner_analysis_status" to held.status.name))
            .contains("19/100"))
    }

    @Test fun explicitAbstentionAndMissingOrTagOnlyObservationsDoNotBecomeLegacyRatings(){
        for((evidence,status) in listOf(
            null to CoreOwnerArtworkRating.Status.PENDING,
            CoreOwnerArtworkRating.Observation(null,true) to CoreOwnerArtworkRating.Status.ABSTAINED,
            CoreOwnerArtworkRating.Observation(null,false) to CoreOwnerArtworkRating.Status.UNSCORED,
            CoreOwnerArtworkRating.Observation(42.0,true) to CoreOwnerArtworkRating.Status.ABSTAINED,
            CoreOwnerArtworkRating.Observation(Double.NaN,false) to CoreOwnerArtworkRating.Status.UNSCORED
        )){
            val actual=CoreOwnerArtworkRating.project(selected,evidence)
            assertFalse(actual.permitsLegacy)
            assertNull(actual.score)
            assertEquals(status,actual.status)
            val label=ArtworkPrecisionRatingPolicy.suggestionLabel(previous+("owner_analysis_status" to status.name))
            assertEquals(actual.caption(),label)
            assertFalse(label.contains("19/100"))
        }
    }

    @Test fun aRecordedOwnerScoreHasItsOwnScaleAndNeverClaimsPersonalLearning(){
        for((source,rounded) in listOf(0.0 to 0,5.25 to 5,87.6 to 88)){
            val actual=CoreOwnerArtworkRating.project(selected,CoreOwnerArtworkRating.Observation(source,false))
            assertEquals(CoreOwnerArtworkRating.Status.SCORED,actual.status)
            assertEquals(rounded,actual.score)
            assertFalse(actual.permitsLegacy)
            val visible=ArtworkPrecisionRatingPolicy.suggestionLabel(previous+mapOf(
                "automatic_score" to rounded,"owner_analysis_status" to actual.status.name))
            assertEquals("Asterion Analysis suggestion: $rounded/100",visible)
            assertFalse(visible.contains("Learned"))
        }
        assertEquals("Asterion Analysis recorded evidence without a rating.",
            CoreOwnerArtworkRating.retainedCaption("SCORED","19"))
        assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(previous+mapOf(
            "owner_analysis_status" to "HELD","read_state" to "checking")).startsWith("Checking"))
    }
}
