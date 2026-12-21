package com.ailm.android.runtime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReviewedArtworkRouteTest {
    private val current=mapOf(0 to "CH001",1 to "CH002")
    private fun row(i:Int)=mapOf("subject_index" to i,"character_id" to current.getValue(i),
        "canonical_name" to "Person $i","series_code" to "S01","series_name" to "Series",
        "prominence" to 1.0-i*0.1)
    private val workflow=mapOf("accepted" to true,"manual_correction" to true,
        "queued_for_review" to false,"all_subjects_resolved" to true,
        "resolved_characters" to listOf(row(1),row(0)))
    @Test fun onlyExactReviewedGroupCanResume() {
        val accepted=checkNotNull(ReviewedArtworkRoute.approved("exact",workflow,current))
        val copy=JSONObject(accepted.encode().toString())
        assertEquals(accepted,ReviewedArtworkRoute.read(copy,"exact",current))
        assertEquals(listOf("Person 0","Person 1","Series"),accepted.plan()?.filenameParts)
        assertNull(ReviewedArtworkRoute.read(copy,"other",current))
        assertNull(ReviewedArtworkRoute.read(copy,"exact",current + (1 to "changed")))
        assertNull(ReviewedArtworkRoute.read(copy,"exact",current - 0))
        assertNull(ReviewedArtworkRoute.read(copy,"exact",current + (2 to "another")))
        assertNull(ReviewedArtworkRoute.read(JSONObject(),"exact",current))
    }
    @Test fun observationsAndPartialDecisionsAreNeverMoves() {
        for (invalid in listOf("manual_correction" to false,"queued_for_review" to true,
            "all_subjects_resolved" to false,"accepted" to false,
            "resolved_characters" to listOf(row(0),row(0)),
            "resolved_characters" to listOf(row(0)),
            "resolved_characters" to listOf(row(0),row(1)+("series_name" to "")),
            "resolved_characters" to listOf(row(0),row(1)+("prominence" to Double.NaN))))
            assertNull(ReviewedArtworkRoute.approved("exact",workflow+invalid,current))
    }
}
