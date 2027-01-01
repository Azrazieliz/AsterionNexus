package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusLaboratoryEvidenceTest {
    @Test fun preparedQuestionKeepsExactEvidenceAndScopeOnReopening(){
        val feature=NexusPersonalUnderstanding.Facet("treatment","lighting","soft")
        val question=NexusLaboratoryEvidence.Question("artworks",mapOf("situation" to "evening"),
            feature,"calibration:"+"a".repeat(64),"123e4567-e89b-12d3-a456-426614174000",17,
            listOf(listOf("owner-rating-a","owner-rating-b"),listOf("owner-rating-c","owner-rating-d")))
        assertEquals(question,NexusLaboratoryEvidence.decode(question.encoded()))
        assertEquals("situation: evening",NexusLaboratoryEvidence.decode(question.encoded()).scope)
    }
    @Test fun comparisonCannotMultiplyAnOriginalOrItsIndependentCohort(){
        val a=NexusPersonalUnderstanding.Work("Books","sha:"+"a".repeat(64),"one")
        val b=NexusPersonalUnderstanding.Work("books","sha:"+"b".repeat(64),"other")
        assertTrue(NexusLaboratoryEvidence.compatible(a,b))
        assertFalse(NexusLaboratoryEvidence.compatible(a,a.copy(cohort="alias")))
        assertFalse(NexusLaboratoryEvidence.compatible(a,b.copy(cohort="one")))
        assertFalse(NexusLaboratoryEvidence.compatible(a,b.copy(domain="Audio")))
    }
    @Test fun ownerAppreciationIsNotTechnicalClassification(){
        fun allowed(key:String,value:String)=NexusPersonalUnderstanding.appreciationFeature(
            NexusPersonalUnderstanding.Facet("observed",key,value))
        assertTrue(allowed("tag","SFW"))
        assertTrue(allowed("feature","Ecchi"))
        assertTrue(allowed("attribute","nighttime"))
        assertFalse(allowed("rating","-50"))
        assertFalse(allowed("classification","SFW"))
        assertFalse(allowed("technical-quality","High"))
    }
}
