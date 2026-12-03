package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CharacterKnowledgeRelationshipsTest {
    private fun identity(id: String, parent: String = "") = KnowledgeCharacterEntry(
        characterId = id, canonicalName = id, primarySeriesCode = "SE0001", identityGroupId = id,
        metadata = if (parent.isBlank()) emptyMap() else mapOf(
            "workbook_relationship_target" to parent, "workbook_relationship_type" to "identity_parent",
        ),
    )

    @Test fun identityLineageRetainsDistinctIdentityAndTransformationSemantics() {
        val original = identity("CH000001")
        val related = identity("CH000002", original.characterId)
        val transformed = related.copy(characterId = "CH000002-1", parentCharacterId = related.characterId,
            entryType = "transformation", identityGroupId = related.characterId,
            metadata = mapOf("workbook_relationship_target" to related.characterId,
                "workbook_relationship_type" to "transformation_parent"))
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(transformed, related, original)).isEmpty())
        assertEquals("", related.parentCharacterId)
        assertEquals("CH000002", related.identityGroupId)
        assertEquals("CH000002", transformed.parentCharacterId)
    }

    @Test fun additiveIdentityParentMustExistAndCanBeFromPriorImport() {
        val child = identity("CH000002", "CH000001")
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(child)).single().contains("missing"))
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(child)) { id ->
            identity("CH000001").takeIf { id == it.characterId }
        }.isEmpty())
    }

    @Test fun cyclicIdentityLineageAcrossIncomingAndStoredRowsIsRejected() {
        val first = identity("CH000001", "CH000002")
        val second = identity("CH000002", "CH000001")
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(first, second)).any { it.contains("cyclic") })
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(first)) { second }.any { it.contains("cyclic") })
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(identity("CH000001", "CH000001")))
            .single().contains("itself"))
    }

    @Test fun incompatibleRelationshipMetadataIsRejectedWithoutRewritingIt() {
        val bad = identity("CH000002", "CH000001").copy(parentCharacterId = "CH000001")
        assertTrue(CharacterKnowledgeRelationships.validate(listOf(identity("CH000001"), bad))
            .any { it.contains("inconsistent") })
        assertEquals("identity", bad.entryType)
        assertEquals("CH000001", bad.parentCharacterId)
    }

    @Test fun recordedReviewStatusBlocksAutomaticAcceptanceButPreservesCandidate() {
        for (metadata in listOf(mapOf("workbook_review_required" to "true"),
                mapOf("workbook_Validation" to "REVIEW: missing reference"))) {
            val reviewRequired = CharacterKnowledgeRelationships.requiresReview(metadata)
            assertTrue(reviewRequired)
            assertFalse(CharacterSubjectEvidencePolicy.canAcceptIdentity(.99, .98, .5, true, .75, reviewRequired))
        }
        assertFalse(CharacterKnowledgeRelationships.requiresReview(emptyMap()))
        assertFalse(CharacterKnowledgeRelationships.requiresReview(
            mapOf("workbook_review_required" to "false", "workbook_Validation" to "OK")))
    }

    @Test fun longLineageUsesBoundedIterativeTraversal() {
        val entries = (1..25_000).map { id -> identity("CH%06d".format(id),
            if (id == 1) "" else "CH%06d".format(id - 1)) }
        assertTrue(CharacterKnowledgeRelationships.validate(entries.reversed()).isEmpty())
    }
}
