package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class ReviewProcessingTest {
    @Test fun noBatchFileActionsOrCanonicalChanges(){
        for(type in listOf("junk_candidate","character_resolution","duplicate_candidate","visual_variant",
                "visual_abstention","visual_tag_role","visual_observation_review","unknown_future_type")){
            assertFalse(ReviewProcessing.processing(type))
            assertFalse(ReviewProcessing.bulkAllowed(type))
        }
        assertTrue(ReviewProcessing.bulkAllowed("generic"))
    }

    @Test fun processingIsNeitherAnApprovalNorOptionalRecognition(){
        val processing=ReviewProcessing.where("processing")
        val decisions=ReviewProcessing.where("decisions")
        for(type in listOf("runtime_failure","source_unavailable","unreadable_image","organization_failure",
                "organization_unresolved","relocation_interrupted","source_cleanup_pending")){
            assertTrue(ReviewProcessing.processing(type))
            assertFalse(ReviewProcessing.bulkAllowed(type))
            assertTrue(processing.contains("'$type'")&&decisions.contains("'$type'"))
            assertTrue(ReviewProcessing.guidance(type).isNotBlank())
        }
        assertTrue(decisions.contains("NOT IN"))
        assertTrue(runCatching{ReviewProcessing.where("unknown")}.isFailure)
    }
}
