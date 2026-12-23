package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class ReviewProcessingTest {
    @Test fun retryCannotSilentlySwitchSourcesOrTrustWeakRows(){
        val local=StandaloneRuntime.NexusRatingSource("content://gallery/5",37L,200L,"a".repeat(64),
            null,null,null,null)
        val pin=checkNotNull(ReviewProcessing.revision(5,local))
        assertNull(ReviewProcessing.revision(5,local.copy(sha256=null)))
        assertNotEquals(pin,ReviewProcessing.revision(6,local))
        assertNotEquals(pin,ReviewProcessing.revision(5,local.copy(modified=201L)))
        assertNotEquals(pin,ReviewProcessing.revision(5,local.copy(uri="content://gallery/6")))
        val remote=local.copy(account="account",path="/image.png",remoteId=11L,checksum="f".repeat(32))
        val bound=checkNotNull(ReviewProcessing.revision(5,remote))
        assertNotEquals(bound,ReviewProcessing.revision(5,remote.copy(remoteId=12L)))
        assertNull(ReviewProcessing.revision(5,remote.copy(checksum=null)))
    }

    @Test fun recoveringOneStageNeverClosesAnotherFailure(){
        val first=mapOf("native_visual_tagger" to "failed","anime_person_detection" to "deadline")
        val partial=ReviewProcessing.Attempt("runtime_failure","bound",setOf("native_visual_tagger"),emptyMap(),"")
        assertEquals(mapOf("anime_person_detection" to "deadline"),partial.unresolved(first))
        assertEquals(first,partial.copy(observed=setOf("ocr")).unresolved(first))
        assertTrue(partial.copy(observed=first.keys).unresolved(first).isEmpty())
        assertEquals(mapOf("anime_person_detection" to "failed"),
            partial.copy(observed=first.keys,failures=mapOf("anime_person_detection" to "failed")).unresolved(first))
    }

    @Test fun verifiedLibraryAnalysisRetiresOnlyObsoleteRatingRequirement(){
        val prior=mapOf("nsfw_classification" to "failed","anime_person_detection" to "deadline")
        val attempt=ReviewProcessing.Attempt("runtime_failure","bound",setOf("native_visual_tagger"),emptyMap(),"")
        assertEquals(prior,attempt.unresolved(prior))
        assertEquals(mapOf("anime_person_detection" to "deadline"),
            attempt.copy(retireContentRatingRequirement=true).unresolved(prior))
        assertFalse(attempt.observed.contains("nsfw_classification"))
    }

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
