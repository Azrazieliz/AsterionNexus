package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionArtworkRankingTest {
    @Test fun bestAfterFirstSixHundredWinsAcrossWindowsAndTiesAreStable() {
        val ranking=FusionArtworkRanking(3)
        (1..625).chunked(24).forEach { ids ->
            ranking.add(ids.toSet(), ids.reversed().map { id ->
                mapOf("image_id" to id,"score" to if (id==625) 2.0 else 0.1)
            })
        }
        assertEquals(625,ranking.compared)
        assertEquals(listOf(625,1,2),ranking.results().map { it.first })
    }

    @Test fun requireExactCoverageAndFiniteIndependentScores() {
        for (scores in listOf(
            listOf(1 to 0f),listOf(1 to 0f,1 to 2f),listOf(1 to 0f,3 to 1f),
            listOf(1 to 0f,2 to Float.NaN))) {
            try {
                FusionArtworkRanking(2).add(setOf(1,2),scores.map { mapOf("image_id" to it.first,"score" to it.second) })
                fail("An incomplete window must not be published")
            } catch (_: SemanticSearchUnavailableException) {}
        }
    }
}
